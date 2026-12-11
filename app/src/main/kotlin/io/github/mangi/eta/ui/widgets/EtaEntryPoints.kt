package io.github.mangi.eta.ui.widgets

import android.content.Context
import android.content.Intent
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * 桌面入口（长按快捷方式 / 快捷设置磁贴 / 小组件）共用的 Intent 构造与空状态判定。
 *
 * 三个入口都必须在「未配置服务商」时给出可读的空状态而不是崩溃：这里统一用
 * [hasConfiguredProvider] 做判定，调用方据此决定是直接进主界面还是提示先配置。
 */
internal object EtaEntryPoints {

    const val ACTION_NEW_CONVERSATION = "io.github.mangi.eta.action.NEW_CONVERSATION"
    const val ACTION_CONTINUE_LAST = "io.github.mangi.eta.action.CONTINUE_LAST"
    const val ACTION_VOICE_NOTE = "io.github.mangi.eta.action.VOICE_NOTE"
    const val ACTION_OPEN_CONVERSATION_ID = MainActivity.ACTION_OPEN_CONVERSATION_ID
    const val EXTRA_CONVERSATION_ID = MainActivity.EXTRA_CONVERSATION_ID

    /** 小组件动作广播。 */
    const val ACTION_WIDGET_OPEN_CONVERSATION = "io.github.mangi.eta.action.WIDGET_OPEN_CONVERSATION"
    const val ACTION_WIDGET_REFRESH = "io.github.mangi.eta.action.WIDGET_REFRESH"

    fun mainIntent(context: Context, action: String? = null, conversationId: String? = null): Intent =
        Intent(context, MainActivity::class.java).apply {
            if (action != null) this.action = action
            if (!conversationId.isNullOrBlank()) putExtra(EXTRA_CONVERSATION_ID, conversationId)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }

    /**
     * 是否已有可用服务商。
     *
     * 只读进程内缓存，不触发任何 IO：磁贴与小组件回调都在主线程，不能阻塞。
     */
    fun hasConfiguredProvider(): Boolean = runCatching {
        ProviderRepository.cachedProviders().any { provider ->
            provider.isEnabled &&
                provider.models.any { it.isEnabled } &&
                (provider.apiKey.isNotBlank() || provider.authMode != ProviderAuthModes.API_KEY)
        }
    }.getOrDefault(false)

    /** 最近会话（不含归档）。Room 的 DAO 是 suspend，这里用 runBlocking 桥接；只在后台线程调用。 */
    fun recentConversations(context: Context, limit: Int): List<RecentConversation> = runCatching {
        runBlocking(Dispatchers.IO) {
            EtaDatabase.get(context.applicationContext).conversationDao().conversationIndex()
        }
            .asSequence()
            .filterNot { it.isArchived }
            .take(limit)
            .map { row ->
                RecentConversation(
                    id = row.id,
                    title = row.title.trim().ifBlank { row.messagePreview?.trim().orEmpty() },
                    preview = row.messagePreview?.trim().orEmpty(),
                    updatedAt = row.updatedAt,
                )
            }
            .toList()
    }.getOrDefault(emptyList())

    internal data class RecentConversation(
        val id: String,
        val title: String,
        val preview: String,
        val updatedAt: Long,
    )
}
