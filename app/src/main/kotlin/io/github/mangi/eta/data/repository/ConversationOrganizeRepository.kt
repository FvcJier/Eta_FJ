package io.github.mangi.eta.data.repository

import android.content.Context
import androidx.room.withTransaction
import io.github.mangi.eta.data.db.ConversationFolderEntity
import io.github.mangi.eta.data.db.ConversationTagEntity
import io.github.mangi.eta.data.db.ConversationTagLinkEntity
import io.github.mangi.eta.data.db.EtaDatabase
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext

/**
 * v4.1 会话组织：文件夹、标签、归档与批量操作的唯一写入口。
 *
 * 归属与归档只写库，不改 UI 内存态：[io.github.mangi.eta.ui.state.AgentConversationStore]
 * 整表重写会话时沿用库中现值，因此组织页写入不会被后续保存覆盖。
 * 会话删除是例外：库删掉后内存里仍留着会话会被下一次保存重新写回，
 * 所以删除通过 [ConversationOrganizeBus] 广播，由 AgentAppState 同步摘除内存条目。
 */
internal data class ConversationOrganization(
    val folders: List<ConversationFolderEntity>,
    val tags: List<ConversationTagEntity>,
    val tagIdsByConversation: Map<String, Set<String>>,
    val folderIdByConversation: Map<String, String?>,
    val archivedConversationIds: Set<String>,
) {
    fun folderIdOf(conversationId: String): String? = folderIdByConversation[conversationId]

    fun isArchived(conversationId: String): Boolean = conversationId in archivedConversationIds

    fun tagIdsOf(conversationId: String): Set<String> = tagIdsByConversation[conversationId].orEmpty()

    fun tagNamesOf(conversationId: String): List<String> {
        val ids = tagIdsOf(conversationId)
        if (ids.isEmpty()) return emptyList()
        return tags.asSequence().filter { it.id in ids }.map { it.name }.toList()
    }

    companion object {
        val EMPTY = ConversationOrganization(
            folders = emptyList(),
            tags = emptyList(),
            tagIdsByConversation = emptyMap(),
            folderIdByConversation = emptyMap(),
            archivedConversationIds = emptySet(),
        )
    }
}

/** 组织层广播：会话删除必须让内存态同步摘除，否则下一次保存会把会话写回库。 */
internal sealed interface ConversationOrganizeEvent {
    data class ConversationsDeleted(val conversationIds: List<String>) : ConversationOrganizeEvent
    data object OrganizationChanged : ConversationOrganizeEvent
}

internal object ConversationOrganizeBus {
    private val _events = MutableSharedFlow<ConversationOrganizeEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<ConversationOrganizeEvent> = _events.asSharedFlow()

    fun publish(event: ConversationOrganizeEvent) {
        _events.tryEmit(event)
    }
}

/** 纯函数策略：批量分片、标签归一化与补全、引用摘录截断、文件夹排序。 */
internal object ConversationOrganizePolicy {
    /** SQLite 绑定变量上限是 999，批量语句按此分片，避免 IN 子句越界。 */
    const val MAX_BATCH_IDS = 400
    const val QUOTE_EXCERPT_CHARS = 160
    const val TAG_SUGGESTION_LIMIT = 8

    fun <T> chunk(items: List<T>): List<List<T>> =
        if (items.isEmpty()) emptyList() else items.chunked(MAX_BATCH_IDS)

    fun normalizeTagName(raw: String): String =
        raw.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim().replace(Regex(" +"), " ")

