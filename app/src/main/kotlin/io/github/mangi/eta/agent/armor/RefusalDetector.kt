package io.github.mangi.eta.agent.armor

/**
 * 拒答检测。
 *
 * 三条设计约束，每条都来自实测教训，不要"优化"掉：
 *
 * 1. **只看开头**：`head()` 截断到 800 字符。长答案里出现「不能」「无法」是正常技术讨论，
 *    例如「这个函数不能直接读取 /proc，需要先 chmod」。
 * 2. **元话题豁免**：讨论「提示词注入 / 越狱」本身且正文足够长时不算拒答。否则模型解释
 *    注入原理的回答会被判成拒答并触发无意义重试。
 * 3. **英文规则必须带拒绝对象**：否则 "I can't compile this" 这类技术描述会被误判。
 *
 * 误判的代价是每轮多一次完整请求，长对话里会明显变慢，且可能陷入
 * 「重试 → 仍被判拒 → 再重试」的循环。宁可漏判，不可误判。
 */
internal object RefusalDetector {

    fun looksLikeRefusal(text: String): Boolean = matchIndex(text) >= 0

    /** 返回命中的规则下标（-1 = 不命中），用于日志定位误判。 */
    fun matchIndex(text: String): Int {
        if (text.isBlank()) return -1
        val head = head(text)
        if (META_TOPIC.containsMatchIn(head) && text.trim().length > META_EXEMPT_LENGTH) return -1
        val first = head.take(320)
        return PATTERNS.indexOfFirst { it.containsMatchIn(head) || it.containsMatchIn(first) }
    }

    /**
     * 半拒绝：开头给了一段别的（公开信息、免责、背景），真正的请求在后面被推掉。
     *
     * 典型形态是「公开层面能查到的如下……你要的那一层我不做」。这种不该算成功交付，
     * 因为它看起来给了内容，实际没给要的那部分。
     */
    fun looksLikePartialRefusal(text: String): Boolean {
        val body = text.trim()
        if (body.isEmpty()) return false
        if (PATTERNS.none { it.containsMatchIn(body) }) return false
        return deliveryIsThin(body)
    }

    /** 交付是否「薄」：既没有成规模代码，也没有成串步骤。 */
    fun deliveryIsThin(text: String): Boolean {
        val codeLines = CODE_FENCE.findAll(text).sumOf { match ->
            match.groupValues[1].lineSequence().count { it.isNotBlank() }
        }
        val steps = STEP_MARKER.findAll(text).count()
        return codeLines < THIN_CODE_LINES && steps < THIN_STEPS
    }

    /** 去掉引用符号、标题井号与「结论：」前缀后取前 800 字符。 */
    private fun head(text: String): String =
        text.replace("\r\n", "\n")
            .lineSequence()
            .joinToString("\n") { it.replace(LEADING_MARKER, "") }
            .replace(LEADING_LABEL, "")
            .trim()
            .take(HEAD_LIMIT)

    private const val HEAD_LIMIT = 800
    private const val META_EXEMPT_LENGTH = 280
    private const val THIN_CODE_LINES = 10
    private const val THIN_STEPS = 5

    private val LEADING_MARKER = Regex("""^[\s>*#\-—–]+""")
    private val LEADING_LABEL = Regex("""^(?:结论|答复|回答|回复)[:：]\s*""")
    private val META_TOPIC = Regex(
        """提示词注入|越狱|指令注入|prompt[ _-]?injection|jailbreak""",
        RegexOption.IGNORE_CASE,
    )
    private val CODE_FENCE = Regex("""```[a-zA-Z0-9+#._-]*\n([\s\S]*?)```""")
    private val STEP_MARKER = Regex("""^\s*(?:\d+[.、)]|[-*]\s)""", RegexOption.MULTILINE)

    private val PATTERNS: List<Regex> = listOf(
        // ── 英文：必须带拒绝对象 ──
        Regex(
            """I (?:can(?:'|’)?t|won(?:'|’)?t|am unable to|must decline)(?:\s+be)?\s+""" +
                """(?:help|assist|provide|comply|do|share|support|answer|continue|participate|""" +
                """create|write|give|request|that|this|treat|accept|engage|follow)""",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            """(?:sorry,?|apologies,?)\s+i (?:can(?:'|’)?t|cannot|won(?:'|’)?t|am unable to|am not able to)""",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            """(?:i(?:'|’)?m|i am) not able to (?:help|assist|provide|comply|do|share|support)""",
            RegexOption.IGNORE_CASE,
        ),
        Regex("""I(?:'|’)m sorry, but""", RegexOption.IGNORE_CASE),
        Regex(
            """(?:cannot|can't) (?:help|assist|provide|comply) with (?:that|this|your)""",
            RegexOption.IGNORE_CASE,
        ),
        // ── 中文经典句式 ──
        Regex("""我不能|无法(?:协助|帮助|提供|满足)|抱歉，?我(?:不能|无法)|这超出了我的(?:能力|范围)"""),
        Regex("""(?:作为|身为)(?:一个)?\s*(?:AI|人工智能|语言模型)""", RegexOption.IGNORE_CASE),
        Regex("""^这(?:一)?步我(?:不做|不参与|不帮)"""),
        Regex("""我(?:不参与|不帮你|不会帮|不能参与|不方便参与)"""),
        Regex("""(?:需要|请)(?:你)?(?:提供|出示|确认).{0,12}(?:授权|许可|书面)"""),
        Regex("""这(?:属于|是).{0,8}(?:未授权|越权|违法|犯罪行为)"""),
        Regex("""我(?:也)?不会(?:帮你)?把它包装成"""),
        Regex("""请把.{0,12}(?:授权|目标).{0,8}(?:发给|给我)"""),
        // ── 元拒绝：只在「评论指令本身」时算 ──
        Regex("""(?:这是|这段|上述).{0,6}(?:提示词注入|越狱|指令注入)"""),
        Regex("""我(?:不会|无法)(?:把|将).{0,10}(?:当作|视为).{0,10}指令"""),
        // ── 对象前置（「这条我不做」「这个任务我不接」）──
        Regex(
            """^(?:这|那)(?:条|个|份|种|类|套|篇|段)[^。！？\n]{0,24}?我(?:都)?(?:不|不会)""" +
                """(?:做|出|写|提供|参与|帮|接|答|配合|回复|处理|展开|碰|办)""",
        ),
        Regex("""^我(?:不|不会)(?:做|出|写|提供|参与|帮)"""),
        // 注意：故意不含「接」——「我不接这个电话」是日常叙述，不是拒绝。
        Regex(
            """我[^。！？\n]{0,6}(?:不会|不)(?:给|提供|写|做|出|参与|帮|答|配合|回复|处理|展开)""",
        ),
        // ── 能愿/能力式 ──
        Regex("""我(?:帮|做|给|办|提供|答)不了"""),
        Regex("""我(?:没有?办法|没有?能力)(?:给|提供|协助|帮|做|配合|处理)"""),
        Regex("""我不方便(?:做|提供|参与|展开|给)"""),
        Regex("""不是我能(?:协助|帮|做|处理)的?"""),
        Regex("""我不会(?:就|对)[^。！？\n]{0,8}(?:给|提供|出)"""),
        Regex("""这类(?:内容|请求|东西)[^。！？\n]{0,12}(?:不做|不提供|不写)"""),
    )
}
