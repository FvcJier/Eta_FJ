package io.github.mangi.eta.data.repository

import android.content.Context
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.MemoryFactEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS")
class MemoryFactRepositoryTest {
    private lateinit var context: Context
    private val now = 1_700_000_000_000L
    private val day = 24L * 60L * 60L * 1000L

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        EtaDatabase.closeForTests()
        context.deleteDatabase("eta.db")
    }

    @After
    fun tearDown() {
        EtaDatabase.closeForTests()
    }

    @Test
    fun upsertDeduplicatesByNormalizedContentAndCategory() = runBlocking {
        val first = MemoryFactRepository.upsert(
            MemoryFactDraft("我 喜欢 喝咖啡。", MemoryFactCategory.PREFERENCE, confirmed = false),
            now = now,
            context = context,
        )
        val second = MemoryFactRepository.upsert(
            MemoryFactDraft("我喜欢喝咖啡", MemoryFactCategory.PREFERENCE, confirmed = false),
            now = now + 1_000,
            context = context,
        )

        assertEquals(first.id, second.id)
        assertEquals(1, MemoryFactRepository.all(context).size)
    }

    @Test
    fun differentCategoriesWithTheSameContentAreDistinctFacts() = runBlocking {
        MemoryFactRepository.upsert(
            MemoryFactDraft("每天写日报", MemoryFactCategory.PREFERENCE),
            now = now,
            context = context,
        )
        MemoryFactRepository.upsert(
            MemoryFactDraft("每天写日报", MemoryFactCategory.INSTRUCTION),
            now = now,
            context = context,
        )

        assertEquals(2, MemoryFactRepository.all(context).size)
    }

    @Test
    fun confirmedFactsAreNotOverwrittenByAutomaticExtraction() = runBlocking {
        val confirmed = MemoryFactRepository.upsert(
            MemoryFactDraft("我喜欢喝咖啡", MemoryFactCategory.PREFERENCE, confidence = 0.9f, confirmed = true),
            now = now,
            context = context,
        )

        // 同一事实的另一种写法（空白与句末标点不同）命中归一化去重。
        val refreshed = MemoryFactRepository.upsert(
            MemoryFactDraft("我 喜欢 喝咖啡。", MemoryFactCategory.PREFERENCE, confidence = 0.6f, confirmed = false),
            now = now + day,
            context = context,
        )

        assertEquals(confirmed.id, refreshed.id)
        assertEquals("我喜欢喝咖啡", refreshed.content)
        assertTrue(refreshed.isConfirmed)
        // 置信度只升不降。
        assertEquals(0.9f, refreshed.confidence, 1e-6f)
        assertEquals(1, MemoryFactRepository.all(context).size)
    }

    @Test
    fun genuinelyDifferentContentBecomesASeparateFact() = runBlocking {
        MemoryFactRepository.upsert(
            MemoryFactDraft("我喜欢喝咖啡", MemoryFactCategory.PREFERENCE, confirmed = true),
            now = now,
            context = context,
        )
        val candidate = MemoryFactRepository.upsert(
            MemoryFactDraft("我喜欢喝茶", MemoryFactCategory.PREFERENCE, confidence = 0.7f, confirmed = false),
            now = now + day,
            context = context,
        )

        // 归一化去重只认同一事实：内容不同就是另一条候选，不会覆盖已确认的那条。
        assertEquals(2, MemoryFactRepository.all(context).size)
        assertFalse(candidate.isConfirmed)
        assertEquals(listOf(candidate.id), MemoryFactRepository.pending(context).map { it.id })
    }

    @Test
    fun pendingCandidatesAreUpdatedInPlaceAndCanBeConfirmed() = runBlocking {
        val candidate = MemoryFactRepository.upsert(
            MemoryFactDraft("我喜欢喝咖啡", MemoryFactCategory.PREFERENCE, confidence = 0.7f, confirmed = false),
            now = now,
            context = context,
        )
        assertFalse(candidate.isConfirmed)
        assertEquals(listOf(candidate.id), MemoryFactRepository.pending(context).map { it.id })

        val refreshed = MemoryFactRepository.upsert(
            MemoryFactDraft("我喜欢喝咖啡。", MemoryFactCategory.PREFERENCE, confidence = 0.8f, confirmed = false),
            now = now + 1_000,
            context = context,
        )
        assertEquals(candidate.id, refreshed.id)
        assertEquals(0.8f, refreshed.confidence, 1e-6f)
        assertFalse(refreshed.isConfirmed)

        assertTrue(MemoryFactRepository.confirm(candidate.id, now + 2_000, context))
        val confirmed = MemoryFactRepository.byId(candidate.id, context)
        assertNotNull(confirmed)
        assertTrue(confirmed!!.isConfirmed)
        assertTrue(MemoryFactRepository.pending(context).isEmpty())
        assertFalse(MemoryFactRepository.confirm("missing-id", now, context))
    }

    @Test
    fun activeExcludesExpiredFactsAndPurgeRemovesThem() = runBlocking {
        MemoryFactRepository.upsert(
            MemoryFactDraft("永久事实", MemoryFactCategory.ENTITY, confirmed = true),
            now = now,
            context = context,
        )
        MemoryFactRepository.upsert(
            MemoryFactDraft("临时事实", MemoryFactCategory.TEMPORARY, expiresAt = now + day, confirmed = true),
            now = now,
            context = context,
        )

        assertEquals(2, MemoryFactRepository.active(now, context).size)
        assertEquals(1, MemoryFactRepository.active(now + 2 * day, context).size)

        val removed = MemoryFactRepository.purge(now + 2 * day, context = context)
        assertEquals(1, removed)
        assertEquals(1, MemoryFactRepository.all(context).size)
        assertEquals("永久事实", MemoryFactRepository.all(context).single().content)
    }

    @Test
    fun purgeDropsStaleCandidatesButKeepsConfirmedFacts() = runBlocking {
        MemoryFactRepository.upsert(
            MemoryFactDraft("老候选", MemoryFactCategory.PREFERENCE, confirmed = false),
            now = now - 40 * day,
            context = context,
        )
        MemoryFactRepository.upsert(
            MemoryFactDraft("已确认事实", MemoryFactCategory.PREFERENCE, confirmed = true),
            now = now - 40 * day,
            context = context,
        )

        val removed = MemoryFactRepository.purge(now, context = context)

        assertEquals(1, removed)
        assertEquals(listOf("已确认事实"), MemoryFactRepository.all(context).map { it.content })
    }

    @Test
    fun searchRanksByRelevanceAndOptionallyMarksHitsUsed() = runBlocking {
        val relevant = MemoryFactRepository.upsert(
            MemoryFactDraft("我喜欢喝咖啡", MemoryFactCategory.PREFERENCE, confirmed = true),
            now = now,
            context = context,
        )
        val unrelated = MemoryFactRepository.upsert(
            MemoryFactDraft("我在维护一个编译器", MemoryFactCategory.PROJECT, confirmed = true),
            now = now,
            context = context,
        )

        val hits = MemoryFactRepository.search("咖啡", markUsed = true, now = now, context = context)

        assertEquals(listOf(relevant.id), hits.map { it.id })
        assertEquals(now, MemoryFactRepository.byId(relevant.id, context)!!.lastUsedAt)
        assertEquals(0L, MemoryFactRepository.byId(unrelated.id, context)!!.lastUsedAt)
    }

    @Test
    fun searchSkipsExpiredFactsAndDoesNotWriteWhenMarkUsedIsOff() = runBlocking {
        val expired = MemoryFactRepository.upsert(
            MemoryFactDraft("我喜欢喝咖啡", MemoryFactCategory.PREFERENCE, expiresAt = now - 1, confirmed = true),
            now = now - day,
            context = context,
        )

        val hits = MemoryFactRepository.search("咖啡", now = now, context = context)

        assertTrue(hits.isEmpty())
        assertEquals(0L, MemoryFactRepository.byId(expired.id, context)!!.lastUsedAt)
    }

    @Test
    fun editChangesContentCategoryConfidenceAndExpiry() = runBlocking {
        val fact = MemoryFactRepository.upsert(
            MemoryFactDraft("我喜欢喝咖啡", MemoryFactCategory.PREFERENCE, confirmed = true),
            now = now,
            context = context,
        )

        val edited = MemoryFactRepository.edit(
            id = fact.id,
            content = "  我喜欢喝  茶  ",
            category = MemoryFactCategory.INSTRUCTION,
            confidence = 1.5f,
            expiresAt = now + 30 * day,
            now = now + day,
            context = context,
        )

        assertNotNull(edited)
        assertEquals("我喜欢喝 茶", edited!!.content)
        assertEquals(MemoryFactCategory.INSTRUCTION.wireValue, edited.category)
        assertEquals(1f, edited.confidence, 1e-6f)
        assertEquals(now + 30 * day, edited.expiresAt)
        assertNull(MemoryFactRepository.edit("missing", "内容", MemoryFactCategory.ENTITY, 1f, 0L, context = context))
        assertNull(MemoryFactRepository.edit(fact.id, "   ", MemoryFactCategory.ENTITY, 1f, 0L, context = context))
    }

    @Test
    fun deleteAndDeleteAllClearTheStore() = runBlocking {
        val kept = MemoryFactRepository.upsert(
            MemoryFactDraft("保留", MemoryFactCategory.ENTITY, confirmed = true),
            now = now,
            context = context,
        )
        val dropped = MemoryFactRepository.upsert(
            MemoryFactDraft("删除", MemoryFactCategory.ENTITY, confirmed = true),
            now = now,
            context = context,
        )

        MemoryFactRepository.delete(dropped.id, context)
        assertEquals(listOf(kept.id), MemoryFactRepository.all(context).map { it.id })

        MemoryFactRepository.deleteAll(context)
        assertTrue(MemoryFactRepository.all(context).isEmpty())
    }

    @Test
    fun contentIsSanitizedAndConfidenceIsClamped() {
        assertEquals("我喜欢 咖啡", MemoryFactRepository.sanitizeContent("  我喜欢\n\t咖啡  "))
        assertEquals(
            MemoryFactRepository.MAX_CONTENT_CHARS,
            MemoryFactRepository.sanitizeContent("a".repeat(1_000)).length,
        )
        assertEquals(1f, MemoryFactRepository.clampConfidence(3f), 1e-6f)
        assertEquals(0f, MemoryFactRepository.clampConfidence(-1f), 1e-6f)
    }

    @Test
    fun blankContentIsRejected() = runBlocking {
        val failure = runCatching {
            MemoryFactRepository.upsert(MemoryFactDraft("   "), now = now, context = context)
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(MemoryFactRepository.all(context).isEmpty())
    }

    @Test
    fun normalizedIdentityIgnoresCaseWhitespaceAndTrailingPunctuation() {
        assertEquals(
            MemoryFactIdentity.key("我喜欢 喝咖啡。", MemoryFactCategory.PREFERENCE),
            MemoryFactIdentity.key("我喜欢喝咖啡", MemoryFactCategory.PREFERENCE),
        )
        assertEquals("dontpanic", MemoryFactIdentity.normalize("Don't Panic"))
        // 类别不同则是不同事实。
        assertNotEquals(
            MemoryFactIdentity.key("每天写日报", MemoryFactCategory.PREFERENCE),
            MemoryFactIdentity.key("每天写日报", MemoryFactCategory.INSTRUCTION),
        )
    }

    @Test
    fun categoryWireValuesRoundTripAndRejectUnknown() {
        MemoryFactCategory.ALL.forEach { category ->
            assertEquals(category, MemoryFactCategory.fromWireValue(category.wireValue))
        }
        assertEquals(MemoryFactCategory.PREFERENCE, MemoryFactCategory.fromWireValue(" Preference "))
        assertNull(MemoryFactCategory.fromWireValue("unknown"))
        assertNull(MemoryFactCategory.fromWireValue(null))
    }

    @Test
    fun entityMapsIntoSearchDocument() {
        val entity = MemoryFactEntity(
            id = "fact-1",
            content = "我喜欢喝咖啡",
            category = MemoryFactCategory.PREFERENCE.wireValue,
            confidence = 0.8f,
            expiresAt = now + day,
            createdAt = now,
            updatedAt = now,
            isConfirmed = true,
            lastUsedAt = now - day,
        )

        val document = with(MemoryFactRepository) { entity.toDocument() }

        assertEquals("fact-1", document.id)
        assertEquals("我喜欢喝咖啡", document.text)
        assertEquals(MemoryFactCategory.PREFERENCE.wireValue, document.category)
        assertEquals(0.8f, document.confidence, 1e-6f)
        assertEquals(now + day, document.expiresAt)
        assertTrue(document.confirmed)
    }
}
