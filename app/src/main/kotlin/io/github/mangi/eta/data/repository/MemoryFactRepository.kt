package io.github.mangi.eta.data.repository

import android.content.Context
import io.github.mangi.eta.agent.memory.Bm25Hit
import io.github.mangi.eta.agent.memory.Bm25Index
import io.github.mangi.eta.agent.memory.MemoryFactDocument
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.MemoryFactDao
import io.github.mangi.eta.data.db.MemoryFactEntity
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 事实类别；取值与 [MemoryFactEntity.category] 的约定一致。 */
internal enum class MemoryFactCategory(val wireValue: String) {
    PREFERENCE("preference"),
    PROJECT("project"),
    TEMPORARY("temporary"),
    ENTITY("entity"),
    INSTRUCTION("instruction");

    companion object {
        val ALL: List<MemoryFactCategory> = entries

        fun fromWireValue(value: String?): MemoryFactCategory? =
            entries.firstOrNull { it.wireValue == value?.trim()?.lowercase() }
    }
}

/** 新增或更新一条事实的请求；[id] 为空表示新建。 */
internal data class MemoryFactDraft(
    val content: String,
    val category: MemoryFactCategory = MemoryFactCategory.PREFERENCE,
    val confidence: Float = 1f,
    val expiresAt: Long = 0L,
    val conversationId: String? = null,
    val sourceMessageId: String? = null,
    val confirmed: Boolean = true,
    val id: String? = null,
)

/** 归一化后的去重键：大小写、空白、词内撇号与常见句末标点不参与比对。 */
internal object MemoryFactIdentity {
    private val WHITESPACE = Regex("\\s+")
    private val EDGE_PUNCTUATION = charArrayOf(
        '。', '，', '、', '；', '：', '！', '？', '.', ',', ';', ':', '!', '?', '…',
    )
    /**
     * 词内撇号：英文缩写（don't / it’s）与无撇号写法是同一事实，不该被去重当成两条。
     * 与 [Bm25Index.tokenize] 的撇号处理保持一致，但这里是删除而不是替换成空格，
     * 因此不会把 "don't" 拆成两个词。
     */
    private val APOSTROPHES = charArrayOf('\'', '’', 'ʼ', '`')

    fun normalize(content: String): String =
        content.trim()
            .lowercase()
            .filterNot { it in APOSTROPHES }
            .replace(WHITESPACE, "")
            .trimEnd(*EDGE_PUNCTUATION)

    fun key(content: String, category: MemoryFactCategory): String =
        "${category.wireValue}:${normalize(content)}"
}

/**
 * 结构化长期记忆事实的读写与检索。
 *
 * 与 [AgentMemoryRepository] 的 MEMORY.md 并存且互不影响：那边是模型主动写入的自由文本，
 * 这边是带来源、置信度、类别与过期时间的结构化事实。
 */
internal object MemoryFactRepository {
    const val MAX_CONTENT_CHARS = 400
    const val MAX_CONFIDENCE = 1f
    const val MIN_CONFIDENCE = 0f
    /** 未确认候选超过这个天数仍未处理就自动清理。 */
    const val CANDIDATE_TTL_MS = 30L * 24L * 60L * 60L * 1000L

    @Volatile
    private var appContext: Context? = null

    /** 可选绑定：设置页与运行时装配时调用，避免每次都传 Context。 */
    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun dao(context: Context? = null): MemoryFactDao {
        val resolved = context?.applicationContext ?: appContext
            ?: error("MemoryFactRepository 未初始化")
        return EtaDatabase.get(resolved).memoryFactDao()
    }

    suspend fun all(context: Context? = null): List<MemoryFactEntity> = withContext(Dispatchers.IO) {
        dao(context).all()
    }

    /** 未过期的事实（已确认与候选都在内）。 */
    suspend fun active(
        now: Long = System.currentTimeMillis(),
        context: Context? = null,
    ): List<MemoryFactEntity> = withContext(Dispatchers.IO) {
        dao(context).active(now)
    }

    suspend fun byId(id: String, context: Context? = null): MemoryFactEntity? =
        withContext(Dispatchers.IO) { dao(context).byId(id) }

    suspend fun pending(context: Context? = null): List<MemoryFactEntity> =
        withContext(Dispatchers.IO) { dao(context).pending() }

