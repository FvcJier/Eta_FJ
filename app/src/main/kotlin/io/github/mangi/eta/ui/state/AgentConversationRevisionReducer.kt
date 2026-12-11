package io.github.mangi.eta.ui.state

import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelClient.ConversationMessage
import io.github.mangi.eta.ui.model.AgentChatMessageUi
import io.github.mangi.eta.ui.model.AgentChatUiState
import io.github.mangi.eta.ui.model.AgentMessageUi
import org.json.JSONArray
import org.json.JSONObject
import io.github.mangi.eta.ui.model.UserMessageUi

/** 以用户轮次为边界同步裁剪展示消息与模型上下文。 */
internal object AgentConversationRevisionReducer {
    data class Boundary(
        val userMessage: UserMessageUi,
        val userMessageIndex: Int,
        val historyPrefix: List<AgentModelClient.ConversationMessage>,
        val journalPrefix: List<AgentModelClient.ConversationMessage> = historyPrefix,
        val laterTurnCount: Int,
        val contextWasCompacted: Boolean,
    )

    fun boundary(state: AgentChatUiState, targetMessageId: String): Boundary? {
        val targetIndex = state.messages.indexOfFirst { it.id == targetMessageId }
        if (targetIndex < 0) return null
        val userMessageIndex = (targetIndex downTo 0).firstOrNull { index ->
            state.messages[index] is UserMessageUi
        } ?: return null
        val userMessage = state.messages[userMessageIndex] as UserMessageUi
        val userMessageIndices = state.messages.indices.filter { state.messages[it] is UserMessageUi }
        val targetUserOrdinal = userMessageIndices.indexOf(userMessageIndex)
        if (targetUserOrdinal < 0) return null
        val turnsFromEnd = userMessageIndices.size - targetUserOrdinal

        val historySlice = sliceBeforeTurnFromTail(state.history, turnsFromEnd)
        val journalSlice = sliceBeforeTurnFromTail(state.journal, turnsFromEnd)

        // 优先保留已压缩的活跃 history；只有目标轮次已被折叠或使摘要失效时，才从原始 journal 重建。
        val (historyPrefix, compacted) = when {
            historySlice != null && !historySlice.invalidatesSummary -> {
                historySlice.prefix to false
            }
            journalSlice != null && !journalSlice.invalidatesSummary -> {
                journalSlice.prefix to false
            }
            historySlice != null -> {
                historySlice.cleanedPrefix to true
            }
            else -> {
                emptyList<AgentModelClient.ConversationMessage>() to true
            }
        }
        val journalPrefix = if (state.journal.isNotEmpty()) {
            journalSlice?.cleanedPrefix ?: emptyList()
        } else {
            historyPrefix
        }

        return Boundary(
            userMessage = userMessage,
            userMessageIndex = userMessageIndex,
            historyPrefix = historyPrefix,
            journalPrefix = journalPrefix,
            laterTurnCount = turnsFromEnd - 1,
            contextWasCompacted = compacted,
        )
    }

    private data class PrefixSlice(
        val prefix: List<AgentModelClient.ConversationMessage>,
        val invalidatesSummary: Boolean,
        val cleanedPrefix: List<AgentModelClient.ConversationMessage>,
    )

    private fun sliceBeforeTurnFromTail(
        source: List<AgentModelClient.ConversationMessage>,
        turnsFromEnd: Int,
    ): PrefixSlice? {
        if (source.isEmpty()) return null
        val userIndices = source.indices.filter { source[it].role == "user" }
        // 旧版本可能已经丢失前缀；只能对已有记录做尾部对齐，不能伪造恢复。
        val retainedUserOrdinal = userIndices.size - turnsFromEnd
        val cutIndex = userIndices.getOrNull(retainedUserOrdinal) ?: return null
        val prefix = source.take(cutIndex)
        val targetTurn = prefix.sumOf { it.compactedUserTurns + if (it.role == "user") 1 else 0 } + 1
        val invalidatesSummary = prefix.any { it.contextSummary && it.summaryThroughUserTurn >= targetTurn }
        val cleanedPrefix = if (invalidatesSummary) {
            prefix.filterNot { it.contextSummary && it.summaryThroughUserTurn >= targetTurn }
        } else {
            prefix
        }
        return PrefixSlice(
            prefix = prefix,
            invalidatesSummary = invalidatesSummary,
            cleanedPrefix = cleanedPrefix,
        )
    }

