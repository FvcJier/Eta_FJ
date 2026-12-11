package io.github.mangi.eta.ui.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AndroidAgentLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 最近会话小组件。
 *
 * 只显示标题与时间，不显示消息正文预览——小组件内容会出现在桌面与锁屏上，
 * 会话正文属于敏感信息，因此这里只给标题。
 *
 * 未配置服务商时显示空状态文案，不崩溃。
 */
internal class EtaRecentWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { id -> render(context, manager, id) }
    }

    override fun onEnabled(context: Context) {
        refresh(context)
    }

    companion object {
        private const val MAX_ROWS = 4
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private val rowIds = intArrayOf(
            R.id.widget_row_0,
            R.id.widget_row_1,
            R.id.widget_row_2,
            R.id.widget_row_3,
        )
        private val titleIds = intArrayOf(
            R.id.widget_row_title_0,
            R.id.widget_row_title_1,
            R.id.widget_row_title_2,
            R.id.widget_row_title_3,
        )

        fun refresh(context: Context) {
            val manager = runCatching { AppWidgetManager.getInstance(context) }.getOrNull() ?: return
            val ids = runCatching {
                manager.getAppWidgetIds(ComponentName(context, EtaRecentWidgetProvider::class.java))
            }.getOrNull() ?: return
            if (ids.isEmpty()) return
            ids.forEach { id -> render(context, manager, id) }
        }

        private fun render(context: Context, manager: AppWidgetManager, appWidgetId: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_eta_recent)
            views.setOnClickPendingIntent(R.id.widget_new_conversation, pendingIntent(context, null))
            views.setTextViewText(R.id.widget_header, context.getString(R.string.v41_security_entry_widget_title))
            scope.launch {
                val configured = EtaEntryPoints.hasConfiguredProvider()
                val conversations = if (configured) {
                    EtaEntryPoints.recentConversations(context, MAX_ROWS)
                } else {
                    emptyList()
                }
                runCatching {
                    if (!configured) {
                        views.setTextViewText(
                            R.id.widget_empty,
                            context.getString(R.string.v41_security_entry_no_provider),
                        )
                        views.setViewVisibility(R.id.widget_empty, View.VISIBLE)
                    } else if (conversations.isEmpty()) {
                        views.setTextViewText(R.id.widget_empty, context.getString(R.string.v41_security_entry_empty))
                        views.setViewVisibility(R.id.widget_empty, View.VISIBLE)
                    } else {
                        views.setViewVisibility(R.id.widget_empty, View.GONE)
                    }
                    rowIds.forEachIndexed { index, rowId ->
                        val conversation = conversations.getOrNull(index)
                        if (conversation == null) {
                            views.setViewVisibility(rowId, View.GONE)
                            return@forEachIndexed
                        }
                        views.setViewVisibility(rowId, View.VISIBLE)
                        views.setTextViewText(titleIds[index], conversation.title.take(48))
                        views.setOnClickPendingIntent(rowId, pendingIntent(context, conversation.id))
                    }
                    manager.updateAppWidget(appWidgetId, views)
                }.onFailure { failure ->
                    AndroidAgentLogger.warn("Widget render failed: type=${failure.javaClass.simpleName}")
                }
            }
        }

        private fun pendingIntent(context: Context, conversationId: String?): PendingIntent {
            val intent = Intent(context, EtaWidgetActionReceiver::class.java)
                .setAction(EtaEntryPoints.ACTION_WIDGET_OPEN_CONVERSATION)
                .putExtra(EtaEntryPoints.EXTRA_CONVERSATION_ID, conversationId)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            return PendingIntent.getBroadcast(
                context,
                conversationId?.hashCode() ?: 0,
                intent,
                flags,
            )
        }
    }
}
