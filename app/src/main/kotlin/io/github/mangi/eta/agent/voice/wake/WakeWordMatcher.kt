package io.github.mangi.eta.agent.voice.wake

/**
 * 唤醒词文本匹配。
 *
 * 纯 Kotlin 实现，不依赖任何 Android 类型，可直接进纯 JVM 单测。
 *
 * 识别结果与配置词都走同一套归一化（丢弃空白与标点、统一小写），因此
 * `Eta Eta`、`eta,eta!`、`E T A  E T A` 命中同一个词；归一化后长度不足
 * [MIN_PHRASE_LENGTH] 的词直接丢弃——单字/单字母在连续语音里必然误触发。
 *
 * 拉丁词额外要求两侧不是 ASCII 字母数字，避免 `beta beta`、`metadata` 这类
 * 包含唤醒词子串的正常语句被当成唤醒；中文词没有词边界，不做该限制，
 * 所以 `好，Eta Eta` 与 `我说小艺小艺今天天气` 都能命中。
 */
internal object WakeWordMatcher {

    /** 默认唤醒词；用户可在设置页改写。 */
    const val DEFAULT_PHRASE: String = "Eta Eta"

    /** 默认中文别名：覆盖 ASR 把 "Eta Eta" 听成同音字的情况。 */
    val DEFAULT_ALIASES: List<String> = listOf("伊塔伊塔", "艾塔艾塔", "伊塔艾塔")

    /** 归一化后的最小长度；短于此的词不参与匹配。 */
    const val MIN_PHRASE_LENGTH: Int = 2

    /** 归一化后的最大长度；长于此的词视为配置错误，不参与匹配。 */
    const val MAX_PHRASE_LENGTH: Int = 32

    /**
     * @param phrase 命中的配置词原文。
     * @param remainder 唤醒词之后的首句；唤醒词后没有内容时为空串。
     * @param normalized 归一化后的整段识别文本。
     */
    data class Match(
        val phrase: String,
        val remainder: String,
        val normalized: String,
    )

    /** 只保留字母与数字（含 CJK），统一小写。 */
    fun normalize(text: String): String {
        val builder = StringBuilder(text.length)
        for (character in text) {
            if (character.isLetterOrDigit()) builder.append(character.lowercaseChar())
        }
        return builder.toString()
    }

    /**
     * 主词与别名合并成候选表：归一化后过短或过长的词被丢弃，归一化形式重复的只保留第一次出现。
     * 返回的是用户原文（便于展示与回显），主词排最前。
     */
    fun phrases(phrase: String, aliases: Collection<String>): List<String> {
        val seen = LinkedHashSet<String>()
        val kept = mutableListOf<String>()
        for (candidate in listOf(phrase) + aliases) {
            val value = normalize(candidate)
            if (value.length in MIN_PHRASE_LENGTH..MAX_PHRASE_LENGTH && seen.add(value)) {
                kept += candidate.trim()
            }
        }
        return kept
    }

    /** 命中即返回；未命中返回 null。多个词同时命中时取最早出现、其次最长的那个。 */
    fun match(transcript: String, phrases: Collection<String>): Match? {
        if (transcript.isBlank()) return null
        val candidates = phrases.mapNotNull { raw ->
            val value = normalize(raw)
            if (value.length in MIN_PHRASE_LENGTH..MAX_PHRASE_LENGTH) raw to value else null
        }
        if (candidates.isEmpty()) return null

        val normalizedText = StringBuilder(transcript.length)
        // 每个归一化字符在原文中的结束下标（不含），用于还原唤醒词之后的首句。
        val originalEnd = ArrayList<Int>(transcript.length)
        for (index in transcript.indices) {
            val character = transcript[index]
            if (!character.isLetterOrDigit()) continue
            normalizedText.append(character.lowercaseChar())
            originalEnd.add(index + 1)
        }
        val text = normalizedText.toString()
        if (text.isEmpty()) return null

        var bestStart = -1
        var bestEnd = -1
        var bestPhrase = ""
        for ((raw, value) in candidates) {
            var from = 0
            while (from <= text.length - value.length) {
                val start = text.indexOf(value, from)
                if (start < 0) break
                val end = start + value.length
                if (boundaryOk(transcript, originalEnd, start, end, value)) {
                    if (bestStart < 0 || start < bestStart || (start == bestStart && end > bestEnd)) {
                        bestStart = start
                        bestEnd = end
                        bestPhrase = raw
                    }
                    break
                }
                from = start + 1
            }
        }
        if (bestStart < 0) return null
        return Match(
            phrase = bestPhrase,
            remainder = remainder(transcript, originalEnd[bestEnd - 1]),
            normalized = text,
        )
    }

    fun matches(transcript: String, phrases: Collection<String>): Boolean = match(transcript, phrases) != null

    /** 拉丁词两侧不得紧邻 ASCII 字母数字；含非 ASCII 字符的词（中英混排、纯中文）不做边界限制。 */
    private fun boundaryOk(
        transcript: String,
        originalEnd: List<Int>,
        start: Int,
        end: Int,
        phrase: String,
    ): Boolean {
        if (phrase.any { it.code >= 128 }) return true
        val before = if (start == 0) null else transcript.getOrNull(originalEnd[start - 1] - 1)
        val after = transcript.getOrNull(originalEnd[end - 1])
        return !isAsciiWordChar(before) && !isAsciiWordChar(after)
    }

    private fun isAsciiWordChar(character: Char?): Boolean = character != null &&
        (character in 'a'..'z' || character in 'A'..'Z' || character in '0'..'9')

    private fun remainder(transcript: String, from: Int): String =
        transcript.substring(from).trimStart { !it.isLetterOrDigit() }.trim()
}
