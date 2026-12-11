package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient

/**
 * 分层压缩的两条纯策略。
 *
 * 摘要请求有成本、有延迟，还有失败风险；真正便宜的回收空间是**裁剪工具结果体积**。
 * 因此压缩分两层：先按体积裁剪，仍然超限才走模型摘要。
 *
 * 全部是纯函数，不依赖 Android 也不依赖 provider，可直接单测。
 */
internal object LayeredCompaction {

    /** 单条工具结果保留的字符上限；超出部分只留首尾与省略标记。 */
    const val MAX_TOOL_RESULT_CHARS = 4_000

    /** 裁剪时保留的首部字符数：工具结果的开头通常就是结论与结构。 */
    const val HEAD_CHARS = 2_400

    /** 裁剪时保留的尾部字符数：错误码、退出状态、汇总行往往在末尾。 */
    const val TAIL_CHARS = 1_200

    private const val TOOL_ROLE = "tool"
    private const val ASSISTANT_ROLE = "assistant"

    private val PIN_MARKERS = listOf(
        "结论：", "结论:",
        "最终结论", "已确认", "已验证", "关键结论", "重要结论",
        "CONCLUSION:", "VERIFIED:", "CONFIRMED:", "RESULT:",
    )

    private val PIN_PATTERNS = listOf(
        // 明确的失败/成功结论行比成功日志更值得钉住。
        Regex("""(?i)\b(error|failed|failure|exception|timeout|denied|refused)\b[:：]"""),
        Regex("""(?i)\b(exit code|exit status|status code)\b\s*[:=]?\s*\d+"""),
        Regex("""\b\d{3}\s+(?:OK|Not Found|Forbidden|Unauthorized|Internal Server Error)\b"""),
        // 路径、包名、标识与数值是后续步骤最常回查的东西。
        Regex("""(?:^|\s)(/[\w./-]{4,})"""),
        Regex("""\b(?:[a-zA-Z_][\w]*\.){2,}[a-zA-Z_][\w]*\b"""),
    )

    /** 钉住后保留的字符上限：结论要原文保留，但不能把整段日志钉住。 */
    const val MAX_PINNED_CHARS = 600

    /**
     * 工具结果体积优先裁剪。
     *
     * 只动 `role == "tool"` 的消息：助手结论与用户原话一个字都不改，
     * 工具结果里的首尾（结论与状态）也保留，只裁中间的大块正文。
     *
     * @return 实际裁掉的字符数；0 表示无需裁剪。
     */
    fun trimToolResults(
        messages: List<AgentModelClient.ConversationMessage>,
        maxChars: Int = MAX_TOOL_RESULT_CHARS,
    ): List<AgentModelClient.ConversationMessage> = messages.map { message ->
        if (message.role != TOOL_ROLE) return@map message
        val content = message.content
        if (content.length <= maxChars) return@map message
        message.copy(content = clipped(content, maxChars))
    }

    /**
     * 把单段超长文本压到 [maxChars] 以内，保留首 [headChars] 与尾 [tailChars]。
     *
     * 预算不足以同时放下首尾时优先保头部：结论与结构在前面，末尾的汇总行丢了还能重跑工具拿回来。
     * 省略标记的长度计入预算，裁剪结果不会超出 [maxChars]。
     */
    fun clipped(
        text: String,
        maxChars: Int = MAX_TOOL_RESULT_CHARS,
        headChars: Int = HEAD_CHARS,
        tailChars: Int = TAIL_CHARS,
    ): String {
        if (text.length <= maxChars) return text
        val budget = (maxChars - MARKER_RESERVE).coerceAtLeast(MIN_CLIPPED_CHARS)
        val head = headChars.coerceAtMost(budget)
        val tail = tailChars.coerceAtMost((budget - head).coerceAtLeast(0))
        val omitted = text.length - head - tail
        if (omitted <= 0) return text
        return buildString {
            append(text, 0, head)
            append(OMITTED_MARKER).append(omitted).append(" 字符]\n")
            if (tail > 0) append(text, text.length - tail, text.length)
        }
    }

