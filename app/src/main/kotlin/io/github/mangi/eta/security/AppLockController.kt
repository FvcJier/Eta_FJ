package io.github.mangi.eta.security

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import io.github.mangi.eta.R
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 应用锁控制器。
 *
 * 仓库没有 androidx.biometric 依赖（libs.versions.toml 里没有，离线环境也不允许新增依赖），
 * 因此确认走系统设备凭据：[KeyguardManager.createConfirmDeviceCredentialIntent]（PIN / 图案 / 密码）。
 *
 * 状态判定全部委托给 [AppLockPolicy]（纯函数）；本对象只做三件事：
 * 1) 跟踪进程前后台与设备锁屏，驱动状态机；
 * 2) 需要上锁时在当前 Activity 之上拉起 [AppLockGateActivity]；
 * 3) 上锁期间给所有窗口加 [WindowManager.LayoutParams.FLAG_SECURE]，避免最近任务缩略图与
 *    系统截图泄露会话内容。
 *
 * 由 [AppLockStartupProvider] 在主进程启动时自动挂载，不需要改动 Application / MainActivity。
 */
internal object AppLockController {

    private val startedActivities: MutableSet<Activity> =
        Collections.newSetFromMap(IdentityHashMap<Activity, Boolean>())

    @Volatile
    private var state = AppLockPolicy.State()

    @Volatile
    private var attached = false

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var resumedActivity: Activity? = null

    private val _locked = MutableStateFlow(false)

    /** 当前是否处于上锁状态；UI 与敏感入口据此决定是否放行。 */
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    fun isEnabled(): Boolean = Prefs.isEnabled(Prefs.Keys.APP_LOCK_ENABLED)

    fun isLocked(): Boolean = _locked.value

    fun isForeground(): Boolean = synchronized(startedActivities) { startedActivities.isNotEmpty() }

    /** 上锁期间通知内容应改为脱敏文案；通知构建方需要自行接入。 */
    fun shouldRedactNotifications(): Boolean = isEnabled() && _locked.value

    /**
     * 敏感入口（备份导入、凭据读取、执行服务入口等）的放行判定。
     *
     * 上锁且设备具备安全凭据时返回 false，调用方必须放弃本次操作。
     */
    fun requireUnlocked(entry: String): Boolean {
        if (!isEnabled()) return true
        if (deviceSecure() == false) return true
        if (!_locked.value) return true
        AndroidAgentLogger.warn("App lock blocked sensitive entry: entry=$entry")
        return false
    }

    fun deviceSecure(): Boolean? {
        val keyguard = keyguard() ?: return null
        return runCatching { keyguard.isDeviceSecure }.getOrNull()
    }

    /** 系统设备凭据确认 Intent；设备未设置锁屏凭据或系统不支持时返回 null。 */
    fun unlockIntent(): Intent? {
        val keyguard = keyguard() ?: return null
        if (runCatching { keyguard.isDeviceSecure }.getOrDefault(false).not()) return null
        return runCatching {
            keyguard.createConfirmDeviceCredentialIntent(
                AppStrings.get(R.string.v41_security_lock_prompt_title, "解锁 Eta"),
                AppStrings.get(R.string.v41_security_lock_prompt_description, "确认设备凭据后继续"),
            )
        }.getOrNull()
    }

    /** 立即上锁；用于用户手动锁定或敏感操作后收紧。 */
    fun lockNow() {
        if (!isEnabled()) return
        state = AppLockPolicy.State(lockedAtMs = System.currentTimeMillis())
        publishLocked(true)
    }

    fun markUnlocked() {
        state = AppLockPolicy.onUnlocked(state, System.currentTimeMillis())
        EgressGuard.clearSessionGrants()
        publishLocked(false)
    }

    /** 挂到 Application 上；幂等。 */
    fun attach(application: Application) {
        appContext = application.applicationContext
        if (attached) return
        attached = true
        application.registerActivityLifecycleCallbacks(callbacks)
    }

