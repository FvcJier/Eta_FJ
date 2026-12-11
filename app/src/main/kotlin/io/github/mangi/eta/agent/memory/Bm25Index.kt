package io.github.mangi.eta.agent.memory

import kotlin.math.ln
import kotlin.math.pow

/**
 * 长期记忆事实的检索视图。
 *
 * 刻意不依赖 Room 实体：检索是纯计算，实体到这里的映射由 repository 完成，
 * 这样 [Bm25Index] 可以在纯 JVM 单测里直接跑，不需要 Android 运行时。
 */
internal data class MemoryFactDocument(
    val id: String,
    val text: String,
    val category: String = "",
    val confidence: Float = 1f,
    val updatedAt: Long = 0L,
    val lastUsedAt: Long = 0L,
    /** 0 表示不过期。 */
    val expiresAt: Long = 0L,
    val confirmed: Boolean = false,
)

/** 一次检索命中：总分与各加权分量，便于在设置页与日志里解释排序来源。 */
internal data class Bm25Hit(
    val id: String,
    val score: Double,
    val lexicalScore: Double,
    val confidenceWeight: Double,
    val recencyWeight: Double,
)

/**
 * 纯 Kotlin 的 BM25 倒排检索。
 *
 * 分词按中英文分别处理：
 * - 中文（以及假名、谚文）按字 + 相邻二元（bigram）混合：单字保证召回，二元提供词级区分度，
 *   不引入分词词典，也就不需要随包分发模型。
 * - 英文与数字按连续字母数字串成词，统一小写；撇号直接剔除，`don't` 归一为 `dont`。
 *
 * 打分是标准 BM25（k1 词频饱和、b 文档长度归一化、idf 带 0.5 平滑且不为负），
 * 再乘两个有界权重：置信度与时间衰减。两者都只做缩放，不会让一条命中从无到有，
 * 因此与词法相关性冲突时不会把无关事实顶上来。
 *
 * 全部函数都是纯函数：语料由调用方传入，索引不持有状态，也不缓存任何文档。
 */
internal object Bm25Index {
    const val DEFAULT_K1 = 1.2
    const val DEFAULT_B = 0.75
    const val DEFAULT_LIMIT = 8
    /** 时间衰减半衰期：30 天前的同类事实权重减半。 */
    const val DEFAULT_HALF_LIFE_MS = 30L * 24L * 60L * 60L * 1000L
    /** 衰减下限：再旧的事实也保留四分之一权重，避免长尾事实彻底检索不到。 */
    const val MIN_RECENCY_WEIGHT = 0.25
    /** 置信度权重下限：置信度为 0 的事实仍可被检索到，只是排在后面。 */
    const val MIN_CONFIDENCE_WEIGHT = 0.5

    private const val APOSTROPHES = "'’ʼ`"

    /**
     * 中英文混合分词。中文按字与二元混合，英文按词。
     *
     * 英文与数字各自成词：连续的字母是一个词，连续的数字是另一个词，`BM25` 不与相邻的字母粘连。
     * 返回的 token 允许重复（调用方自行统计词频），同一段文本的分词结果只取决于文本本身。
     */
    fun tokenize(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val tokens = ArrayList<String>(text.length)
        val word = StringBuilder()
        var previousCjk: Char? = null
        fun flushWord() {
            if (word.isNotEmpty()) {
                tokens += word.toString()
                word.setLength(0)
            }
        }
        for (raw in text) {
            val ch = if (raw in APOSTROPHES) continue else raw
            when {
                isCjk(ch) -> {
                    flushWord()
                    tokens += ch.toString()
                    previousCjk?.let { tokens += "$it$ch" }
                    previousCjk = ch
                }
                ch.isLetterOrDigit() -> {
                    val firstOfRun = word.isEmpty() || word.last().isDigit() != ch.isDigit()
                    if (firstOfRun) {
                        flushWord()
                        word.append(ch.lowercaseChar())
                    } else {
                        word.append(ch.lowercaseChar())
                        if (ch.isDigit()) {
                            // 数字串单独成词，不与后续字母粘连。
                            flushWord()
                        }
                    }
                    previousCjk = null
                }
                else -> {
                    flushWord()
                    previousCjk = null
                }
            }
        }
        flushWord()
        return tokens
    }

