package io.github.mangi.eta.ui.widgets

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AndroidAgentLogger

/**
 * 小组件动作接收器。
 *
 * 「新对话」直接进主界面；「打开某条会话」带会话 ID 进主界面；「刷新」重新读库。
 * 未配置服务商时给出 Toast 提示而不是直接跳进一个无法发消息的界面。
 */
internal class EtaWidgetActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        when (action) {
            EtaEntryPoints.ACTION_WIDGET_OPEN_CONVERSATION -> {
                val conversationId = intent.getStringExtra(EtaEntryPoints.EXTRA_CONVERSATION_ID)
                runCatching {
                    context.startActivity(
                        EtaEntryPoints.mainIntent(
                            context = context,
                            action = if (conversationId.isNullOrBlank()) {
                                EtaEntryPoints.ACTION_NEW_CONVERSATION
                            } else {
                                EtaEntryPoints.ACTION_OPEN_CONVERSATION_ID
                            },
                            conversationId = conversationId,
                        ),
                    )
                }.onFailure { failure ->
                    AndroidAgentLogger.warn("Widget open failed: type=${failure.javaClass.simpleName}")
                    toast(context, R.string.v41_security_entry_no_provider)
                }
            }
            EtaEntryPoints.ACTION_WIDGET_REFRESH ->
                EtaRecentWidgetProvider.refresh(context)
            else -> Unit
        }
    }

    private fun toast(context: Context, resId: Int) {
        runCatching { Toast.makeText(context, resId, Toast.LENGTH_SHORT).show() }
    }
}