    fun applyWindowFlags(activity: Activity) {
        val secure = isEnabled() && _locked.value
        runCatching {
            if (secure) {
                activity.window.setFlags(
                    WindowManager.LayoutParams.FLAG_SECURE,
                    WindowManager.LayoutParams.FLAG_SECURE,
                )
            } else {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    /** 当前处于 resumed 的 Activity；后台发起确认时用于拿到前台启动能力。 */
    fun currentActivity(): Activity? = resumedActivity?.takeUnless { it.isFinishing || it.isDestroyed }

    internal fun applicationContext(): Context? = appContext

    private fun publishLocked(locked: Boolean) {
        _locked.value = locked
        synchronized(startedActivities) { startedActivities.toList() }.forEach(::applyWindowFlags)
    }

    private fun evaluate(activity: Activity?) {
        val enabled = isEnabled()
        if (!enabled || deviceSecure() == false) {
            // 开关关闭或设备没有锁屏凭据：强行上锁会把用户关在门外，按未上锁处理。
            if (_locked.value) publishLocked(false)
            return
        }
        val now = System.currentTimeMillis()
        val required = AppLockPolicy.requiresUnlock(
            enabled = true,
            state = state,
            nowMs = now,
            graceSeconds = Prefs.appLockGraceSeconds(),
        )
        if (required) {
            if (!_locked.value) publishLocked(true)
            activity?.let(::presentGate)
        } else if (_locked.value) {
            state = AppLockPolicy.onForegrounded(state)
            publishLocked(false)
        }
    }

    private fun presentGate(activity: Activity) {
        if (activity is AppLockGateActivity) return
        if (activity is EgressConfirmActivity) return
        if (activity.isFinishing || activity.isDestroyed) return
        runCatching {
            activity.startActivity(
                Intent(activity, AppLockGateActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }.onFailure { failure ->
            AndroidAgentLogger.warn("App lock gate start failed: type=${failure.javaClass.simpleName}")
        }
    }

    private fun keyguard(): KeyguardManager? = appContext
        ?.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager

    private fun keyguardLocked(): Boolean =
        runCatching { keyguard()?.isKeyguardLocked == true }.getOrDefault(false)

    private val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            appContext = activity.applicationContext
            applyWindowFlags(activity)
        }

        override fun onActivityStarted(activity: Activity) {
            appContext = activity.applicationContext
            val becameForeground = synchronized(startedActivities) {
                startedActivities.add(activity) && startedActivities.size == 1
            }
            if (!becameForeground) return
            if (keyguardLocked()) {
                state = AppLockPolicy.onDeviceLocked(state, System.currentTimeMillis())
            }
            evaluate(activity)
        }

        override fun onActivityResumed(activity: Activity) {
            resumedActivity = activity
            applyWindowFlags(activity)
            if (activity is AppLockGateActivity || activity is EgressConfirmActivity) return
            evaluate(activity)
            // 等待中的外发确认在应用回到前台时补一次拉起。
            EgressConfirmActivity.presentPending(activity)
        }

        override fun onActivityPaused(activity: Activity) {
            if (resumedActivity === activity) resumedActivity = null
        }

        override fun onActivityStopped(activity: Activity) {
            val becameBackground = synchronized(startedActivities) {
                startedActivities.remove(activity) && startedActivities.isEmpty()
            }
            if (becameBackground) {
                val now = System.currentTimeMillis()
                state = AppLockPolicy.onBackgrounded(state, now)
                if (keyguardLocked()) state = AppLockPolicy.onDeviceLocked(state, now)
                EgressGuard.clearSessionGrants()
            }
        }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

        override fun onActivityDestroyed(activity: Activity) {
            synchronized(startedActivities) { startedActivities.remove(activity) }
            if (resumedActivity === activity) resumedActivity = null
        }
    }
}