    /** 中文、假名与谚文：这些文字没有空格分词，按字与二元切分。 */
    private fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF || // CJK 统一表意文字
            code in 0x3400..0x4DBF || // 扩展 A
            code in 0xF900..0xFAFF || // 兼容表意文字
            code in 0x3040..0x30FF || // 平假名与片假名
            code in 0xAC00..0xD7AF // 谚文音节
    }

    /** 带平滑的非负 idf；文档数未知或词频越界时返回 0。 */
    fun idf(documentCount: Int, documentFrequency: Int): Double {
        if (documentCount <= 0) return 0.0
        val frequency = documentFrequency.coerceIn(0, documentCount)
        return ln(1.0 + (documentCount - frequency + 0.5) / (frequency + 0.5))
    }

    /** 单个词项在单个文档上的 BM25 贡献。 */
    fun termScore(
        termFrequency: Int,
        documentLength: Int,
        averageLength: Double,
        idf: Double,
        k1: Double = DEFAULT_K1,
        b: Double = DEFAULT_B,
    ): Double {
        if (termFrequency <= 0 || idf <= 0.0) return 0.0
        val lengthNorm = if (averageLength <= 0.0) 1.0 else 1.0 - b + b * (documentLength / averageLength)
        val denominator = termFrequency + k1 * lengthNorm
        if (denominator <= 0.0) return 0.0
        return idf * (termFrequency * (k1 + 1.0)) / denominator
    }

    /** 置信度权重：线性映射到 [MIN_CONFIDENCE_WEIGHT, 1.0]。 */
    fun confidenceWeight(confidence: Float): Double {
        val clamped = confidence.toDouble().coerceIn(0.0, 1.0)
        return MIN_CONFIDENCE_WEIGHT + (1.0 - MIN_CONFIDENCE_WEIGHT) * clamped
    }

    /**
     * 时间衰减权重：按半衰期指数衰减，夹在 [MIN_RECENCY_WEIGHT, 1.0]。
     *
     * 时间戳未知（<= 0）或不启用衰减时返回 1.0，不因为缺字段而惩罚事实。
     */
    fun recencyWeight(
        timestamp: Long,
        now: Long,
        halfLifeMs: Long = DEFAULT_HALF_LIFE_MS,
    ): Double {
        if (timestamp <= 0L || halfLifeMs <= 0L) return 1.0
        val age = (now - timestamp).coerceAtLeast(0L)
        if (age == 0L) return 1.0
        val decay = 0.5.pow(age.toDouble() / halfLifeMs.toDouble())
        return decay.coerceIn(MIN_RECENCY_WEIGHT, 1.0)
    }

    /**
     * 在给定事实集合上检索。
     *
     * 已过期的事实（[MemoryFactDocument.expiresAt] 非 0 且不晚于 [now]）直接排除；
     * 词法得分为 0 的事实不返回，即使它的置信度或新鲜度很高。
     */
    fun search(
        query: String,
        facts: List<MemoryFactDocument>,
        limit: Int = DEFAULT_LIMIT,
        now: Long = System.currentTimeMillis(),
        k1: Double = DEFAULT_K1,
        b: Double = DEFAULT_B,
        halfLifeMs: Long = DEFAULT_HALF_LIFE_MS,
    ): List<Bm25Hit> {
        if (limit <= 0) return emptyList()
        val queryTerms = tokenize(query).distinct()
        if (queryTerms.isEmpty()) return emptyList()
        val documents = facts.filter { it.expiresAt == 0L || it.expiresAt > now }
        if (documents.isEmpty()) return emptyList()

        val tokensPerDocument = documents.map { tokenize(it.text) }
        val lengths = tokensPerDocument.map { it.size }
        val totalLength = lengths.sum()
        if (totalLength == 0) return emptyList()
        val averageLength = totalLength.toDouble() / documents.size.toDouble()
        val frequencies = tokensPerDocument.map { tokens -> tokens.groupingBy { it }.eachCount() }
        val documentFrequency = queryTerms.associateWith { term -> frequencies.count { it.containsKey(term) } }

        val scored = ArrayList<Scored>(documents.size)
        documents.forEachIndexed { index, document ->
            val counts = frequencies[index]
            var lexical = 0.0
            for (term in queryTerms) {
                val termFrequency = counts[term] ?: continue
                lexical += termScore(
                    termFrequency = termFrequency,
                    documentLength = lengths[index],
                    averageLength = averageLength,
                    idf = idf(documents.size, documentFrequency.getValue(term)),
                    k1 = k1,
                    b = b,
                )
            }
            if (lexical <= 0.0) return@forEachIndexed
            val confidence = confidenceWeight(document.confidence)
            val recency = recencyWeight(
                timestamp = maxOf(document.updatedAt, document.lastUsedAt),
                now = now,
                halfLifeMs = halfLifeMs,
            )
            scored += Scored(
                hit = Bm25Hit(
                    id = document.id,
                    score = lexical * confidence * recency,
                    lexicalScore = lexical,
                    confidenceWeight = confidence,
                    recencyWeight = recency,
                ),
                updatedAt = document.updatedAt,
            )
        }
        return scored
            .sortedWith(
                compareByDescending<Scored> { it.hit.score }
                    .thenByDescending { it.updatedAt }
                    .thenBy { it.hit.id },
            )
            .take(limit)
            .map { it.hit }
    }

    private class Scored(val hit: Bm25Hit, val updatedAt: Long)
}
