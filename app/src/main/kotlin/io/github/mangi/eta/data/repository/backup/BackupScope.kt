package io.github.mangi.eta.data.repository.backup

import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.db.McpServerEntity
import io.github.mangi.eta.data.db.ScheduledTaskEntity
import io.github.mangi.eta.data.db.ScheduledTaskRunEntity
import io.github.mangi.eta.data.db.SkillRegistryEntity
import kotlinx.serialization.Serializable

/**
 * 选择性导出的域。
 *
 * 导入只替换备份里真正带了的域；没带的域在设备上原样保留。这样「只导出会话」再导入
 * 不会把服务商、技能、定时任务一起清空。
 */
internal enum class BackupScope(val wireValue: String) {
    /** 会话、消息、上下文检查点、当前会话状态，以及文件夹与标签。 */
    Conversations("conversations"),

    /** 服务商、模型、目录版本与当前选中项。 */
    Providers("providers"),

    /** 角色卡、用户人设、头像与角色记忆。 */
    Characters("characters"),

    /** 技能注册表。 */
    Skills("skills"),

    /** MCP 服务器。 */
    Mcp("mcp"),

    /** 定时任务与其运行记录。 */
    Scheduled("scheduled"),

    /** MEMORY.md 与结构化记忆事实。 */
    Memory("memory"),

    /** 花费台账与模型单价。 */
    Usage("usage");

    companion object {
        val ALL: Set<BackupScope> = entries.toSet()

        /** v4.0.1 及更早的备份只有这四个域，导入时按这四个域替换。 */
        val LEGACY: Set<BackupScope> = setOf(Conversations, Providers, Characters, Memory)
    }
}

/** 备份里记录域集合的线上格式；`all` 表示全量。 */
internal object BackupScopeCodec {
    const val ALL = "all"

    fun encode(scopes: Set<BackupScope>): List<String> =
        if (scopes.size == BackupScope.ALL.size) listOf(ALL) else scopes.map { it.wireValue }.sorted()

    /** `null` 表示旧备份没带域信息，调用方按 [BackupScope.LEGACY] 处理。 */
    fun decode(values: Collection<String>?): Set<BackupScope>? {
        if (values == null) return null
        val scopes = linkedSetOf<BackupScope>()
        values.forEach { raw ->
            if (raw == ALL) {
                scopes += BackupScope.ALL
            } else {
                val scope = BackupScope.entries.firstOrNull { it.wireValue == raw }
                    ?: throw EtaBackupException(
                        AppStrings.get(
                            R.string.backup_err_unknown_scope,
                            "备份包含未知的导出范围：%1\$s",
                            raw.take(64),
                        ),
                    )
                scopes += scope
            }
        }
        return scopes
    }
}

/** 备份内的记录数组字段名。 */
internal object BackupRecordFields {
    const val SKILL_REGISTRY = "skillRegistry"
    const val MCP_SERVERS = "mcpServers"
    const val SCHEDULED_TASKS = "scheduledTasks"
    const val SCHEDULED_TASK_RUNS = "scheduledTaskRuns"
    const val MEMORY_FACTS = "memoryFacts"
    const val USAGE_LEDGER = "usageLedger"
    const val MODEL_PRICES = "modelPrices"
    const val CONVERSATION_FOLDERS = "conversationFolders"
    const val CONVERSATION_TAGS = "conversationTags"
    const val CONVERSATION_TAG_LINKS = "conversationTagLinks"
}

// 下面四个实体在只读的 *Entities.kt 里没有 @Serializable，备份层自带镜像，不去改那些文件。

@Serializable
internal data class SkillRegistryBackupRecord(
    val skillId: String,
    val enabled: Boolean,
    val source: String,
    val installState: String,
) {
    fun toEntity(): SkillRegistryEntity = SkillRegistryEntity(
        skillId = skillId,
        enabled = enabled,
        source = source,
        installState = installState,
    )

    companion object {
        fun of(entity: SkillRegistryEntity): SkillRegistryBackupRecord = SkillRegistryBackupRecord(
            skillId = entity.skillId,
            enabled = entity.enabled,
            source = entity.source,
            installState = entity.installState,
        )
    }
}

@Serializable
internal data class McpServerBackupRecord(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean,
    val protocolMode: String,
    val authorizationType: String,
    val toolsJson: String,
    val enabledToolNamesJson: String,
    val createdAt: Long,
    val sortOrder: Int,
    val lastRefreshedAt: Long? = null,
    val lastProtocolVersion: String? = null,
    val toolsExpireAt: Long? = null,
    val toolsTruncationReason: String? = null,
) {
    fun toEntity(): McpServerEntity = McpServerEntity(
        id = id,
        name = name,
        url = url,
        enabled = enabled,
        protocolMode = protocolMode,
        authorizationType = authorizationType,
        toolsJson = toolsJson,
        enabledToolNamesJson = enabledToolNamesJson,
        createdAt = createdAt,
        sortOrder = sortOrder,
        lastRefreshedAt = lastRefreshedAt,
        lastProtocolVersion = lastProtocolVersion,
        toolsExpireAt = toolsExpireAt,
        toolsTruncationReason = toolsTruncationReason,
    )

    companion object {
        fun of(entity: McpServerEntity): McpServerBackupRecord = McpServerBackupRecord(
            id = entity.id,
            name = entity.name,
            url = entity.url,
            enabled = entity.enabled,
            protocolMode = entity.protocolMode,
            authorizationType = entity.authorizationType,
            toolsJson = entity.toolsJson,
            enabledToolNamesJson = entity.enabledToolNamesJson,
            createdAt = entity.createdAt,
            sortOrder = entity.sortOrder,
            lastRefreshedAt = entity.lastRefreshedAt,
            lastProtocolVersion = entity.lastProtocolVersion,
            toolsExpireAt = entity.toolsExpireAt,
            toolsTruncationReason = entity.toolsTruncationReason,
        )
    }
}

