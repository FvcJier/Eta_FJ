package io.github.mangi.eta.agent.voice.wake

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.voice.EtaAssistantOverlayService
import io.github.mangi.eta.agent.voice.audio.SpeechAudioLease
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 唤醒词常驻监听的前台服务。
 *
 * - 用户关闭 [WakeWordSettings.enabled] 时立即停止循环、释放 AudioRecord 并结束服务。
 * - 助手浮窗正在录音时让出麦克风（[canListen]），浮窗结束再继续。
 * - 权限缺失时状态切到 [WakeWordProblem.PERMISSION]，设置页据此给出引导。
 */
internal class WakeWordService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var listenJob: Job? = null
    private var detector: WakeWordDetector? = null
    private var lease: SpeechAudioLease? = null
    private var releaseLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopListening()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        if (!WakeWordSettings.enabled()) {
            stopListening()
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (failure: RuntimeException) {
            AndroidAgentLogger.warn("Wake word foreground denied: type=${failure.safeLogType()}")
            status.value = WakeWordStatus(
                phase = WakeWordPhase.WAITING,
                problem = WakeWordProblem.FOREGROUND_DENIED,
                detail = getString(R.string.v41_wake_error_foreground),
            )
            stopSelf()
            return START_NOT_STICKY
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status.value = WakeWordStatus(
                phase = WakeWordPhase.WAITING,
                problem = WakeWordProblem.PERMISSION,
                detail = getString(R.string.v41_wake_error_permission),
            )
            AndroidAgentLogger.warn("Wake word listener started without microphone permission")
        }
        startListening()
        return START_STICKY
    }

    override fun onDestroy() {
        stopListening()
        scope.cancel()
        super.onDestroy()
    }

    private fun startListening() {
        if (listenJob?.isActive == true) return
        val wakeLock = runCatching {
            getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                .apply { setReferenceCounted(false); acquire(WAKE_LOCK_TIMEOUT_MS) }
        }.getOrNull()
        releaseLock = wakeLock

        val detector = WakeWordDetector(
            phrases = WakeWordSettings::phrases,
            enabled = { WakeWordSettings.enabled() },
            createSource = { AudioRecordWakeSource(applicationContext) },
            recognizer = WakeWordRecognizer(applicationContext),
            canListen = {
                // 助手浮窗录音优先；两者同时抢麦克风只会互相失败。
                !EtaAssistantOverlayService.hasFreshVisibleEntry() &&
                    checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            },
            onTrigger = { match -> onWakeWord(match) },
            onStatus = { status.value = it },
        )
        this.detector = detector
        listenJob = scope.launch {
            try {
                detector.run()
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                AndroidAgentLogger.warn("Wake word listener stopped: type=${error.safeLogType()}")
                status.value = WakeWordStatus(
                    phase = WakeWordPhase.WAITING,
                    problem = WakeWordProblem.ERROR,
                    detail = getString(R.string.v41_wake_error_recognize),
                )
            }
        }
    }

    private fun stopListening() {
        detector?.requestStop()
        detector = null
        listenJob?.cancel()
        listenJob = null
        lease?.close()
        lease = null
        releaseLock?.let { lock ->
            if (lock.isHeld) runCatching { lock.release() }
        }
        releaseLock = null
        if (status.value.phase != WakeWordPhase.STOPPED) {
            status.value = WakeWordStatus(phase = WakeWordPhase.STOPPED)
        }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    private fun onWakeWord(match: WakeWordMatcher.Match) {
        AndroidAgentLogger.info("Wake word detected: phrase_length=${match.phrase.length}")
        // 触发即让出麦克风：浮窗会立刻开始自己的录音。
        detector?.requestStop()
        wakeScreen()
        EtaAssistantOverlayService.show(this, null)
    }

    /**
     * 点亮屏幕。PowerManager.wakeUp 是隐藏 API，公开路径是用带 ACQUIRE_CAUSES_WAKEUP 的
     * 唤醒锁；浮窗自身另带 FLAG_SHOW_WHEN_LOCKED，锁屏下也能显示。
     */
    private fun wakeScreen() {
        val power = getSystemService(PowerManager::class.java) ?: return
        if (power.isInteractive) return
        runCatching {
            @Suppress("DEPRECATION")
            val lock = power.newWakeLock(
                PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.SCREEN_BRIGHT_WAKE_LOCK,
                WAKE_LOCK_TAG,
            )
            lock.setReferenceCounted(false)
            lock.acquire(SCREEN_WAKE_TIMEOUT_MS)
        }.onFailure {
            AndroidAgentLogger.warn("Wake word screen wake failed: type=${it.safeLogType()}")
        }
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                getString(R.string.v41_wake_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            0,
            Intent(this, WakeWordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFF4285F4.toInt())
            .setContentTitle(getString(R.string.v41_wake_notification_title))
            .setContentText(getString(R.string.v41_wake_notification_text))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(
                Notification.Action.Builder(null, getString(R.string.v41_wake_notification_stop), stop).build(),
            )
            .build()
    }

    internal companion object {
        private const val ACTION_STOP = "io.github.mangi.eta.action.STOP_WAKE_WORD"
        private const val CHANNEL = "eta_wake_word"
        private const val NOTIFICATION_ID = 4205
        // lint 要求 WakeLock 标签带唯一前缀加冒号，便于系统日志里定位来源。
        private const val WAKE_LOCK_TAG = "eta:wake_word"
        private const val WAKE_LOCK_TIMEOUT_MS = 6L * 60L * 60L * 1000L
        private const val SCREEN_WAKE_TIMEOUT_MS = 3_000L

        private val status = MutableStateFlow(WakeWordStatus(phase = WakeWordPhase.STOPPED))

        /** 设置页观察监听状态。 */
        val statusFlow: StateFlow<WakeWordStatus> = status.asStateFlow()

        fun start(context: Context) {
            if (!WakeWordSettings.enabled()) return
            runCatching {
                context.applicationContext.startForegroundService(
                    Intent(context.applicationContext, WakeWordService::class.java),
                )
            }.onFailure {
                AndroidAgentLogger.warn("Wake word service start rejected: type=${it.safeLogType()}")
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, WakeWordService::class.java),
                )
            }
            status.value = WakeWordStatus(phase = WakeWordPhase.STOPPED)
        }

        /** 设置页切换开关后调用：开启即拉起服务，关闭立即停掉并释放麦克风。 */
        fun sync(context: Context, enabled: Boolean) {
            if (enabled) start(context) else stop(context)
        }
    }
}
