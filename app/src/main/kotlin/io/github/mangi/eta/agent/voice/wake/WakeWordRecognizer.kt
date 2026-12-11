package io.github.mangi.eta.agent.voice.wake

import android.content.Context
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.voice.asr.recognizeSpeechFile
import io.github.mangi.eta.agent.voice.asr.recognizeSpeechStream
import io.github.mangi.eta.agent.voice.audio.SpeechErrorCode
import io.github.mangi.eta.agent.voice.audio.SpeechFailure
import io.github.mangi.eta.agent.voice.audio.pcmToWav
import io.github.mangi.eta.agent.voice.audio.speechFailure
import io.github.mangi.eta.agent.voice.audio.validateSpeechSettings
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.AsrProvider
import io.github.mangi.eta.data.model.SpeechCredentials
import io.github.mangi.eta.data.model.SpeechSettings
import io.github.mangi.eta.data.repository.SpeechSettingsRepository
import kotlinx.coroutines.channels.ReceiveChannel

/**
 * 复用既有 ASR 的唤醒识别器。
 *
 * - 流式服务商（千问实时 / 豆包）：把切好的语音段逐帧喂进 [recognizeSpeechStream]。
 * - 其余服务商：拼成 WAV 走 [recognizeSpeechFile]。
 *
 * 无 ASR 凭据、地址非法、语音输入被关闭时在 [prepare] 抛出带明确文案的
 * [SpeechFailure]，服务据此上报“ASR 未配置”而不是静默空转。
 */
internal class WakeWordRecognizer(
    private val context: Context,
    private val loadSettings: suspend () -> SpeechSettings = { SpeechSettingsRepository.settings() },
    private val loadCredentials: suspend () -> SpeechCredentials = { SpeechSettingsRepository.credentials(context) },
    private val resolve: suspend (SpeechSettings, SpeechCredentials) -> Pair<SpeechSettings, SpeechCredentials> =
        { settings, credentials -> SpeechSettingsRepository.resolveDeepSeekFallback(settings, credentials) },
    private val recognizeStream: suspend (
        SpeechSettings,
        SpeechCredentials,
        ReceiveChannel<ByteArray>,
        () -> Unit,
        (String) -> Unit,
        () -> Unit,
        Int,
    ) -> String = ::recognizeSpeechStream,
    private val recognizeFile: suspend (
        Context,
        SpeechSettings,
        SpeechCredentials,
        ByteArray,
        (String) -> Unit,
    ) -> String = ::recognizeSpeechFile,
) : WakeRecognizer {

    private var resolved: Pair<SpeechSettings, SpeechCredentials>? = null

    override suspend fun prepare() {
        val settings = loadSettings()
        if (!settings.recognitionEnabled) {
            throw SpeechFailure(
                SpeechErrorCode.CONFIGURATION,
                AppStrings.get(R.string.v41_wake_error_asr_disabled, "请先在语音设置中开启 Eta 的语音输入"),
            )
        }
        val (config, credentials) = resolve(settings, loadCredentials())
        validateSpeechSettings(config, credentials, synthesis = false)
        resolved = config to credentials
    }

    override suspend fun recognize(pcm: ByteArray): String {
        val (config, credentials) = resolved ?: run {
            prepare()
            checkNotNull(resolved)
        }
        if (pcm.isEmpty()) return ""
        return try {
            withWakeTimeout {
                if (streaming(config)) {
                    recognizeStream(config, credentials, pcmChannel(pcm), {}, {}, {}, 0)
                } else {
                    recognizeFile(context, config, credentials, pcmToWav(pcm)) {}
                }
            }
        } catch (error: Exception) {
            if (error.isFatalForWake()) throw error
            // 识别期配置失效（凭据被清空等）由外层重新 prepare 暴露。
            throw error.speechFailure()
        }
    }

    private fun streaming(settings: SpeechSettings): Boolean =
        settings.asr == AsrProvider.QWEN_REALTIME || settings.asr == AsrProvider.DOUBAO
}