    /**
     * 该消息是否属于「关键结论」，摘要时必须原样保留、不参与压缩。
     *
     * 判定只看助手消息：用户原话本来就由 [AgentContextCompactor] 单独保护，
     * 工具结果已经由 [trimToolResults] 按体积裁剪过一轮。
     */
    fun isPinned(message: AgentModelClient.ConversationMessage): Boolean {
        if (message.role != ASSISTANT_ROLE) return false
        val content = message.content
        if (content.isBlank()) return false
        if (PIN_MARKERS.any { content.contains(it, ignoreCase = true) }) return true
        return PIN_PATTERNS.any { it.containsMatchIn(content) }
    }

    /**
     * 关键结论钉住不参与摘要。
     *
     * 钉住的消息整体从摘要输入中剔除，改由调用方在摘要后原样回填；
     * 单条超过 [maxChars] 的钉住内容仍会裁剪，避免一条巨型结论把压缩收益吃光。
     */
    fun pinned(
        messages: List<AgentModelClient.ConversationMessage>,
        maxChars: Int = MAX_PINNED_CHARS,
    ): List<AgentModelClient.ConversationMessage> = messages
        .filter(::isPinned)
        .map { message ->
            if (message.content.length <= maxChars) message
            else message.copy(content = clipped(message.content, maxChars, headChars = maxChars, tailChars = 0))
        }

    /**
     * 摘要输入：先裁工具结果，再剔除钉住的结论。
     *
     * 钉住判定按内容而非 messageId：Assistant 消息进摘要前已经丢失 `_eta_message_id`
     * （[AgentConversationCodec.fromJsonObject] 仍会读，但运行期消息常无该字段），
     * 按 id 匹配会让无 id 的结论既被摘要又原样回填，与「未参与摘要」自相矛盾。
     */
    fun summarizeInput(
        messages: List<AgentModelClient.ConversationMessage>,
        maxToolResultChars: Int = MAX_TOOL_RESULT_CHARS,
    ): List<AgentModelClient.ConversationMessage> {
        val trimmed = trimToolResults(messages, maxToolResultChars)
        val pinnedContents = trimmed.filter(::isPinned).mapTo(mutableSetOf()) { it.content }
        return trimmed.filterNot { it.content in pinnedContents }
    }

    /**
     * 分层决策：先看裁剪能不能把上下文压回阈值内，不够再走模型摘要。
     *
     * @param beforeChars 当前上下文估算字符数。
     * @param targetChars 期望压到的字符数。
     * @return 需要执行的动作。
     */
    fun plan(
        beforeChars: Int,
        targetChars: Int,
        trimmableChars: Int,
    ): LayeredAction {
        if (beforeChars <= targetChars) return LayeredAction.None
        if (trimmableChars >= beforeChars - targetChars) return LayeredAction.TrimToolResults
        return LayeredAction.TrimThenSummarize
    }

    /** 摘要请求在钉住结论之后如何回填：摘要在前，钉住的结论紧随其后，保持时间顺序可读。 */
    fun reattach(
        summaryMessage: AgentModelClient.ConversationMessage,
        pinnedMessages: List<AgentModelClient.ConversationMessage>,
    ): List<AgentModelClient.ConversationMessage> {
        if (pinnedMessages.isEmpty()) return listOf(summaryMessage)
        val header = pinnedMessages.joinToString("\n") { message ->
            "[钉住的原始结论 · 未参与摘要]\n${message.content}"
        }
        return listOf(
            summaryMessage.copy(
                content = "${summaryMessage.content}\n\n$header",
            ),
        )
    }

    enum class LayeredAction {
        None,
        TrimToolResults,
        TrimThenSummarize,
    }

    private const val OMITTED_MARKER = "\n[…已裁剪 "
    private const val MIN_CLIPPED_CHARS = 64
    /** 省略标记连同被裁字符数与换行的最坏长度；裁剪预算按它预留。 */
    private const val MARKER_RESERVE = 48

    /** 摘要指令里追加的分层说明。 */
    const val LAYERED_INSTRUCTIONS =
        "工具结果的大段原始输出（长日志、整文件内容、网页全文）已在送入前按体积裁剪，" +
            "摘要中不要复述被裁剪的中间内容，只保留结论、路径、标识、错误码与数值。" +
            "标有「钉住的原始结论」的片段是未经压缩的关键结论，必须原样保留，不得改写或与其它内容合并。"
}
