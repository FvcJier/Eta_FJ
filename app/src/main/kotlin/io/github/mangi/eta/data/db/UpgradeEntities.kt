package io.github.mangi.eta.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * v4.1 升级新增实体。
 *
 * 全部与 [ConversationEntity] / [ProviderEntity] 解耦为独立表，迁移只做建表与加列，
 * 不重建既有表，因此 v4.0.1 的会话、消息与修订数据原样保留。
 */

/** 会话文件夹；会话与文件夹是多对一，folder 为 null 表示未归类。 */
@Serializable
@Entity(tableName = "conversation_folders")
internal data class ConversationFolderEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(name = "sort_order") val sortOrder: Int = 0,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** 标签本身；名称唯一，跨会话复用。 */
@Serializable
@Entity(tableName = "conversation_tags", indices = [Index(value = ["name"], unique = true)])
internal data class ConversationTagEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** 会话与标签的多对多关系。 */
@Serializable
@Entity(
    tableName = "conversation_tag_links",
    primaryKeys = ["conversation_id", "tag_id"],
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversation_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = ConversationTagEntity::class,
            parentColumns = ["id"],
            childColumns = ["tag_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("tag_id")],
)
internal data class ConversationTagLinkEntity(
    @ColumnInfo(name = "conversation_id") val conversationId: String,
    @ColumnInfo(name = "tag_id") val tagId: String,
)

/**
 * 长期记忆事实。
 *
 * 与 MEMORY.md 分离：MEMORY.md 仍是模型主动写入的自由文本，这里是结构化事实，
 * 带来源、置信度与过期时间，供自动提取与检索使用。
 */
@Serializable
@Entity(
    tableName = "memory_facts",
    indices = [
        Index("category"),
        Index("expires_at"),
        Index(value = ["conversation_id", "created_at"]),
    ],
)
internal data class MemoryFactEntity(
    @PrimaryKey val id: String,
    val content: String,
    /** preference / project / temporary / entity / instruction */
    val category: String,
    @ColumnInfo(name = "conversation_id") val conversationId: String? = null,
    @ColumnInfo(name = "source_message_id") val sourceMessageId: String? = null,
    @ColumnInfo(name = "confidence") val confidence: Float = 1f,
    /** 0 表示不过期。 */
    @ColumnInfo(name = "expires_at") val expiresAt: Long = 0L,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    /** 用户已确认则不再被自动提取覆盖。 */
    @ColumnInfo(name = "is_confirmed") val isConfirmed: Boolean = false,
    /** 上次被检索命中的时间，用于排序与淘汰。 */
    @ColumnInfo(name = "last_used_at") val lastUsedAt: Long = 0L,
)

/** 花费台账：一次模型请求一条，按服务商与模型聚合出日/月账单。 */
@Serializable
@Entity(
    tableName = "usage_ledger",
    indices = [
        Index(value = ["created_at"]),
        Index(value = ["conversation_id", "created_at"]),
        Index(value = ["provider_id", "model_id"]),
    ],
)
internal data class UsageLedgerEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "conversation_id") val conversationId: String? = null,
    @ColumnInfo(name = "provider_id") val providerId: String,
    @ColumnInfo(name = "model_id") val modelId: String,
    @ColumnInfo(name = "input_tokens") val inputTokens: Int,
    @ColumnInfo(name = "output_tokens") val outputTokens: Int,
    @ColumnInfo(name = "cached_tokens") val cachedTokens: Int = 0,
    @ColumnInfo(name = "cache_write_tokens") val cacheWriteTokens: Int = 0,
    @ColumnInfo(name = "reasoning_tokens") val reasoningTokens: Int = 0,
    /** 估算费用，单位为百万分之一货币单位，避免浮点累加漂移。 */
    @ColumnInfo(name = "cost_micros") val costMicros: Long = 0L,
    @ColumnInfo(name = "currency") val currency: String = "USD",
    /** 单价来源：catalog / manual / unknown。 */
    @ColumnInfo(name = "price_source") val priceSource: String = "unknown",
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** 模型单价缓存；价格可能随服务商调整变化，保留抓取时间便于复核。 */
@Serializable
@Entity(tableName = "model_prices", primaryKeys = ["provider_id", "model_id"])
internal data class ModelPriceEntity(
    @ColumnInfo(name = "provider_id") val providerId: String,
    @ColumnInfo(name = "model_id") val modelId: String,
    /** 每百万输入 token 的价格，单位同 [UsageLedgerEntity.costMicros] 的百万分之一货币单位。 */
    @ColumnInfo(name = "input_micros") val inputMicros: Long,
    @ColumnInfo(name = "output_micros") val outputMicros: Long,
    @ColumnInfo(name = "cached_input_micros") val cachedInputMicros: Long = 0L,
    @ColumnInfo(name = "cache_write_micros") val cacheWriteMicros: Long = 0L,
    @ColumnInfo(name = "currency") val currency: String = "USD",
    @ColumnInfo(name = "source") val source: String = "catalog",
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)
