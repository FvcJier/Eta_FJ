package io.github.mangi.eta.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

/** 会话文件夹与标签的读写。 */
@Dao
internal interface ConversationOrganizeDao {
    @Query("SELECT * FROM conversation_folders ORDER BY sort_order ASC, created_at ASC")
    suspend fun folders(): List<ConversationFolderEntity>

    @Upsert
    suspend fun upsertFolder(folder: ConversationFolderEntity)

    @Query("DELETE FROM conversation_folders WHERE id = :folderId")
    suspend fun deleteFolder(folderId: String)

    /** 删除文件夹时把会话退回未归类，避免会话随文件夹一起消失。 */
    @Query("UPDATE conversations SET folder_id = NULL WHERE folder_id = :folderId")
    suspend fun clearFolderAssignments(folderId: String)

    @Query("SELECT * FROM conversation_tags ORDER BY name ASC")
    suspend fun tags(): List<ConversationTagEntity>

    @Query("SELECT * FROM conversation_tags WHERE name = :name LIMIT 1")
    suspend fun tagByName(name: String): ConversationTagEntity?

    @Upsert
    suspend fun upsertTag(tag: ConversationTagEntity)

    @Query("DELETE FROM conversation_tags WHERE id = :tagId")
    suspend fun deleteTag(tagId: String)

    @Query("SELECT * FROM conversation_tag_links")
    suspend fun tagLinks(): List<ConversationTagLinkEntity>

    @Query("SELECT tag_id FROM conversation_tag_links WHERE conversation_id = :conversationId")
    suspend fun tagIdsFor(conversationId: String): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun linkTag(link: ConversationTagLinkEntity)

    @Query("DELETE FROM conversation_tag_links WHERE conversation_id = :conversationId AND tag_id = :tagId")
    suspend fun unlinkTag(conversationId: String, tagId: String)

    @Query("DELETE FROM conversation_tag_links WHERE conversation_id = :conversationId")
    suspend fun unlinkAllTags(conversationId: String)

    @Transaction
    suspend fun deleteFolderAndRelease(folderId: String) {
        clearFolderAssignments(folderId)
        deleteFolder(folderId)
    }

    @Transaction
    suspend fun deleteTagEverywhere(tagId: String) {
        deleteTag(tagId)
    }

    @Query("DELETE FROM conversation_folders")
    suspend fun deleteAllFolders()

    @Query("DELETE FROM conversation_tags")
    suspend fun deleteAllTags()

    @Query("DELETE FROM conversation_tag_links")
    suspend fun deleteAllTagLinks()
}

/** 长期记忆事实。 */
@Dao
internal interface MemoryFactDao {
    @Query("SELECT * FROM memory_facts ORDER BY is_confirmed DESC, updated_at DESC")
    suspend fun all(): List<MemoryFactEntity>

    @Query("SELECT * FROM memory_facts WHERE (expires_at = 0 OR expires_at > :now) ORDER BY is_confirmed DESC, updated_at DESC")
    suspend fun active(now: Long): List<MemoryFactEntity>

    @Query("SELECT * FROM memory_facts WHERE id = :id")
    suspend fun byId(id: String): MemoryFactEntity?

    @Query("SELECT * FROM memory_facts WHERE content = :content AND category = :category LIMIT 1")
    suspend fun byContent(content: String, category: String): MemoryFactEntity?

    @Query("SELECT * FROM memory_facts WHERE is_confirmed = 0 ORDER BY created_at DESC")
    suspend fun pending(): List<MemoryFactEntity>

    @Upsert
    suspend fun upsert(fact: MemoryFactEntity)

    @Query("UPDATE memory_facts SET is_confirmed = 1, updated_at = :now WHERE id = :id")
    suspend fun confirm(id: String, now: Long)

    @Query("UPDATE memory_facts SET last_used_at = :now WHERE id IN (:ids)")
    suspend fun markUsed(ids: List<String>, now: Long)

    @Query("DELETE FROM memory_facts WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM memory_facts WHERE expires_at != 0 AND expires_at <= :now")
    suspend fun purgeExpired(now: Long)

    @Query("DELETE FROM memory_facts WHERE is_confirmed = 0 AND created_at < :before")
    suspend fun purgeStaleCandidates(before: Long)

    @Query("DELETE FROM memory_facts")
    suspend fun deleteAll()
}

/** 花费台账与单价缓存。 */
@Dao
internal interface UsageLedgerDao {
    @Query("SELECT * FROM usage_ledger WHERE created_at >= :from ORDER BY created_at DESC")
    suspend fun since(from: Long): List<UsageLedgerEntity>

    @Query("SELECT * FROM usage_ledger WHERE conversation_id = :conversationId ORDER BY created_at DESC")
    suspend fun forConversation(conversationId: String): List<UsageLedgerEntity>

    @Query(
        "SELECT provider_id, model_id, " +
            "SUM(input_tokens) AS input_tokens, SUM(output_tokens) AS output_tokens, " +
            "SUM(cached_tokens) AS cached_tokens, SUM(cache_write_tokens) AS cache_write_tokens, " +
            "SUM(reasoning_tokens) AS reasoning_tokens, SUM(cost_micros) AS cost_micros, " +
            "COUNT(*) AS request_count, MAX(created_at) AS last_used_at " +
            "FROM usage_ledger WHERE created_at >= :from GROUP BY provider_id, model_id " +
            "ORDER BY cost_micros DESC"
    )
    suspend fun totalsByModel(from: Long): List<UsageTotalsRow>

    @Query("SELECT COALESCE(SUM(cost_micros), 0) FROM usage_ledger WHERE created_at >= :from")
    suspend fun totalCost(from: Long): Long

    @Query("SELECT COALESCE(SUM(input_tokens + output_tokens), 0) FROM usage_ledger WHERE created_at >= :from")
    suspend fun totalTokens(from: Long): Long

    @Query("SELECT * FROM model_prices")
    suspend fun prices(): List<ModelPriceEntity>

    @Query("SELECT * FROM model_prices WHERE provider_id = :providerId AND model_id = :modelId LIMIT 1")
    suspend fun price(providerId: String, modelId: String): ModelPriceEntity?

    @Upsert
    suspend fun upsertPrice(price: ModelPriceEntity)

    @Upsert
    suspend fun insert(entry: UsageLedgerEntity)

    @Query("DELETE FROM usage_ledger WHERE created_at < :before")
    suspend fun prune(before: Long)

    @Query("DELETE FROM usage_ledger")
    suspend fun deleteAllEntries()

    @Query("DELETE FROM model_prices")
    suspend fun deleteAllPrices()
}

/** 按服务商与模型聚合的用量行。 */
internal data class UsageTotalsRow(
    @androidx.room.ColumnInfo(name = "provider_id") val providerId: String,
    @androidx.room.ColumnInfo(name = "model_id") val modelId: String,
    @androidx.room.ColumnInfo(name = "input_tokens") val inputTokens: Long,
    @androidx.room.ColumnInfo(name = "output_tokens") val outputTokens: Long,
    @androidx.room.ColumnInfo(name = "cached_tokens") val cachedTokens: Long,
    @androidx.room.ColumnInfo(name = "cache_write_tokens") val cacheWriteTokens: Long,
    @androidx.room.ColumnInfo(name = "reasoning_tokens") val reasoningTokens: Long,
    @androidx.room.ColumnInfo(name = "cost_micros") val costMicros: Long,
    @androidx.room.ColumnInfo(name = "request_count") val requestCount: Int,
    @androidx.room.ColumnInfo(name = "last_used_at") val lastUsedAt: Long,
)
