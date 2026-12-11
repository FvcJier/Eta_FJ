package io.github.mangi.eta.agent.voice.wake

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.voice.audio.SpeechErrorCode
import io.github.mangi.eta.agent.voice.audio.SpeechFailure
import io.github.mangi.eta.core.AppStrings
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** 唤醒监听当前卡在哪里；设置页据此显示状态并给出引导。 */
internal enum class WakeWordProblem {
    NONE,
    /** 麦克风权限缺失。 */
    PERMISSION,
    /** 没有可用的 ASR 凭据或配置不完整。 */
    ASR_UNCONFIGURED,
    /** Eta 自身的语音输入被关闭。 */
    ASR_DISABLED,
    /** 麦克风被其他应用或 Eta 自己的录音占用。 */
    MICROPHONE_BUSY,
    /** 系统拒绝把服务提升为麦克风前台服务。 */
    FOREGROUND_DENIED,
    /** 网络、限流、服务端错误等其他失败。 */
    ERROR,
}

internal enum class WakeWordPhase { IDLE, LISTENING, RECOGNIZING, WAITING, STOPPED }

internal data class WakeWordStatus(
    val phase: WakeWordPhase = WakeWordPhase.IDLE,
    val problem: WakeWordProblem = WakeWordProblem.NONE,
    val detail: String = "",
    /** 最近一次命中的唤醒词原文。 */
    val lastPhrase: String = "",
)

/** 采集源；抽出接口是为了让检测循环能在不接触真实麦克风的情况下跑。 */
internal interface WakeAudioSource {
    /** 打开并开始采集；权限缺失、格式不支持或麦克风被占用时抛 [SpeechFailure]。 */
    fun open()

    /** 读一帧进 [buffer]，返回字节数；返回值小于等于 0 表示读取失败。 */
    fun read(buffer: ByteArray): Int

    /** 解除阻塞中的 [read]。 */
    fun stop()

    /** 立即释放底层录音实例。 */
    fun release()
}

/** 16 kHz 单声道 PCM 采集；帧长 100 ms。 */
internal class AudioRecordWakeSource(private val context: Context) : WakeAudioSource {
    @Volatile
    private var recorder: AudioRecord? = null

    @SuppressLint("MissingPermission")
    override fun open() {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SpeechFailure(
                SpeechErrorCode.PERMISSION,
                AppStrings.get(R.string.v41_wake_error_permission, "请允许 Eta 使用麦克风后再开启唤醒词"),
            )
        }
        val minimum = AudioRecord.getMinBufferSize(
            RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minimum <= 0) {
            throw SpeechFailure(
                SpeechErrorCode.AUDIO,
                AppStrings.get(R.string.v41_wake_error_format, "设备不支持语音录音格式"),
            )
        }
        // 空闲降速时读取会停顿，缓冲区至少留 1 秒，避免停顿期间溢出丢样本。
        val bufferSize = maxOf(minimum, FRAME_BYTES * 4, RATE * 2)
        val audio = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize,
            )
        } catch (_: IllegalArgumentException) {
            throw SpeechFailure(
                SpeechErrorCode.AUDIO,
                AppStrings.get(R.string.v41_wake_error_mic_busy, "麦克风不可用，可能正被其他应用占用"),
            )
        }
        recorder = audio
        if (audio.state != AudioRecord.STATE_INITIALIZED) {
            release()
            throw micBusy()
        }
        try {
            audio.startRecording()
        } catch (_: IllegalStateException) {
            release()
            throw micBusy()
        }
        if (audio.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            release()
            throw micBusy()
        }
    }

    override fun read(buffer: ByteArray): Int {
        val audio = recorder ?: return -1
        return audio.read(buffer, 0, buffer.size)
    }

    override fun stop() {
        try {
            recorder?.stop()
        } catch (_: IllegalStateException) {
            // 初始化尚未完成或已经停止。
        }
    }

    override fun release() {
        val audio = recorder
        recorder = null
        if (audio != null) {
            try {
                audio.stop()
            } catch (_: IllegalStateException) {
                // 未启动或已停止。
            }
            audio.release()
        }
    }

    private fun micBusy() = SpeechFailure(
        SpeechErrorCode.AUDIO,
        AppStrings.get(R.string.v41_wake_error_mic_busy, "麦克风不可用，可能正被其他应用占用"),
    )

    companion object {
        const val RATE = 16_000

        /** 100 ms 一帧，与能量门限的离线切分步长一致。 */
        const val FRAME_BYTES = 3_200
    }
}