    /**
     * 写入一条事实，按 content + category 归一化去重。
     *
     * 命中已有条目时：用户已确认的条目不会被自动抽取覆盖内容，只提升置信度并刷新过期时间；
     * 候选条目则直接更新内容与置信度。返回最终落库的那条。
     */
    suspend fun upsert(
        draft: MemoryFactDraft,
        now: Long = System.currentTimeMillis(),
        context: Context? = null,
    ): MemoryFactEntity = withContext(Dispatchers.IO) {
        val dao = dao(context)
        val content = sanitizeContent(draft.content)
        require(content.isNotEmpty()) { "记忆事实内容不能为空" }
        val category = draft.category
        // 先按精确内容查，再按归一化身份查：大小写、空白与句末标点的差异不算新事实。
        val identity = MemoryFactIdentity.key(content, category)
        val existing = draft.id?.let { dao.byId(it) }
            ?: dao.byContent(content, category.wireValue)
            ?: dao.all().firstOrNull { fact ->
                MemoryFactCategory.fromWireValue(fact.category)
                    ?.let { MemoryFactIdentity.key(fact.content, it) == identity } == true
            }
        val entity = if (existing == null) {
            MemoryFactEntity(
                id = draft.id ?: UUID.randomUUID().toString(),
                content = content,
                category = category.wireValue,
                conversationId = draft.conversationId,
                sourceMessageId = draft.sourceMessageId,
                confidence = clampConfidence(draft.confidence),
                expiresAt = draft.expiresAt.coerceAtLeast(0L),
                createdAt = now,
                updatedAt = now,
                isConfirmed = draft.confirmed,
                lastUsedAt = 0L,
            )
        } else {
            val locked = existing.isConfirmed
            existing.copy(
                content = if (locked) existing.content else content,
                category = category.wireValue,
                conversationId = draft.conversationId ?: existing.conversationId,
                sourceMessageId = draft.sourceMessageId ?: existing.sourceMessageId,
                confidence = if (locked) {
                    maxOf(existing.confidence, clampConfidence(draft.confidence))
                } else {
                    clampConfidence(draft.confidence)
                },
                expiresAt = draft.expiresAt.coerceAtLeast(0L),
                updatedAt = now,
                isConfirmed = existing.isConfirmed || draft.confirmed,
            )
        }
        dao.upsert(entity)
        entity
    }

    /** 把一条候选标记为用户已确认；不存在时返回 false。 */
    suspend fun confirm(
        id: String,
        now: Long = System.currentTimeMillis(),
        context: Context? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val dao = dao(context)
        val existing = dao.byId(id) ?: return@withContext false
        dao.confirm(id, now)
        true
    }

    /** 编辑已有事实的内容、类别、置信度与过期时间；不存在时返回 null。 */
    suspend fun edit(
        id: String,
        content: String,
        category: MemoryFactCategory,
        confidence: Float,
        expiresAt: Long,
        now: Long = System.currentTimeMillis(),
        context: Context? = null,
    ): MemoryFactEntity? = withContext(Dispatchers.IO) {
        val dao = dao(context)
        val existing = dao.byId(id) ?: return@withContext null
        val sanitized = sanitizeContent(content)
        if (sanitized.isEmpty()) return@withContext null
        val updated = existing.copy(
            content = sanitized,
            category = category.wireValue,
            confidence = clampConfidence(confidence),
            expiresAt = expiresAt.coerceAtLeast(0L),
            updatedAt = now,
        )
        dao.upsert(updated)
        updated
    }

    suspend fun delete(id: String, context: Context? = null) = withContext(Dispatchers.IO) {
        dao(context).delete(id)
    }

    /** 清理已过期的事实与长期未处理的候选，返回删除条数。 */
    suspend fun purge(
        now: Long = System.currentTimeMillis(),
        candidateTtlMs: Long = CANDIDATE_TTL_MS,
        context: Context? = null,
    ): Int = withContext(Dispatchers.IO) {
        val dao = dao(context)
        val before = dao.all().size
        dao.purgeExpired(now)
        dao.purgeStaleCandidates(now - candidateTtlMs.coerceAtLeast(0L))
        before - dao.all().size
    }

    suspend fun deleteAll(context: Context? = null) = withContext(Dispatchers.IO) {
        dao(context).deleteAll()
    }

    /**
     * 在未过期的事实上做 BM25 检索，并给命中条目打上 lastUsedAt。
     *
     * [markUsed] 默认为 false：注入系统提示是一次 run 内只算一次的动作，不能在每轮迭代里
     * 反复写库破坏快照稳定性；只有设置页的显式搜索才需要记录使用时间。
     */
    suspend fun search(
        query: String,
        limit: Int = Bm25Index.DEFAULT_LIMIT,
        now: Long = System.currentTimeMillis(),
        markUsed: Boolean = false,
        context: Context? = null,
    ): List<MemoryFactEntity> = withContext(Dispatchers.IO) {
        val dao = dao(context)
        val active = dao.active(now)
        val hits = Bm25Index.search(query, active.map { it.toDocument() }, limit, now)
        if (hits.isEmpty()) return@withContext emptyList()
        if (markUsed) dao.markUsed(hits.map { it.id }, now)
        val byId = active.associateBy { it.id }
        hits.mapNotNull { byId[it.id] }
    }

    /** 只算分不改库，供注入前排序使用。 */
    suspend fun rank(
        query: String,
        limit: Int = Bm25Index.DEFAULT_LIMIT,
        now: Long = System.currentTimeMillis(),
        context: Context? = null,
    ): List<Bm25Hit> = withContext(Dispatchers.IO) {
        val active = dao(context).active(now)
        Bm25Index.search(query, active.map { it.toDocument() }, limit, now)
    }

    fun MemoryFactEntity.toDocument(): MemoryFactDocument = MemoryFactDocument(
        id = id,
        text = content,
        category = category,
        confidence = confidence,
        updatedAt = updatedAt,
        lastUsedAt = lastUsedAt,
        expiresAt = expiresAt,
        confirmed = isConfirmed,
    )

    internal fun sanitizeContent(content: String): String =
        content.replace(Regex("\\s+"), " ").trim().take(MAX_CONTENT_CHARS)

    internal fun clampConfidence(confidence: Float): Float =
        confidence.coerceIn(MIN_CONFIDENCE, MAX_CONFIDENCE)
}
