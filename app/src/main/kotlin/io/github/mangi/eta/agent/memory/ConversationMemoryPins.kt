package io.github.mangi.eta.agent.memory

import io.github.mangi.eta.data.db.MemoryFactEntity
import io.github.mangi.eta.data.repository.AgentMemorySnapshot

/**
 * 记忆上下文按会话固定，保证系统提示在多轮对话间逐字节不变。
 *
 * 记忆位于系统提示中，而系统提示是请求前缀的开头：每次写入都重建它，会让该会话此前的
 * 全部历史失去缓存。本会话自己写入的内容已经以工具调用的形式留在历史里，模型无需从系统
 * 提示再看一遍，因此只要记忆没有被其他来源（别的会话、用户在设置页编辑）改动，就继续沿用
 * 首次注入的快照；被外部改动或上下文被压缩（历史里的写入可能已被摘要掉）时才重新注入。
 *
 * 只在进程内保存：进程重启后首轮重新注入一次，代价是一次缓存未命中，不影响正确性；
 * 写入仍以 revision 做乐观并发校验，沿用旧快照不会覆盖他处的修改。
 */
internal object ConversationMemoryPins {
    private class Pin(
        val context: AgentMemoryContext,
        val contextWindow: Int?,
        var knownRevision: String,
        /** 固定事实注入时的事实版本指纹；指纹不变就沿用旧块，不重新排序与渲染。 */
        val factsFingerprint: String,
    )

    private const val MAX_PINS = 32

    private val pins = object : LinkedHashMap<String, Pin>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pin>?): Boolean = size > MAX_PINS
    }

    @Synchronized
    fun contextFor(conversationId: String?, snapshot: AgentMemorySnapshot, contextWindow: Int?): AgentMemoryContext =
        contextFor(conversationId, snapshot, contextWindow, emptyList())

    /**
     * 取会话固定的记忆上下文。
     *
     * 结构化事实与 MEMORY.md 一样参与「会话内逐字节不变」的约束：命中已有 pin 且
     * MEMORY.md revision、上下文窗口、事实指纹都没变时直接复用旧上下文，
     * 因此事实注入在一次 run 内只算一次，不在每轮 AgentLoop 迭代里重算。
     */
    @Synchronized
    fun contextFor(
        conversationId: String?,
        snapshot: AgentMemorySnapshot,
        contextWindow: Int?,
        facts: List<MemoryFactEntity>,
        maxFacts: Int = AgentMemoryContextBuilder.DEFAULT_MAX_FACTS,
        now: Long = System.currentTimeMillis(),
    ): AgentMemoryContext {
        val fingerprint = factsFingerprint(facts, maxFacts)
        if (conversationId != null) {
            val pin = pins[conversationId]
            if (pin != null &&
                pin.knownRevision == snapshot.revision &&
                pin.contextWindow == contextWindow &&
                pin.factsFingerprint == fingerprint
            ) {
                return pin.context
            }
        }
        val context = AgentMemoryContextBuilder.build(snapshot, contextWindow, facts, maxFacts, now)
        if (conversationId != null) {
            pins[conversationId] = Pin(context, contextWindow, snapshot.revision, fingerprint)
        }
        return context
    }

    /**
     * 事实集合的版本指纹。
     *
     * 只包含会改变注入块的字段：id、类别、置信度、是否确认、过期时间与内容本身。
     * lastUsedAt 与 updatedAt 不参与——检索命中会改 lastUsedAt，但它不该让系统提示抖动。
     */
    private fun factsFingerprint(facts: List<MemoryFactEntity>, maxFacts: Int): String {
        if (facts.isEmpty() || maxFacts <= 0) return ""
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        facts.forEach { fact ->
            digest.update(fact.id.toByteArray(Charsets.UTF_8))
            digest.update(fact.category.toByteArray(Charsets.UTF_8))
            digest.update(fact.content.toByteArray(Charsets.UTF_8))
            digest.update(fact.confidence.toString().toByteArray(Charsets.UTF_8))
            digest.update(if (fact.isConfirmed) "1".toByteArray() else "0".toByteArray())
            digest.update(fact.expiresAt.toString().toByteArray(Charsets.UTF_8))
        }
        digest.update(maxFacts.toString().toByteArray(Charsets.UTF_8))
        return digest.digest().joinToString("") { byte -> (byte.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    /** 结构化事实被外部改动（设置页编辑、确认、删除）后调用：下一轮必须重新注入。 */
    @Synchronized
    fun forgetFacts(conversationId: String? = null) {
        if (conversationId == null) {
            pins.clear()
        } else {
            pins.remove(conversationId)
        }
    }

    /** 本会话的 memory_write 成功后调用：这次变化已在历史中，不算外部改动。 */
    @Synchronized
    fun recordOwnWrite(conversationId: String?, revision: String) {
        if (conversationId == null || revision.isBlank()) return
        pins[conversationId]?.knownRevision = revision
    }

    @Synchronized
    fun forget(conversationId: String?) {
        if (conversationId != null) pins.remove(conversationId)
    }
}