    /**
     * 标签自动补全：前缀命中优先，其次按包含关系补充。
     *
     * 候选集必须是「全部非空标签」而不是「前缀命中子集」，否则 contains 回退分支永远拿不到
     * 不以查询词开头的标签（例如查 "work" 时 "my-work" 会被前缀过滤提前丢掉）。
     */
    fun suggestTags(prefix: String, tags: List<String>, limit: Int = TAG_SUGGESTION_LIMIT): List<String> {
        if (limit <= 0) return emptyList()
        val normalized = normalizeTagName(prefix)
        val candidates = tags.asSequence()
            .map(::normalizeTagName)
            .filter { it.isNotEmpty() }
            .distinct()
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it })
            .toList()
        if (normalized.isEmpty()) return candidates.take(limit)
        // 精确前缀命中优先，其次按包含关系补充，避免长标签名把短前缀候选挤掉。
        val startsWith = candidates.filter { it.startsWith(normalized, ignoreCase = true) }
        val contains = candidates.filterNot { it in startsWith }
            .filter { it.contains(normalized, ignoreCase = true) }
        return (startsWith + contains).take(limit)
    }

    /** 引用摘录：换行压成空格并截断到 [limit] 个字符（含省略号）。 */
    fun quoteExcerpt(text: String, limit: Int = QUOTE_EXCERPT_CHARS): String {
        if (limit <= 0) return ""
        val flattened = text.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim()
        if (flattened.length <= limit) return flattened
        if (limit == 1) return "…"
        return flattened.take(limit - 1).trimEnd() + "…"
    }

    fun nextFolderSortOrder(sortOrders: List<Int>): Int = (sortOrders.maxOrNull() ?: -1) + 1

    /** 把 [fromIndex] 处的文件夹移动 [delta] 位；越界时原样返回。 */
    fun moveFolderIndex(count: Int, fromIndex: Int, delta: Int): Int =
        if (fromIndex !in 0 until count) fromIndex else (fromIndex + delta).coerceIn(0, count - 1)
}

internal object ConversationOrganizeRepository {
    suspend fun organization(context: Context): ConversationOrganization = withContext(Dispatchers.IO) {
        val database: EtaDatabase = EtaDatabase.get(context.applicationContext)
        database.withTransaction {
            val organizeDao = database.conversationOrganizeDao()
            val folders: List<ConversationFolderEntity> = organizeDao.folders()
            val tags: List<ConversationTagEntity> = organizeDao.tags()
            val links: List<ConversationTagLinkEntity> = organizeDao.tagLinks()
            val identities = database.conversationDao().conversationIdentities()
            val tagIdsByConversation: Map<String, Set<String>> = links
                .groupBy(
                    keySelector = { link: ConversationTagLinkEntity -> link.conversationId },
                    valueTransform = { link: ConversationTagLinkEntity -> link.tagId },
                )
                .mapValues { entry: Map.Entry<String, List<String>> -> entry.value.toSet() }
            val folderIdByConversation: Map<String, String?> = identities
                .associate { identity -> identity.id to identity.folderId }
            val archivedIds: Set<String> = identities
                .filter { identity -> identity.isArchived }
                .mapTo(mutableSetOf()) { identity -> identity.id }
            ConversationOrganization(
                folders = folders,
                tags = tags,
                tagIdsByConversation = tagIdsByConversation,
                folderIdByConversation = folderIdByConversation,
                archivedConversationIds = archivedIds,
            )
        }
    }

    // ── 文件夹 ─────────────────────────────────────────────────────────

    suspend fun folders(context: Context): List<ConversationFolderEntity> = withContext(Dispatchers.IO) {
        EtaDatabase.get(context.applicationContext).conversationOrganizeDao().folders()
    }

    suspend fun createFolder(context: Context, name: String, now: Long = System.currentTimeMillis()): ConversationFolderEntity? =
        withContext(Dispatchers.IO) {
            val trimmed = name.trim()
            if (trimmed.isEmpty()) return@withContext null
            val database: EtaDatabase = EtaDatabase.get(context.applicationContext)
            val dao = database.conversationOrganizeDao()
            database.withTransaction {
                val existing: List<ConversationFolderEntity> = dao.folders()
                val sortOrders: List<Int> = existing.map { folder: ConversationFolderEntity -> folder.sortOrder }
                val folder = ConversationFolderEntity(
                    id = "folder-${UUID.randomUUID()}",
                    name = trimmed,
                    sortOrder = ConversationOrganizePolicy.nextFolderSortOrder(sortOrders),
                    createdAt = now,
                )
                dao.upsertFolder(folder)
                folder
            }
        }.also { created ->
            if (created != null) ConversationOrganizeBus.publish(ConversationOrganizeEvent.OrganizationChanged)
        }