/** 唤醒链路的识别入口；[prepare] 只做配置校验，不发请求。 */
internal interface WakeRecognizer {
    /** 校验 ASR 配置与凭据；不可用时抛 [SpeechFailure]。 */
    suspend fun prepare()

    /** 识别一段 16 kHz 单声道 PCM，返回文本。 */
    suspend fun recognize(pcm: ByteArray): String
}

/**
 * 唤醒词检测循环。
 *
 * 链路：AudioRecord 16 kHz 单声道采集 → [WakeEnergyGate] 切出语音段 → 已有 ASR
 * （流式优先，非流式服务商走文件识别）→ [WakeWordMatcher] 命中即触发。
 *
 * 失败处理：
 * - 权限、ASR 凭据缺失等配置问题：立即停止采集并上报明确状态，按 [CONFIG_RECHECK_MS]
 *   慢速复查，不空转、不静音吞错。
 * - 麦克风被占用或读取失败：指数退避重试，不崩溃。
 * - 识别期网络/服务端错误：短退避后继续监听。
 */
internal class WakeWordDetector(
    private val phrases: () -> List<String>,
    private val enabled: () -> Boolean,
    private val createSource: () -> WakeAudioSource,
    private val recognizer: WakeRecognizer,
    private val canListen: () -> Boolean = { true },
    private val onTrigger: (WakeWordMatcher.Match) -> Unit,
    private val onStatus: (WakeWordStatus) -> Unit,
    private val gateConfig: WakeEnergyGate.Config = WakeEnergyGate.Config(),
) {
    @Volatile
    private var stopRequested = false

    @Volatile
    private var activeSource: WakeAudioSource? = null

    /** 立即停止当前采集并让 [run] 返回；用户关闭开关或唤醒触发后由服务调用。 */
    fun requestStop() {
        stopRequested = true
        activeSource?.stop()
    }

    suspend fun run() = withContext(Dispatchers.IO) {
        var backoffMs = INITIAL_BACKOFF_MS
        while (coroutineContext.isActive && !stopRequested) {
            if (!enabled()) break
            if (!canListen()) {
                onStatus(WakeWordStatus(phase = WakeWordPhase.WAITING))
                delay(CAN_LISTEN_POLL_MS)
                continue
            }
            try {
                recognizer.prepare()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // 配置类问题不会自己变好：不上麦克风、慢速复查，不静默空转。
                onStatus(problemStatus(error))
                delay(CONFIG_RECHECK_MS)
                continue
            }

            val source = createSource()
            activeSource = source
            try {
                source.open()
            } catch (error: CancellationException) {
                source.release()
                activeSource = null
                throw error
            } catch (error: Exception) {
                source.release()
                activeSource = null
                onStatus(problemStatus(error))
                if (problemOf(error) == WakeWordProblem.PERMISSION) {
                    delay(CONFIG_RECHECK_MS)
                } else {
                    // 麦克风被占用：指数退避重试，不崩。
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
                }
                continue
            }
            backoffMs = INITIAL_BACKOFF_MS

            try {
                val triggered = listen(source)
                if (triggered) {
                    // 触发后立刻把麦克风让给助手浮窗，再进入冷却。
                    source.release()
                    activeSource = null
                    onStatus(WakeWordStatus(phase = WakeWordPhase.WAITING))
                    delay(TRIGGER_COOLDOWN_MS)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!stopRequested) {
                    onStatus(problemStatus(error))
                    delay(RECOGNIZE_BACKOFF_MS)
                }
            } finally {
                source.release()
                activeSource = null
            }
        }
        onStatus(WakeWordStatus(phase = WakeWordPhase.STOPPED))
    }

    /** 返回 true 表示本次命中唤醒词。 */
    private suspend fun listen(source: WakeAudioSource): Boolean {
        val gate = WakeEnergyGate(gateConfig)
        val buffer = ByteArray(AudioRecordWakeSource.FRAME_BYTES)
        onStatus(WakeWordStatus(phase = WakeWordPhase.LISTENING))
        while (coroutineContext.isActive && !stopRequested && enabled()) {
            val count = source.read(buffer)
            if (stopRequested || !coroutineContext.isActive) return false
            if (count <= 0 || count % 2 != 0) {
                throw SpeechFailure(
                    SpeechErrorCode.AUDIO,
                    AppStrings.get(R.string.v41_wake_error_capture, "麦克风读取失败"),
                )
            }
            val frame = if (count == buffer.size) buffer else buffer.copyOf(count)
            for (segment in gate.feed(frame)) {
                if (handleSegment(segment)) return true
                if (stopRequested) return false
            }
            // 空闲降速：长时间没有语音时降低读取频率，检测到静音后逐步拉长停顿。
            val pause = idlePauseMs(gate)
            if (pause > 0L) delay(pause)
        }
        return false
    }

    private suspend fun handleSegment(segment: WakeEnergyGate.Segment): Boolean {
        onStatus(WakeWordStatus(phase = WakeWordPhase.RECOGNIZING))
        val text = try {
            recognizer.recognize(segment.pcm)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // 配置失效必须冒泡到外层重新 prepare；其余错误只上报后继续监听。
            if (problemOf(error) == WakeWordProblem.ASR_UNCONFIGURED) throw error
            onStatus(problemStatus(error))
            return false
        }
        val match = WakeWordMatcher.match(text, phrases()) ?: return false
        onStatus(WakeWordStatus(phase = WakeWordPhase.WAITING, lastPhrase = match.phrase))
        onTrigger(match)
        return true
    }

    private fun idlePauseMs(gate: WakeEnergyGate): Long = when {
        gate.speaking -> 0L
        gate.idleMs < IDLE_SLOWDOWN_MS -> 0L
        gate.idleMs < IDLE_DEEP_MS -> IDLE_PAUSE_MS
        else -> IDLE_DEEP_PAUSE_MS
    }

    private fun problemStatus(error: Throwable): WakeWordStatus = WakeWordStatus(
        phase = WakeWordPhase.WAITING,
        problem = problemOf(error),
        detail = (error as? SpeechFailure)?.userMessage ?: AppStrings.get(
            R.string.v41_wake_error_recognize,
            "唤醒词识别失败，稍后自动重试",
        ),
    )

    private fun problemOf(error: Throwable): WakeWordProblem {
        val code = (error as? SpeechFailure)?.code ?: return if (error is SecurityException) {
            WakeWordProblem.PERMISSION
        } else {
            WakeWordProblem.ERROR
        }
        return when (code) {
            SpeechErrorCode.PERMISSION -> WakeWordProblem.PERMISSION
            SpeechErrorCode.CONFIGURATION,
            SpeechErrorCode.CREDENTIALS,
            SpeechErrorCode.AUTHENTICATION,
            -> WakeWordProblem.ASR_UNCONFIGURED
            SpeechErrorCode.AUDIO -> WakeWordProblem.MICROPHONE_BUSY
            else -> WakeWordProblem.ERROR
        }
    }

    companion object {
        const val INITIAL_BACKOFF_MS = 1_000L
        const val MAX_BACKOFF_MS = 30_000L
        const val RECOGNIZE_BACKOFF_MS = 1_500L
        const val CONFIG_RECHECK_MS = 60_000L
        const val CAN_LISTEN_POLL_MS = 2_000L
        const val TRIGGER_COOLDOWN_MS = 2_500L
        const val IDLE_SLOWDOWN_MS = 1_500
        const val IDLE_DEEP_MS = 10_000
        const val IDLE_PAUSE_MS = 60L
        const val IDLE_DEEP_PAUSE_MS = 150L
        const val RECOGNIZE_TIMEOUT_MS = 20_000L
    }
}

/** 把整段 PCM 装进一个已关闭的通道，供流式识别按序消费。 */
internal fun pcmChannel(pcm: ByteArray): Channel<ByteArray> {
    val channel = Channel<ByteArray>(Channel.UNLIMITED)
    for (frame in pcmFrames(pcm)) channel.trySend(frame)
    channel.close()
    return channel
}

/** 流式识别超时上限：唤醒链路不能长时间占住识别通道。 */
internal suspend fun <T> withWakeTimeout(block: suspend () -> T): T =
    withTimeout(WakeWordDetector.RECOGNIZE_TIMEOUT_MS) { block() }

/** 唤醒链路里哪些异常必须继续向上抛（协程取消不能被当成识别失败吞掉）。 */
internal fun Throwable.isFatalForWake(): Boolean =
    this is CancellationException && this !is TimeoutCancellationException
