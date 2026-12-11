package io.github.mangi.eta.security

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import io.github.mangi.eta.R
import io.github.mangi.eta.config.Prefs

/**
 * 应用锁闸门页。
 *
 * 只用系统 View 搭建（不引入任何新依赖），在锁定期盖住主界面：
 * - 设备有安全凭据时用 [AppLockController.unlockIntent] 走系统 PIN / 图案 / 密码确认；
 * - 设备没有锁屏凭据时给出明确说明并提供「关闭应用锁」出口，避免把用户关在门外。
 *
 * 窗口始终带 [WindowManager.LayoutParams.FLAG_SECURE]，锁定期间不进入最近任务缩略图。
 */
internal class AppLockGateActivity : ComponentActivity() {

    private var pendingRequest = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )
        setContentView(buildContent())
        // 锁定期间不允许绕过闸门回到主界面：手势返回与系统返回键都走同一个回调。
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                moveTaskToBack(true)
            }
        })
    }

    override fun onResume() {
        super.onResume()
        AppLockController.applyWindowFlags(this)
        if (pendingRequest) {
            pendingRequest = false
            return
        }
        if (!AppLockController.isEnabled() || AppLockController.deviceSecure() == false) {
            AppLockController.markUnlocked()
            finish()
            return
        }
        launchConfirmation()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        pendingRequest = false
        if (requestCode != REQUEST_UNLOCK) return
        if (resultCode == RESULT_OK) {
            AppLockController.markUnlocked()
            finish()
        }
        // 取消确认：停在闸门页，由用户重试或退出。
    }

    private fun launchConfirmation() {
        val intent = AppLockController.unlockIntent()
        if (intent == null) {
            AppLockController.markUnlocked()
            finish()
            return
        }
        pendingRequest = true
        runCatching { startActivityForResult(intent, REQUEST_UNLOCK) }
            .onFailure {
                pendingRequest = false
                finish()
            }
    }

    private fun buildContent(): LinearLayout {
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(48), dp(24), dp(24))
            setBackgroundColor(0xFF101014.toInt())
            addView(
                TextView(this@AppLockGateActivity).apply {
                    text = getString(R.string.v41_security_lock_prompt_title)
                    setTextColor(0xFFFFFFFF.toInt())
                    textSize = 22f
                },
            )
            addView(
                TextView(this@AppLockGateActivity).apply {
                    text = getString(
                        if (AppLockController.deviceSecure() == false) {
                            R.string.v41_security_lock_no_credential
                        } else {
                            R.string.v41_security_lock_prompt_description
                        },
                    )
                    setTextColor(0xB3FFFFFF.toInt())
                    textSize = 15f
                    setPadding(0, dp(12), 0, dp(24))
                },
            )
            addView(
                Button(this@AppLockGateActivity).apply {
                    text = getString(R.string.v41_security_lock_retry)
                    setOnClickListener { launchConfirmation() }
                },
            )
            if (AppLockController.deviceSecure() == false) {
                addView(
                    Button(this@AppLockGateActivity).apply {
                        text = getString(R.string.v41_security_lock_disable)
                        setOnClickListener {
                            Prefs.localAgentPreferences()?.edit()
                                ?.putBoolean(Prefs.Keys.APP_LOCK_ENABLED, false)
                                ?.apply()
                            AppLockController.markUnlocked()
                            finish()
                        }
                    },
                )
            }
            addView(
                Button(this@AppLockGateActivity).apply {
                    text = getString(R.string.v41_security_lock_exit)
                    setOnClickListener { moveTaskToBack(true) }
                },
            )
        }
    }

    private companion object {
        const val REQUEST_UNLOCK = 0x45544C
    }
}
