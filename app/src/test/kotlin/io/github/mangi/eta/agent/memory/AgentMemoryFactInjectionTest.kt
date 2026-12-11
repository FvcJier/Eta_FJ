package io.github.mangi.eta.agent.memory

import io.github.mangi.eta.data.db.MemoryFactEntity
import io.github.mangi.eta.data.repository.AgentMemorySnapshot
import io.github.mangi.eta.data.repository.MemoryFactCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 事实注入只算一次且逐字节稳定，否则系统提示前缀变化会让全部历史失去缓存。 */
class AgentMemoryFactInjectionTest {
    private val now = 1_700_000_000_000L
    private val day = 24L * 60L * 60L * 1000L

    private fun snapshot(content: String = "# 核心记忆\n长期偏好", revision: String = "r1") =
        AgentMemorySnapshot(content = content, revision = revision, byteSize = content.length, lineCount = 2)

    private fun fact(
        id: String,
        content: String,
        category: MemoryFactCategory = MemoryFactCategory.PREFERENCE,
        confidence: Float = 1f,
        confirmed: Boolean = true,
        expiresAt: Long = 0L,
        updatedAt: Long = now,
    ) = MemoryFactEntity(
        id = id,
        content = content,
        category = category.wireValue,
        confidence = confidence,
        expiresAt = expiresAt,
        createdAt = updatedAt,
        updatedAt = updatedAt,
        isConfirmed = confirmed,
    )

    @Test
    fun noFactsKeepsTheContextByteIdenticalToTheLegacyShape() {
        val legacy = AgentMemoryContextBuilder.build(snapshot(), 128_000)
        val extended = AgentMemoryContextBuilder.build(snapshot(), 128_000, emptyList())

        assertEquals("", extended.factsBlock)
        assertTrue(extended.factIds.isEmpty())
        assertEquals(legacy.coreContent, extended.coreContent)
        assertEquals(legacy.headingIndex, extended.headingIndex)
        assertEquals(legacy.revision, extended.revision)
    }

    @Test
    fun onlyConfirmedUnexpiredHighConfidenceFactsAreInjected() {
        val selected = AgentMemoryContextBuilder.selectFacts(
            facts = listOf(
                fact("ok", "我喜欢喝咖啡"),
                fact("unconfirmed", "候选事实", confirmed = false),
                fact("expired", "过期事实", expiresAt = now - 1),
                fact("unsure", "把握不足", confidence = 0.2f),
            ),
            maxFacts = 10,
            now = now,
        )

        assertEquals(listOf("ok"), selected.map { it.id })
    }

    @Test
    fun injectionRespectsTheMaxFactBudgetAndOrdersDeterministically() {
        val facts = (1..20).map { index ->
            fact("fact-$index", "事实 $index", confidence = index / 20f)
        }

        val selected = AgentMemoryContextBuilder.selectFacts(facts, maxFacts = 3, now = now)

        assertEquals(3, selected.size)
        assertEquals(listOf("fact-20", "fact-19", "fact-18"), selected.map { it.id })
        assertEquals(selected.map { it.id }, AgentMemoryContextBuilder.selectFacts(facts, 3, now).map { it.id })
    }

    @Test
    fun factsBlockGroupsByCategoryAndStaysStable() {
        val facts = listOf(
            fact("a", "我喜欢喝咖啡", MemoryFactCategory.PREFERENCE),
            fact("b", "我在做记账应用", MemoryFactCategory.PROJECT),
        )

        val block = AgentMemoryContextBuilder.renderFacts(facts)

        assertTrue(block.contains("[preference]"))
        assertTrue(block.contains("[project]"))
        assertTrue(block.contains("- 我喜欢喝咖啡"))
        assertTrue(block.contains("- 我在做记账应用"))
        assertEquals(block, AgentMemoryContextBuilder.renderFacts(facts))
        assertEquals("", AgentMemoryContextBuilder.renderFacts(emptyList()))
    }

    @Test
    fun pinnedContextReusesTheSameInstanceWhileFactsAreUnchanged() {
        val id = "conv-facts-${System.nanoTime()}"
        val facts = listOf(fact("a", "我喜欢喝咖啡"))

        val first = ConversationMemoryPins.contextFor(id, snapshot(), 128_000, facts, 12, now)
        val second = ConversationMemoryPins.contextFor(id, snapshot(), 128_000, facts, 12, now + 5 * day)

        assertSame(first, second)
        assertEquals(listOf("a"), first.factIds)
    }

    @Test
    fun externalFactChangesReinjectsTheLatestFacts() {
        val id = "conv-facts-change-${System.nanoTime()}"
        ConversationMemoryPins.contextFor(id, snapshot(), 128_000, listOf(fact("a", "旧事实")), 12, now)

        val updated = ConversationMemoryPins.contextFor(
            id,
            snapshot(),
            128_000,
            listOf(fact("a", "新事实")),
            12,
            now,
        )

        assertTrue(updated.factsBlock.contains("新事实"))
        assertTrue(!updated.factsBlock.contains("旧事实"))
    }

    @Test
    fun maxFactChangesAndForgetsAlsoReinjects() {
        val id = "conv-facts-budget-${System.nanoTime()}"
        val facts = listOf(fact("a", "我喜欢喝咖啡"), fact("b", "我在做记账应用"))
        ConversationMemoryPins.contextFor(id, snapshot(), 128_000, facts, 12, now)

        val narrower = ConversationMemoryPins.contextFor(id, snapshot(), 128_000, facts, 1, now)
        assertEquals(1, narrower.factIds.size)

        ConversationMemoryPins.forgetFacts(id)
        val afterForget = ConversationMemoryPins.contextFor(id, snapshot(), 128_000, facts, 1, now)
        assertEquals(1, afterForget.factIds.size)
        assertEquals(narrower.factsBlock, afterForget.factsBlock)
    }

    @Test
    fun markUsedTimestampsDoNotInvalidateThePinnedBlock() {
        val id = "conv-facts-used-${System.nanoTime()}"
        val facts = listOf(fact("a", "我喜欢喝咖啡"))
        val first = ConversationMemoryPins.contextFor(id, snapshot(), 128_000, facts, 12, now)

        val used = facts.map { it.copy(lastUsedAt = now + day) }
        val second = ConversationMemoryPins.contextFor(id, snapshot(), 128_000, used, 12, now)

        assertSame(first, second)
    }

    @Test
    fun zeroBudgetDisablesFactInjection() {
        val id = "conv-facts-zero-${System.nanoTime()}"
        val context = ConversationMemoryPins.contextFor(
            id,
            snapshot(),
            128_000,
            listOf(fact("a", "我喜欢喝咖啡")),
            0,
            now,
        )

        assertEquals("", context.factsBlock)
        assertTrue(context.factIds.isEmpty())
    }
}
