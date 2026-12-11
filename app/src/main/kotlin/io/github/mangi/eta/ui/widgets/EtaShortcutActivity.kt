package io.github.mangi.eta.ui.widgets

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.voice.EtaAssistantOverlayService
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.data.repository.SpeechSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * 桌面长按快捷方式的落点。
 *
 * 静态快捷方式的 intent 不能直接带「新建会话」的语义（主界面的会话状态在 Compose 里），
 * 这里只做转发：
 * - 新对话：拉起主界面并带 [EtaEntryPoints.ACTION_NEW_CONVERSATION]；
 * - 继续上次：读库取最近一条未归档会话，用主界面已支持的
 *   [EtaEntryPoints.ACTION_OPEN_CONVERSATION_ID] 打开；
 * - 语音速记：语音识别已开启且有录音权限时直接拉起助手浮窗，否则回落到主界面。
 *
 * 未配置服务商时给 Toast 并仍然打开主界面，让用户去设置页补 Key，不崩溃。
 */
internal class EtaShortcutActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val action = intent?.action ?: EtaEntryPoints.ACTION_NEW_CONVERSATION
        val configured = EtaEntryPoints.hasConfiguredProvider()
        if (!configured) {
            runCatching {
                Toast.makeText(this, R.string.v41_security_entry_no_provider, Toast.LENGTH_SHORT).show()
            }
        }
        when (action) {
            EtaEntryPoints.ACTION_CONTINUE_LAST -> openLastConversation()
            EtaEntryPoints.ACTION_VOICE_NOTE -> startVoiceNote(configured)
            else -> openMain(EtaEntryPoints.ACTION_NEW_CONVERSATION, null)
        }
        finish()
    }

    private fun openLastConversation() {
        val conversationId = runCatching {
            runBlocking(Dispatchers.IO) {
                EtaEntryPoints.recentConversations(this@EtaShortcutActivity, 1).firstOrNull()?.id
            }
        }.getOrNull()
        if (conversationId.isNullOrBlank()) {
            openMain(EtaEntryPoints.ACTION_NEW_CONVERSATION, null)
        } else {
            openMain(EtaEntryPoints.ACTION_OPEN_CONVERSATION_ID, conversationId)
        }
    }

    private fun startVoiceNote(configured: Boolean) {
        if (!configured) {
            openMain(EtaEntryPoints.ACTION_NEW_CONVERSATION, null)
            return
        }
        scope.launch {
            val recognitionEnabled = runCatching {
                SpeechSettingsRepository.settings().recognitionEnabled
            }.getOrDefault(false)
            if (!recognitionEnabled) {
                openMain(EtaEntryPoints.ACTION_VOICE_NOTE, null)
                return@launch
            }
            runCatching {
                EtaAssistantOverlayService.show(this@EtaShortcutActivity, null)
            }.onFailure { failure ->
                AndroidAgentLogger.warn("Voice note shortcut failed: type=${failure.javaClass.simpleName}")
                openMain(EtaEntryPoints.ACTION_VOICE_NOTE, null)
            }
        }
    }

    private fun openMain(action: String, conversationId: String?) {
        runCatching {
            startActivity(EtaEntryPoints.mainIntent(this, action, conversationId))
        }.onFailure { failure ->
            AndroidAgentLogger.warn("Shortcut forward failed: type=${failure.javaClass.simpleName}")
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }
}

/** 供其他入口复用的转发 Intent（磁贴、通知动作）。 */
internal fun shortcutForwardIntent(context: Context, action: String): Intent =
    Intent(context, EtaShortcutActivity::class.java)
        .setAction(action)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