@Serializable
internal data class ScheduledTaskBackupRecord(
    val id: String,
    val name: String,
    val prompt: String,
    val enabled: Boolean,
    val triggerKind: String,
    val scheduleJson: String,
    val misfirePolicy: String,
    val misfireWindowMinutes: Int,
    val quietHoursJson: String,
    val deliveryMode: String,
    val showRunningNotification: Boolean = false,
    val sessionMode: String,
    val dedicatedConversationKey: String? = null,
    val modelId: String? = null,
    val reasoningEffort: String? = null,
    val capabilitiesJson: String,
    val timeoutSeconds: Int,
    val memo: String,
    val memoUpdatedAt: Long,
    val nextRunAt: Long? = null,
    val lastRunAt: Long? = null,
    val lastStatus: String? = null,
    val lastSummary: String,
    val consecutiveFailures: Int,
    val autoDisabledReason: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
) {
    fun toEntity(): ScheduledTaskEntity = ScheduledTaskEntity(
        id = id,
        name = name,
        prompt = prompt,
        enabled = enabled,
        triggerKind = triggerKind,
        scheduleJson = scheduleJson,
        misfirePolicy = misfirePolicy,
        misfireWindowMinutes = misfireWindowMinutes,
        quietHoursJson = quietHoursJson,
        deliveryMode = deliveryMode,
        showRunningNotification = showRunningNotification,
        sessionMode = sessionMode,
        dedicatedConversationKey = dedicatedConversationKey,
        modelId = modelId,
        reasoningEffort = reasoningEffort,
        capabilitiesJson = capabilitiesJson,
        timeoutSeconds = timeoutSeconds,
        memo = memo,
        memoUpdatedAt = memoUpdatedAt,
        nextRunAt = nextRunAt,
        lastRunAt = lastRunAt,
        lastStatus = lastStatus,
        lastSummary = lastSummary,
        consecutiveFailures = consecutiveFailures,
        autoDisabledReason = autoDisabledReason,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    companion object {
        fun of(entity: ScheduledTaskEntity): ScheduledTaskBackupRecord = ScheduledTaskBackupRecord(
            id = entity.id,
            name = entity.name,
            prompt = entity.prompt,
            enabled = entity.enabled,
            triggerKind = entity.triggerKind,
            scheduleJson = entity.scheduleJson,
            misfirePolicy = entity.misfirePolicy,
            misfireWindowMinutes = entity.misfireWindowMinutes,
            quietHoursJson = entity.quietHoursJson,
            deliveryMode = entity.deliveryMode,
            showRunningNotification = entity.showRunningNotification,
            sessionMode = entity.sessionMode,
            dedicatedConversationKey = entity.dedicatedConversationKey,
            modelId = entity.modelId,
            reasoningEffort = entity.reasoningEffort,
            capabilitiesJson = entity.capabilitiesJson,
            timeoutSeconds = entity.timeoutSeconds,
            memo = entity.memo,
            memoUpdatedAt = entity.memoUpdatedAt,
            nextRunAt = entity.nextRunAt,
            lastRunAt = entity.lastRunAt,
            lastStatus = entity.lastStatus,
            lastSummary = entity.lastSummary,
            consecutiveFailures = entity.consecutiveFailures,
            autoDisabledReason = entity.autoDisabledReason,
            createdAt = entity.createdAt,
            updatedAt = entity.updatedAt,
        )
    }
}

@Serializable
internal data class ScheduledTaskRunBackupRecord(
    val id: String,
    val taskId: String,
    val triggerSource: String,
    val scheduledForAt: Long? = null,
    val startedAt: Long,
    val finishedAt: Long? = null,
    val status: String,
    val summary: String,
    val notified: Boolean,
    val archiveConversationKey: String? = null,
    val modelLabel: String,
) {
    fun toEntity(): ScheduledTaskRunEntity = ScheduledTaskRunEntity(
        id = id,
        taskId = taskId,
        triggerSource = triggerSource,
        scheduledForAt = scheduledForAt,
        startedAt = startedAt,
        finishedAt = finishedAt,
        status = status,
        summary = summary,
        notified = notified,
        archiveConversationKey = archiveConversationKey,
        modelLabel = modelLabel,
    )

    companion object {
        fun of(entity: ScheduledTaskRunEntity): ScheduledTaskRunBackupRecord = ScheduledTaskRunBackupRecord(
            id = entity.id,
            taskId = entity.taskId,
            triggerSource = entity.triggerSource,
            scheduledForAt = entity.scheduledForAt,
            startedAt = entity.startedAt,
            finishedAt = entity.finishedAt,
            status = entity.status,
            summary = entity.summary,
            notified = entity.notified,
            archiveConversationKey = entity.archiveConversationKey,
            modelLabel = entity.modelLabel,
        )
    }
}
