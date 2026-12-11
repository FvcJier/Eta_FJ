package io.github.mangi.eta.agent.memory

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Bm25IndexTest {
    private val now = 1_700_000_000_000L
    private val day = 24L * 60L * 60L * 1000L

    private fun doc(
        id: String,
        text: String,
        confidence: Float = 1f,
        updatedAt: Long = now,
        expiresAt: Long = 0L,
        category: String = "preference",
    ) = MemoryFactDocument(
        id = id,
        text = text,
        category = category,
        confidence = confidence,
        updatedAt = updatedAt,
        expiresAt = expiresAt,
    )

    @Test
    fun tokenizerSplitsChineseIntoCharactersAndBigramsAndEnglishIntoWords() {
        // 中文按字与二元混合：每个字一个 token，相邻两字再各出一个二元。
        assertEquals(
            listOf("我", "喜", "我喜", "欢", "喜欢", "喝", "欢喝", "咖", "喝咖", "啡", "咖啡"),
            Bm25Index.tokenize("我喜欢喝咖啡"),
        )
        assertEquals(listOf("kotlin", "bm", "25", "index"), Bm25Index.tokenize("Kotlin BM25 index"))
        // 撇号直接剔除，don't 与 dont 归一到同一词项。
        assertEquals(listOf("dont", "panic"), Bm25Index.tokenize("Don't panic"))
        // 中英混排时两类切分共存：中文按字与二元，英文整词一个 token，互不吞掉对方。
        assertEquals(
            listOf("我", "在", "我在", "用", "在用", "android"),
            Bm25Index.tokenize("我在用Android"),
        )
        // 字母与数字各自成词，BM25 不与相邻字母粘连。
        assertEquals(listOf("bm", "25", "v", "2"), Bm25Index.tokenize("BM25 v2"))
        // 相邻中文的二元只在两字之间产生，不跨词；顺序是「先字后二元」。
        assertEquals(listOf("中", "文", "中文"), Bm25Index.tokenize("中文"))
        assertEquals(emptyList<String>(), Bm25Index.tokenize("   "))
        assertEquals(emptyList<String>(), Bm25Index.tokenize("，。！？"))
    }

    @Test
    fun idfRewardsRareTermsAndNeverGoesNegative() {
        val rare = Bm25Index.idf(documentCount = 10, documentFrequency = 1)
        val common = Bm25Index.idf(documentCount = 10, documentFrequency = 9)
        val everywhere = Bm25Index.idf(documentCount = 10, documentFrequency = 10)

        assertTrue(rare > common)
        assertTrue(common > 0.0)
        // 全语料都出现的词项 idf 仍为正：ln(1 + 0.5/10.5)。
        assertTrue(everywhere > 0.0)
        assertEquals(0.0, Bm25Index.idf(0, 0), 1e-9)
        // 越界的文档频率被夹到集合大小，不会产生负数或 NaN。
        assertEquals(everywhere, Bm25Index.idf(10, 99), 1e-9)
    }

    @Test
    fun lengthNormalizationPrefersTheShorterDocumentForTheSameTermFrequency() {
        val idf = Bm25Index.idf(documentCount = 3, documentFrequency = 2)
        val short = Bm25Index.termScore(termFrequency = 2, documentLength = 4, averageLength = 20.0, idf = idf)
        val long = Bm25Index.termScore(termFrequency = 2, documentLength = 60, averageLength = 20.0, idf = idf)
        assertTrue(short > long)

        // b = 0 时长度不再影响得分。
        val noNormShort = Bm25Index.termScore(2, 4, 20.0, idf, b = 0.0)
        val noNormLong = Bm25Index.termScore(2, 60, 20.0, idf, b = 0.0)
        assertEquals(noNormShort, noNormLong, 1e-9)
    }

    @Test
    fun termFrequencySaturatesWithK1() {
        val idf = Bm25Index.idf(documentCount = 2, documentFrequency = 1)
        val once = Bm25Index.termScore(1, 10, 10.0, idf)
        val twice = Bm25Index.termScore(2, 10, 10.0, idf)
        val tenTimes = Bm25Index.termScore(10, 10, 10.0, idf)

        assertTrue(twice > once)
        // 增量递减：词频翻五倍，得分不会翻五倍。
        assertTrue(tenTimes - twice < (twice - once) * 5)
        assertEquals(0.0, Bm25Index.termScore(0, 10, 10.0, idf), 1e-9)
    }

    @Test
    fun recencyDecayHalvesAtTheHalfLifeAndFloorsAtTheMinimum() {
        val halfLife = Bm25Index.DEFAULT_HALF_LIFE_MS
        assertEquals(1.0, Bm25Index.recencyWeight(now, now, halfLife), 1e-9)
        assertEquals(0.5, Bm25Index.recencyWeight(now - halfLife, now, halfLife), 1e-6)
        assertEquals(
            Bm25Index.MIN_RECENCY_WEIGHT,
            Bm25Index.recencyWeight(now - halfLife * 200, now, halfLife),
            1e-9,
        )
        // 时间戳未知时不惩罚。
        assertEquals(1.0, Bm25Index.recencyWeight(0L, now, halfLife), 1e-9)
        // 未来时间戳按"刚刚"处理，不会放大权重。
        assertEquals(1.0, Bm25Index.recencyWeight(now + day, now, halfLife), 1e-9)
    }

    @Test
    fun confidenceWeightIsBoundedAndMonotonic() {
        assertEquals(1.0, Bm25Index.confidenceWeight(1f), 1e-9)
        assertEquals(Bm25Index.MIN_CONFIDENCE_WEIGHT, Bm25Index.confidenceWeight(0f), 1e-9)
        assertTrue(Bm25Index.confidenceWeight(0.9f) > Bm25Index.confidenceWeight(0.4f))
        // 越界输入被夹紧。
        assertEquals(1.0, Bm25Index.confidenceWeight(4f), 1e-9)
        assertEquals(Bm25Index.MIN_CONFIDENCE_WEIGHT, Bm25Index.confidenceWeight(-2f), 1e-9)
    }

    @Test
    fun searchRanksTheRelevantFactFirstAndExcludesUnrelatedOnes() {
        val facts = listOf(
            doc("kotlin", "我在用 Kotlin 写 Android 应用"),
            doc("coffee", "我每天早上喝咖啡"),
            doc("kotlin2", "我正在开发一个 Kotlin 编译器插件"),
        )

        val hits = Bm25Index.search("kotlin", facts, limit = 5, now = now)

        assertEquals(2, hits.size)
        assertEquals(setOf("kotlin", "kotlin2"), hits.map { it.id }.toSet())
        assertTrue(hits.all { it.score > 0.0 })
    }

    @Test
    fun searchMultipliesLexicalScoreByConfidenceAndRecency() {
        val facts = listOf(
            doc("fresh-confident", "我喜欢喝咖啡", confidence = 1f, updatedAt = now),
            doc("stale-unsure", "我喜欢喝咖啡", confidence = 0.4f, updatedAt = now - 90 * day),
        )

        val hits = Bm25Index.search("咖啡", facts, limit = 5, now = now)

        assertEquals("fresh-confident", hits.first().id)
        val stale = hits.first { it.id == "stale-unsure" }
        val fresh = hits.first { it.id == "fresh-confident" }
        assertTrue(fresh.score > stale.score)
        assertTrue(stale.confidenceWeight < 1.0)
        assertTrue(stale.recencyWeight < 1.0)
        assertEquals(
            stale.lexicalScore * stale.confidenceWeight * stale.recencyWeight,
            stale.score,
            1e-9,
        )
    }

    @Test
    fun expiredFactsAndZeroLexicalMatchesAreNeverReturned() {
        val facts = listOf(
            doc("expired", "我喜欢喝咖啡", expiresAt = now - 1),
            doc("alive", "我喜欢喝咖啡", expiresAt = now + day),
            doc("unrelated", "我在维护一个编译器"),
        )

        val hits = Bm25Index.search("咖啡", facts, limit = 5, now = now)

        assertEquals(listOf("alive"), hits.map { it.id })
        assertEquals(emptyList<Bm25Hit>(), Bm25Index.search("量子力学", facts, limit = 5, now = now))
    }

    @Test
    fun searchIsDeterministicAndRespectsTheLimit() {
        val facts = (1..20).map { index -> doc("fact-$index", "我喜欢喝咖啡 $index") }

        val first = Bm25Index.search("咖啡", facts, limit = 3, now = now)
        val second = Bm25Index.search("咖啡", facts, limit = 3, now = now)

        assertEquals(3, first.size)
        assertEquals(first, second)
        assertEquals(emptyList<Bm25Hit>(), Bm25Index.search("咖啡", facts, limit = 0, now = now))
        assertEquals(emptyList<Bm25Hit>(), Bm25Index.search("   ", facts, limit = 5, now = now))
        assertEquals(emptyList<Bm25Hit>(), Bm25Index.search("咖啡", emptyList(), limit = 5, now = now))
    }

    @Test
    fun chineseBigramsDisambiguateSingleCharacterOverlap() {
        val facts = listOf(
            doc("coffee", "我喜欢咖啡"),
            doc("tea", "我喜欢喝茶"),
        )

        val coffeeHits = Bm25Index.search("咖啡", facts, limit = 2, now = now)
        val teaHits = Bm25Index.search("喝茶", facts, limit = 2, now = now)

        assertEquals("coffee", coffeeHits.first().id)
        assertEquals("tea", teaHits.first().id)
        // 两篇都有「喜欢」，单字命中不会让茶压过咖啡。
        assertNotEquals(coffeeHits.first().id, teaHits.first().id)
    }

    @Test
    fun emptyDocumentsDoNotBreakAverageLength() {
        val facts = listOf(doc("empty", "   "), doc("real", "我喜欢喝咖啡"))

        val hits = Bm25Index.search("咖啡", facts, limit = 5, now = now)

        assertEquals(listOf("real"), hits.map { it.id })
        assertTrue(abs(hits.single().score) > 0.0)
    }
}