    fun deleteFromTurn(state: AgentChatUiState, targetMessageId: String): AgentChatUiState? {
        val boundary = boundary(state, targetMessageId) ?: return null
        return state.copy(
            messages = state.messages.take(boundary.userMessageIndex),
            history = boundary.historyPrefix,
            journal = boundary.journalPrefix,
            messageEdit = null,
        )
    }

    fun removeSelectedFromJournal(
        state: AgentChatUiState,
        removedIds: Set<String>,
    ): List<ConversationMessage> {
        val journal = state.journal.ifEmpty { state.history }
        val visibleByHistoryId = state.messages.mapNotNull { message ->
            val linkedId = state.roleplayMessages.links[message.id]?.transcriptMessageId
            val historyId = when (message) {
                is UserMessageUi -> linkedId ?: message.id
                is AgentMessageUi -> linkedId ?: assistantHistoryId(message.id)
                else -> return@mapNotNull null
            }
            historyId to message
        }.groupBy({ it.first }, { it.second })
        val roleplayIdsByHistoryId = state.roleplayMessages.links.entries
            .groupBy { it.value.transcriptMessageId }
        val legacyIds = journal.filter {
            it.messageId.isEmpty() && it.content.isNotBlank() && (it.role == "user" || it.role == "assistant")
        }.groupingBy { it.role to it.content }.eachCount()
        val visibleByText = state.messages.mapNotNull {
            when (it) {
                is UserMessageUi -> ("user" to it.content) to it.id
                is AgentMessageUi -> ("assistant" to it.content) to it.id
                else -> null
            }
        }.groupBy({ it.first }, { it.second })
        val toolIds = mutableSetOf<String>()
        return journal.mapNotNull { entry ->
            if (entry.contextSummary) return@mapNotNull null
            val messages = visibleByHistoryId[entry.messageId].orEmpty()
            val linkedIds = roleplayIdsByHistoryId[entry.messageId].orEmpty()
                .sortedBy { it.value.blockOrder }
                .map { it.key }
            val ids = if (entry.messageId.isEmpty() && legacyIds[entry.role to entry.content] == 1) {
                listOfNotNull(visibleByText[entry.role to entry.content]?.singleOrNull())
            } else {
                linkedIds.ifEmpty { messages.map { it.id } }
            }
            if (ids.none(removedIds::contains)) return@mapNotNull entry

            if (entry.toolCallsJson.isNotBlank()) {
                runCatching { JSONArray(entry.toolCallsJson) }.getOrNull()?.let { calls ->
                    AgentConversationCodec.parseToolCalls(JSONObject().put("tool_calls", calls))
                        .mapTo(toolIds) { it.id }
                }
            }
            val remaining = ids.filterNot(removedIds::contains)
            if (remaining.isEmpty()) return@mapNotNull null
            // 重新组合仍可见的正文时，原轮次的签名和工具调用不能再随修改后的正文重放。
            val content = remaining.mapNotNull { id ->
                messages.filterIsInstance<AgentMessageUi>().firstOrNull { it.id == id }?.content
                    ?: state.roleplayOriginalContents[id]
            }
            ConversationMessage(role = entry.role, content = content.joinToString("\n\n"), messageId = entry.messageId)
                .takeIf { content.isNotEmpty() }
        }.filterNot { it.role == "tool" && it.toolCallId in toolIds }
    }

    private fun assistantHistoryId(id: String): String =
        if (id.startsWith("assistant-run-") &&
            (id.substringAfterLast('-').toIntOrNull() != null || id.endsWith("-result")) &&
            id.substringBeforeLast('-').substringAfterLast('-').toIntOrNull() != null
        ) id.substringBeforeLast('-') else id

    fun visibleMessagesForEdit(
        messages: List<AgentChatMessageUi>,
        targetMessageId: String?,
    ): List<AgentChatMessageUi> {
        if (targetMessageId == null) return messages
        val targetIndex = messages.indexOfFirst { it.id == targetMessageId }
        return if (targetIndex < 0) messages else messages.take(targetIndex + 1)
    }
}
