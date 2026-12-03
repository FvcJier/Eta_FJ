package io.github.mangi.eta.ui.model

import io.github.mangi.eta.data.repository.searchExcerpt
import io.github.mangi.eta.agent.model.AgentFileReferencePromptCodec

/**
 * 会话内容搜索：对完整消息流做大小写不敏感匹配。
 * 标题与预览的匹配由调用方负责；notice 文案由调用方按当前语言注入。
 */
internal fun AgentChatHomeUiState.contentMatches(
    query: String,
    noticeText: (SystemNoticeCode) -> String,
): Boolean {
    if (query.isBlank()) return true
    return messages.any { it.matchExcerpt(query, noticeText) != null }
}

internal fun AgentChatMessageUi.matchExcerpt(query: String, noticeText: (SystemNoticeCode) -> String): String? = when (this) {
    is UserMessageUi -> AgentFileReferencePromptCodec.parse(content).let { prompt ->
        prompt.request.searchExcerpt(query) ?: prompt.references.firstNotNullOfOrNull {
            it.displayName.searchExcerpt(query) ?: it.absolutePath.searchExcerpt(query)
        }
    }
    is AgentMessageUi -> content.searchExcerpt(query)
    is ThinkingMessageUi -> content.searchExcerpt(query)
    is ToolActivityMessageUi -> toolName.searchExcerpt(query) ?: command?.searchExcerpt(query)
        ?: argumentsSummary.searchExcerpt(query) ?: resultSummary?.searchExcerpt(query)
    is ToolSummaryMessageUi -> tools.firstNotNullOfOrNull { it.searchExcerpt(query) }
    is SystemNoticeMessageUi -> noticeText(code).searchExcerpt(query) ?: detail?.searchExcerpt(query)
    else -> null
}