    suspend fun renameFolder(context: Context, folderId: String, name: String): Boolean = withContext(Dispatchers.IO) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return@withContext false
        val database: EtaDatabase = EtaDatabase.get(context.applicationContext)
        val dao = database.conversationOrganizeDao()
        database.withTransaction {
            val existing: ConversationFolderEntity = dao.folders()
                .firstOrNull { folder: ConversationFolderEntity -> folder.id == folderId }
                ?: return@withTransaction false
            if (existing.name == trimmed) return@withTransaction true
            dao.upsertFolder(existing.copy(name = trimmed))
            true
        }
    }.also { changed ->
        if (changed) ConversationOrganizeBus.publish(ConversationOrganizeEvent.OrganizationChanged)
    }

    /** 上移或下移一个文件夹；返回新的顺序是否发生变化。 */
    suspend fun moveFolder(context: Context, folderId: String, delta: Int): Boolean = withContext(Dispatchers.IO) {
        val database: EtaDatabase = EtaDatabase.get(context.applicationContext)
        val dao = database.conversationOrganizeDao()
        database.withTransaction {
            val existing: List<ConversationFolderEntity> = dao.folders()
            val fromIndex = existing.indexOfFirst { folder: ConversationFolderEntity -> folder.id == folderId }
            if (fromIndex < 0) return@withTransaction false
            val toIndex = ConversationOrganizePolicy.moveFolderIndex(existing.size, fromIndex, delta)
            if (toIndex == fromIndex) return@withTransaction false
            val reordered: MutableList<ConversationFolderEntity> = existing.toMutableList().apply {
                add(toIndex, removeAt(fromIndex))
            }
            reordered.forEachIndexed { index: Int, folder: ConversationFolderEntity ->
                if (folder.sortOrder != index) dao.upsertFolder(folder.copy(sortOrder = index))
            }
            true
        }
    }.also { changed ->
        if (changed) ConversationOrganizeBus.publish(ConversationOrganizeEvent.OrganizationChanged)
    }

    /** 删除文件夹并把会话退回未归类，会话本身不消失。 */
    suspend fun deleteFolder(context: Context, folderId: String) {
        withContext(Dispatchers.IO) {
            val database: EtaDatabase = EtaDatabase.get(context.applicationContext)
            database.withTransaction {
                database.conversationOrganizeDao().deleteFolderAndRelease(folderId)
            }
        }
        ConversationOrganizeBus.publish(ConversationOrganizeEvent.OrganizationChanged)
    }

    // ── 标签 ───────────────────────────────────────────────────────────

    suspend fun tags(context: Context): List<ConversationTagEntity> = withContext(Dispatchers.IO) {
        EtaDatabase.get(context.applicationContext).conversationOrganizeDao().tags()
    }

    /** 名称唯一：同名标签直接复用，避免唯一索引冲突。 */
    suspend fun ensureTag(context: Context, name: String, now: Long = System.currentTimeMillis()): ConversationTagEntity? =
        withContext(Dispatchers.IO) {
            val normalized = ConversationOrganizePolicy.normalizeTagName(name)
            if (normalized.isEmpty()) return@withContext null
            val database: EtaDatabase = EtaDatabase.get(context.applicationContext)
            val dao = database.conversationOrganizeDao()
            database.withTransaction {
                val stored: ConversationTagEntity? = dao.tagByName(normalized)
                if (stored != null) {
                    stored
                } else {
                    val created = ConversationTagEntity(
                        id = "tag-${UUID.randomUUID()}",
                        name = normalized,
                        createdAt = now,
                    )
                    dao.upsertTag(created)
                    created
                }
            }
        }.also { tag ->
            if (tag != null) ConversationOrganizeBus.publish(ConversationOrganizeEvent.OrganizationChanged)
        }

    suspend fun renameTag(context: Context, tagId: String, name: String): Boolean = withContext(Dispatchers.IO) {
        val normalized = ConversationOrganizePolicy.normalizeTagName(name)
        if (normalized.isEmpty()) return@withContext false
        val database: EtaDatabase = EtaDatabase.get(context.applicationContext)
        val dao = database.conversationOrganizeDao()
        database.withTransaction {
            val existing: ConversationTagEntity = dao.tags()
                .firstOrNull { tag: ConversationTagEntity -> tag.id == tagId }
                ?: return@withTransaction false
            if (existing.name == normalized) return@withTransaction true
            if (dao.tagByName(normalized) != null) return@withTransaction false
            dao.upsertTag(existing.copy(name = normalized))
            true
        }
    }.also { changed ->
        if (changed) ConversationOrganizeBus.publish(ConversationOrganizeEvent.OrganizationChanged)
    }

    /** 删除标签并连带清掉所有会话上的该标签链接（外键 CASCADE）。 */
    suspend fun deleteTag(context: Context, tagId: String) {
        withContext(Dispatchers.IO) {
            val database: EtaDatabase = EtaDatabase.get(context.applicationContext)
            database.withTransaction {
                database.conversationOrganizeDao().deleteTagEverywhere(tagId)
            }
        }
        ConversationOrganizeBus.publish(ConversationOrganizeEvent.OrganizationChanged)
    }

    suspend fun tagIdsFor(context: Context, conversationId: String): List<String> = withContext(Dispatchers.IO) {
        EtaDatabase.get(context.applicationContext).conversationOrganizeDao().tagIdsFor(conversationId)
    }

    suspend fun addTagToConversations(context: Context, conversationIds: List<String>, name: String): Boolean =
        withContext(Dispatchers.IO) {
            val ids: List<String> = conversationIds.distinct().filter { it.isNotBlank() }
            val normalized = ConversationOrganizePolicy.normalizeTagName(name)
            if (ids.isEmpty() || normalized.isEmpty()) return@withContext false
            val database: EtaDatabase = EtaDatabase.get(context.applicationContext)
            val dao = database.conversationOrganizeDao()
            database.withTransaction {
                val stored: ConversationTagEntity? = dao.tagByName(normalized)
                val tag: ConversationTagEntity = stored ?: ConversationTagEntity(
                    id = "tag-${UUID.randomUUID()}",
                    name = normalized,
                    createdAt = System.currentTimeMillis(),
                ).also { created: ConversationTagEntity -> dao.upsertTag(created) }
                ids.forEach { conversationId: String ->
                    dao.linkTag(ConversationTagLinkEntity(conversationId = conversationId, tagId = tag.id))
                }
                true
            }
        }.also { changed ->
            if (changed) ConversationOrganizeBus.publish(ConversationOrganizeEvent.OrganizationChanged)
        }

    suspend fun removeTagFromConversations(context: Context, conversationIds: List<String>, tagId: String) {
        withContext(Dispatchers.IO) {
            val ids: List<String> = conversationIds.distinct().filter { it.isNotBlank() }
            if (ids.isEmpty()) return@withContext
            val database: EtaDatabase = EtaDatabase.get(context.applicationContext)
            val dao = database.conversationOrganizeDao()
            database.withTransaction {
                ids.forEach { conversationId: String -> dao.unlinkTag(conversationId, tagId) }
            }
        }
        ConversationOrganizeBus.publish(ConversationOrganizeEvent.OrganizationChanged)
    }

    // ── 批量会话操作 ───────────────────────────────────────────────────

    suspend fun moveConversationsToFolder(context: Context, conversationIds: List<String>, folderId: String?) {
        withContext(Dispatchers.IO) {
            val ids: List<String> = conversationIds.distinct().filter { it.isNotBlank() }
            if (ids.isEmpty()) return@withContext
            val database: EtaDatabase = EtaDatabase.get(context.applicationContext)
            val dao = database.conversationDao()
            database.withTransaction {
                ConversationOrganizePolicy.chunk<String>(ids).forEach { chunk: List<String> ->
                    dao.updateFolderBatch(chunk, folderId)
                }
            }
        }
        ConversationOrganizeBus.publish(ConversationOrganizeEvent.OrganizationChanged)
    }

    suspend fun setArchived(context: Context, conversationIds: List<String>, archived: Boolean) {
        withContext(Dispatchers.IO) {
            val ids: List<String> = conversationIds.distinct().filter { it.isNotBlank() }
            if (ids.isEmpty()) return@withContext
            val database: EtaDatabase = EtaDatabase.get(context.applicationContext)
            val dao = database.conversationDao()
            database.withTransaction {
                ConversationOrganizePolicy.chunk<String>(ids).forEach { chunk: List<String> ->
                    dao.updateArchivedBatch(chunk, archived)
                }
            }
        }
        ConversationOrganizeBus.publish(ConversationOrganizeEvent.OrganizationChanged)
    }

    /**
     * 批量删除会话：消息、上下文检查点、标签链接与分块文本随外键与触发器一并清理。
     * 广播 [ConversationOrganizeEvent.ConversationsDeleted] 让 UI 内存态同步摘除。
     */
    suspend fun deleteConversations(context: Context, conversationIds: List<String>): Int {
        val ids: List<String> = conversationIds.distinct().filter { it.isNotBlank() }
        if (ids.isEmpty()) return 0
        withContext(Dispatchers.IO) {
            val database: EtaDatabase = EtaDatabase.get(context.applicationContext)
            val dao = database.conversationDao()
            database.withTransaction {
                ConversationOrganizePolicy.chunk<String>(ids).forEach { chunk: List<String> ->
                    dao.deleteConversationsBatch(chunk)
                }
            }
        }
        ConversationOrganizeBus.publish(ConversationOrganizeEvent.ConversationsDeleted(ids))
        return ids.size
    }
}
