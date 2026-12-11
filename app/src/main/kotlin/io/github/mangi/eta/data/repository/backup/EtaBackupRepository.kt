package io.github.mangi.eta.data.repository.backup

import android.content.Context
import androidx.room.withTransaction
import io.github.mangi.eta.data.db.ConversationContextCheckpointEntity
import io.github.mangi.eta.data.db.ConversationEntity
import io.github.mangi.eta.data.db.ConversationFolderEntity
import io.github.mangi.eta.data.db.ConversationMessageEntity
import io.github.mangi.eta.data.db.ConversationStateEntity
import io.github.mangi.eta.data.db.ConversationTagEntity
import io.github.mangi.eta.data.db.ConversationTagLinkEntity
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.MemoryFactEntity
import io.github.mangi.eta.data.db.ModelPriceEntity
import io.github.mangi.eta.data.db.ProjectEntity
import io.github.mangi.eta.data.db.ProviderEntity
import io.github.mangi.eta.data.db.ProviderModelEntity
import io.github.mangi.eta.data.db.ProviderWithModelsSeed
import io.github.mangi.eta.data.db.UsageLedgerEntity
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.Settings
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.core.safeStackTrace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import java.io.InputStream
import java.io.OutputStream
import io.github.mangi.eta.data.repository.AgentMemoryRepository
import io.github.mangi.eta.data.repository.CharacterMemoryRepository
import io.github.mangi.eta.data.repository.CharacterRepository
import io.github.mangi.eta.data.repository.ProviderCredentialRepository
import io.github.mangi.eta.data.repository.ProviderRepository

/** Eta 用户数据备份；旧备份没有角色字段时保留设备上的角色库。 */
@Serializable
internal data class EtaBackupDocument(
    val format: String = FORMAT,
    val schemaVersion: Int = SCHEMA_VERSION,
    val exportedAt: Long,
    /** 本次导出覆盖的域；null 表示 v4.0.1 及更早的备份。 */
    val scopes: List<String>? = null,
    val providers: List<EtaBackupProvider> = emptyList(),
    val catalogRevision: Int = 0,
    val selectedProviderId: String? = null,
    val selectedModelId: String? = null,
    val conversations: List<ConversationEntity> = emptyList(),
    val messages: List<ConversationMessageEntity> = emptyList(),
    val contextCheckpoints: List<ConversationContextCheckpointEntity> = emptyList(),
    val conversationState: ConversationStateEntity? = null,
    val memoryMd: String = "",
    val roleplay: CharacterBackupData? = null,
    val skillRegistry: List<SkillRegistryBackupRecord> = emptyList(),
    val mcpServers: List<McpServerBackupRecord> = emptyList(),
    val scheduledTasks: List<ScheduledTaskBackupRecord> = emptyList(),
    val scheduledTaskRuns: List<ScheduledTaskRunBackupRecord> = emptyList(),
    val memoryFacts: List<MemoryFactEntity> = emptyList(),
    val usageLedger: List<UsageLedgerEntity> = emptyList(),
    val modelPrices: List<ModelPriceEntity> = emptyList(),
    val conversationFolders: List<ConversationFolderEntity> = emptyList(),
    val conversationTags: List<ConversationTagEntity> = emptyList(),
    val conversationTagLinks: List<ConversationTagLinkEntity> = emptyList(),
    val projects: List<ProjectEntity> = emptyList(),
) {
    companion object {
        const val FORMAT = "eta-backup"
        // 旧版会把未知原生 Provider 当作 OpenAI-compatible，必须通过备份版本阻止错误恢复。
        const val SCHEMA_VERSION = 4
    }

    /** null（旧备份）按 v4.0.1 的四个域替换；选择性备份按声明的域替换，其余域保留设备现状。 */
    fun resolvedScopes(): Set<BackupScope> = BackupScopeCodec.decode(scopes) ?: BackupScope.LEGACY
}

@Serializable
internal data class EtaBackupProvider(
    val provider: ProviderEntity,
    val models: List<ProviderModelEntity> = emptyList(),
)

internal data class EtaBackupSummary(
    val providerCount: Int,
    val modelCount: Int,
    val conversationCount: Int,
    val messageCount: Int,
    val memoryBytes: Int,
    val characterCount: Int = 0,
    val projectCount: Int = 0,
)

internal class EtaBackupException(message: String, cause: Throwable? = null) :
    IllegalArgumentException(message, cause)

internal object EtaBackupRepository {
    private const val EXPORT_PAGE_SIZE = 64
    private const val SCHEDULED_RUN_EXPORT_LIMIT = 1_000

    /**
     * 导出备份。
     *
     * [passphrase] 为空时写明文 JSON，与 v4.0.1 完全一致；非空时整体经 [BackupCrypto] 加密。
     * [scopes] 决定写哪些域，没选的域在文件里连字段都不出现。
     */
    suspend fun export(
        context: Context,
        output: OutputStream,
        passphrase: String? = null,
        scopes: Set<BackupScope> = BackupScope.ALL,
    ): EtaBackupSummary = withContext(Dispatchers.IO) {
        var phase = "prepare_export"
        try {
            val appContext = context.applicationContext
            CharacterRepository.initialize(appContext)
            val database = EtaDatabase.get(appContext)
            val settings = SettingsDataStore.settings()
            val catalogRevision = SettingsDataStore.officialModelCatalogRevision()
            val secret = passphrase?.takeIf { it.isNotEmpty() }
            if (secret == null) {
                EtaBackupJsonStreams.export(appContext, output, onPhase = { phase = it }) { writer ->
                    writeDocument(appContext, writer, database, settings, catalogRevision, scopes) { phase = it }
                }
            } else {
                val encrypting = BackupCrypto.encryptingStream(output, secret)
                try {
                    val summary = EtaBackupJsonStreams.export(appContext, encrypting, onPhase = { phase = it }) { writer ->
                        writeDocument(appContext, writer, database, settings, catalogRevision, scopes) { phase = it }
                    }
                    phase = "seal_export"
                    encrypting.finish()
                    summary
                } catch (failure: Throwable) {
                    encrypting.abort()
                    throw failure
                }
            }
        } catch (failure: Throwable) {
            logFailure("export", phase, failure)
            throw failure
        }
    }

    private suspend fun writeDocument(
        appContext: Context,
        writer: EtaBackupJsonStreams.DocumentWriter,
        database: EtaDatabase,
        settings: Settings,
        catalogRevision: Int,
        scopes: Set<BackupScope>,
        onPhase: (String) -> Unit,
    ): EtaBackupSummary {
        val withProviders = BackupScope.Providers in scopes
        val withConversations = BackupScope.Conversations in scopes
        val withCharacters = BackupScope.Characters in scopes
        val withMemory = BackupScope.Memory in scopes
        return database.withTransaction {
            val dao = database.conversationDao()
            val providers = if (withProviders) {
                database.providerDao().providers().map {
                    EtaBackupProvider(it.provider.withoutOAuthSecrets(), it.models)
                }
            } else {
                emptyList()
            }
            val projects = if (withConversations) database.projectDao().projects() else emptyList()
            val memory = if (withMemory) AgentMemoryRepository.snapshot().content else ""
            writer.value("format", String.serializer(), EtaBackupDocument.FORMAT)
            writer.value("schemaVersion", Int.serializer(), EtaBackupDocument.SCHEMA_VERSION)
            writer.value("exportedAt", Long.serializer(), System.currentTimeMillis())
            writer.value("scopes", ListSerializer(String.serializer()), BackupScopeCodec.encode(scopes))
            writer.value("providers", ListSerializer(EtaBackupProvider.serializer()), providers)
            writer.value("catalogRevision", Int.serializer(), if (withProviders) catalogRevision else 0)
            writer.value(
                "selectedProviderId",
                String.serializer().nullable,
                if (withProviders) settings.selectedProviderId else null,
            )
            writer.value(
                "selectedModelId",
                String.serializer().nullable,
                if (withProviders) settings.selectedModelId else null,
            )
            writer.value(
                "conversationState",
                ConversationStateEntity.serializer().nullable,
                if (withConversations) dao.state() else null,
            )
            writer.value("memoryMd", String.serializer(), memory)
            writer.value("projects", ListSerializer(ProjectEntity.serializer()), projects)
            val boundAvatars = linkedMapOf<String, String?>()
            var conversationCount = 0
            var messageCount = 0
            if (withConversations) {
                onPhase("export_conversations")
                writer.beginArray(EtaBackupJsonStreams.CONVERSATIONS)
                exportRows({ dao.conversationEntityRowsPage(EXPORT_PAGE_SIZE, it) }) { raw ->
                    val row = dao.restoreConversation(raw)
                    writer.record(ConversationEntity.serializer(), row)
                    if (withCharacters) {
                        CharacterBackupTransfer.avatarReference(row)?.let { (id, avatar) ->
                            if (id !in boundAvatars) boundAvatars[id] = avatar
                        }
                    }
                    conversationCount++
                }
                writer.endArray()
                onPhase("export_messages")
                writer.beginArray(EtaBackupJsonStreams.MESSAGES)
                exportRows({ dao.allMessageRowsPage(EXPORT_PAGE_SIZE, it) }) { raw ->
                    writer.record(ConversationMessageEntity.serializer(), dao.restoreMessage(raw))
                    messageCount++
                }
                writer.endArray()
                onPhase("export_checkpoints")
                writer.beginArray(EtaBackupJsonStreams.CHECKPOINTS)
                exportRows({ dao.contextCheckpointRowsPage(EXPORT_PAGE_SIZE, it) }) { raw ->
                    writer.record(ConversationContextCheckpointEntity.serializer(), dao.restoreCheckpoint(raw))
                }
                writer.endArray()
                onPhase("export_organize")
                val organize = database.conversationOrganizeDao()
                writer.value(
                    BackupRecordFields.CONVERSATION_FOLDERS,
                    ListSerializer(ConversationFolderEntity.serializer()),
                    organize.folders(),
                )
                writer.value(
                    BackupRecordFields.CONVERSATION_TAGS,
                    ListSerializer(ConversationTagEntity.serializer()),
                    organize.tags(),
                )
                writer.value(
                    BackupRecordFields.CONVERSATION_TAG_LINKS,
                    ListSerializer(ConversationTagLinkEntity.serializer()),
                    organize.tagLinks(),
                )
            } else {
                // 域未选中时字段仍要出现为合法空数组，读取侧才不用区分「缺失」与「空」。
                writer.beginArray(EtaBackupJsonStreams.CONVERSATIONS); writer.endArray()
                writer.beginArray(EtaBackupJsonStreams.MESSAGES); writer.endArray()
                writer.beginArray(EtaBackupJsonStreams.CHECKPOINTS); writer.endArray()
            }
            onPhase("export_roleplay")
            val roleplay = if (withCharacters) {
                CharacterBackupTransfer.snapshot(appContext, boundAvatars)
            } else {
                null
            }
            writer.value("roleplay", CharacterBackupData.serializer().nullable, roleplay)
            onPhase("export_domains")
            if (BackupScope.Skills in scopes) {
                writer.value(
                    BackupRecordFields.SKILL_REGISTRY,
                    ListSerializer(SkillRegistryBackupRecord.serializer()),
                    database.skillDao().registryEntries().map(SkillRegistryBackupRecord::of),
                )
            }
            if (BackupScope.Mcp in scopes) {
                writer.value(
                    BackupRecordFields.MCP_SERVERS,
                    ListSerializer(McpServerBackupRecord.serializer()),
                    database.mcpServerDao().servers().map(McpServerBackupRecord::of),
                )
            }
            if (BackupScope.Scheduled in scopes) {
                val scheduled = database.scheduledTaskDao()
                val tasks = scheduled.allTasks()
                writer.value(
                    BackupRecordFields.SCHEDULED_TASKS,
                    ListSerializer(ScheduledTaskBackupRecord.serializer()),
                    tasks.map(ScheduledTaskBackupRecord::of),
                )
                writer.value(
                    BackupRecordFields.SCHEDULED_TASK_RUNS,
                    ListSerializer(ScheduledTaskRunBackupRecord.serializer()),
                    tasks.flatMap { task ->
                        scheduled.listRuns(task.id, SCHEDULED_RUN_EXPORT_LIMIT).map(ScheduledTaskRunBackupRecord::of)
                    },
                )
            }
            if (withMemory) {
                writer.value(
                    BackupRecordFields.MEMORY_FACTS,
                    ListSerializer(MemoryFactEntity.serializer()),
                    database.memoryFactDao().all(),
                )
            }
            if (BackupScope.Usage in scopes) {
                val usage = database.usageLedgerDao()
                writer.value(
                    BackupRecordFields.USAGE_LEDGER,
                    ListSerializer(UsageLedgerEntity.serializer()),
                    usage.since(0L),
                )
                writer.value(
                    BackupRecordFields.MODEL_PRICES,
                    ListSerializer(ModelPriceEntity.serializer()),
                    usage.prices(),
                )
            }
            EtaBackupSummary(providers.size, providers.sumOf { it.models.size }, conversationCount,
                messageCount, memory.toByteArray(Charsets.UTF_8).size, roleplay?.characters?.size ?: 0, projects.size)
        }
    }

    /**
     * 导入备份。
     *
     * [passphrase] 为空时只接受明文备份；遇到加密备份会抛 [BackupCrypto.BackupCryptoException]
     * 且 code 为 [BackupCrypto.ErrorCode.PassphraseRequired]，UI 据此提示输入口令。
     */
    suspend fun import(
        context: Context,
        input: InputStream,
        passphrase: String? = null,
        onCommitted: () -> Unit = {},
        forgetCredentials: (String) -> Unit = ProviderCredentialRepository::forget,
    ): EtaBackupSummary = withContext(Dispatchers.IO) {
        var phase = "stage_import"
        try {
            val appContext = context.applicationContext
            val decrypted = BackupCrypto.openForImport(input, passphrase)
            EtaBackupJsonStreams.stage(appContext, decrypted) { phase = it }.use { staged ->
                phase = "validate_import"
                val summary = EtaBackupValidation.validate(staged)
                val document = staged.header
                val scopes = document.resolvedScopes()
                val database = EtaDatabase.get(appContext)
                val withProviders = BackupScope.Providers in scopes
                val withConversations = BackupScope.Conversations in scopes
                val withCharacters = BackupScope.Characters in scopes
                val withMemory = BackupScope.Memory in scopes
                val previousMemory = AgentMemoryRepository.snapshot().content
                // 只在角色域真的被替换时才需要回滚角色记忆。
                val previousRoleMemories = if (withCharacters) {
                    document.roleplay?.assets.orEmpty().associate {
                        it.characterId to CharacterMemoryRepository.snapshot(appContext, it.characterId).content
                    }
                } else {
                    emptyMap()
                }
                phase = "restore_assets"
                val avatarPaths = if (withCharacters) {
                    document.roleplay?.let { CharacterBackupTransfer.restoreAssets(appContext, it) }.orEmpty()
                } else {
                    emptyMap()
                }
                val cancellation = currentCoroutineContext()
                val oauthProviders = if (withProviders) {
                    document.providers.map { it.provider }.filter { ProviderAuthModes.isOAuth(it.authMode) }
                } else {
                    emptyList()
                }
                val credentialIds = if (withProviders) {
                    document.providers.mapTo(linkedSetOf()) { it.provider.id }
                } else {
                    linkedSetOf()
                }
                // 显式检查原任务取消，使 Room 提交到凭据清理之间不留下被取消打断的空隙。
                withContext(NonCancellable) {
                    var memoryWriteStarted = false
                    var roleMemoryWriteStarted = false
                    try {
                        database.withTransaction {
                            cancellation.ensureActive()
                            val dao = database.conversationDao()
                            if (withProviders) {
                                phase = "restore_providers"
                                credentialIds += database.providerDao().providers().map { it.provider.id }
                                database.providerDao().replaceAll(document.providers.map {
                                    ProviderWithModelsSeed(it.provider.awaitingCredentialCleanup(), it.models)
                                })
                            }
                            if (withConversations) {
                                phase = "clear_conversations"
                                // 标签关联对会话与标签都有 CASCADE，先清干净再重建。
                                val organize = database.conversationOrganizeDao()
                                organize.deleteAllTagLinks()
                                organize.deleteAllTags()
                                organize.deleteAllFolders()
                                dao.deleteMessages()
                                dao.deleteContextCheckpoints()
                                dao.deleteConversations()
                                dao.deleteState()
                                val projectDao = database.projectDao()
                                phase = "restore_projects"
                                projectDao.deleteAll()
                                if (document.projects.isNotEmpty()) projectDao.insertAll(document.projects)
                                val projectIds = document.projects.mapTo(hashSetOf()) { it.id }
                                phase = "restore_conversations"
                                staged.conversations { row ->
                                    cancellation.ensureActive()
                                    val normalized = if (row.projectId != null && row.projectId !in projectIds) row.copy(projectId = null) else row
                                    dao.insertConversations(listOf(CharacterBackupTransfer.remapConversation(normalized, avatarPaths)))
                                }
                                phase = "restore_messages"
                                staged.messages {
                                    cancellation.ensureActive()
                                    dao.insertMessages(listOf(it))
                                }
                                phase = "restore_checkpoints"
                                staged.checkpoints {
                                    cancellation.ensureActive()
                                    dao.insertContextCheckpoints(listOf(it))
                                }
                                document.conversationState?.let { dao.insertState(it) }
                                phase = "restore_organize"
                                staged.conversationFolders().forEach { organize.upsertFolder(it) }
                                staged.conversationTags().forEach { organize.upsertTag(it) }
                                staged.conversationTagLinks().forEach { organize.linkTag(it) }
                            }
                            if (withCharacters) {
                                phase = "restore_roleplay"
                                document.roleplay?.let { roleplay ->
                                    // 备份只带头像内容，恢复后按当前设备重新生成的路径改写；
                                    // 没带头像的角色保留备份里的原值（可能为空）。
                                    val restoredCharacters = roleplay.characters.map { character ->
                                        character.copy(avatarPath = avatarPaths[character.id] ?: character.avatarPath)
                                    }
                                    database.characterDao().replaceAll(
                                        restoredCharacters,
                                        roleplay.persona,
                                    )
                                    // 角色记忆属于角色域：只导入了记忆域时不能顺手改写角色剧情记忆。
                                    roleMemoryWriteStarted = true
                                    CharacterBackupTransfer.restoreMemories(appContext, roleplay)
                                }
                            }
                            if (BackupScope.Skills in scopes) {
                                phase = "restore_skills"
                                database.skillDao().replaceRegistry(
                                    staged.skillRegistry().map { it.toEntity() },
                                )
                            }
                            if (BackupScope.Mcp in scopes) {
                                phase = "restore_mcp"
                                val mcp = database.mcpServerDao()
                                mcp.serverRows().forEach { mcp.delete(it.id) }
                                staged.mcpServers().forEach { mcp.insert(it.toEntity()) }
                            }
                            if (BackupScope.Scheduled in scopes) {
                                phase = "restore_scheduled"
                                val scheduled = database.scheduledTaskDao()
                                // 没有整表删除：逐个删任务，运行记录随 CASCADE 一起清掉。
                                scheduled.allTasks().forEach { scheduled.deleteTask(it.id) }
                                staged.scheduledTasks().forEach { scheduled.upsertTask(it.toEntity()) }
                                staged.scheduledTaskRuns().forEach { scheduled.upsertRun(it.toEntity()) }
                            }
                            if (BackupScope.Usage in scopes) {
                                phase = "restore_usage"
                                val usage = database.usageLedgerDao()
                                usage.deleteAllEntries()
                                usage.deleteAllPrices()
                                staged.usageLedger().forEach { usage.insert(it) }
                                staged.modelPrices().forEach { usage.upsertPrice(it) }
                            }
                            if (withMemory) {
                                phase = "restore_memory"
                                cancellation.ensureActive()
                                memoryWriteStarted = true
                                AgentMemoryRepository.replaceAll(document.memoryMd)
                                val facts = database.memoryFactDao()
                                facts.deleteAll()
                                staged.memoryFacts().forEach { facts.upsert(it) }
                                cancellation.ensureActive()
                            }
                        }
                    } catch (failure: Throwable) {
                        // 两套记忆各自按「是否真的开始写过」回滚，互不牵连。
                        if (memoryWriteStarted) {
                            try { AgentMemoryRepository.replaceAll(previousMemory) } catch (restoreFailure: Throwable) {
                                failure.addSuppressed(restoreFailure)
                            }
                        }
                        if (roleMemoryWriteStarted) {
                            previousRoleMemories.forEach { (id, content) ->
                                try { CharacterMemoryRepository.replaceAll(appContext, id, content) } catch (restoreFailure: Throwable) {
                                    failure.addSuppressed(restoreFailure)
                                }
                            }
                        }
                        CharacterBackupTransfer.discardAssets(avatarPaths, failure)
                        throw failure
                    }
                    onCommitted()
                    if (withProviders) {
                        try {
                            phase = "clear_provider_credentials"
                            credentialIds.forEach(forgetCredentials)
                            phase = "activate_provider_connections"
                            database.withTransaction {
                                oauthProviders.forEach { provider ->
                                    check(database.providerDao().activateRestoredOAuthProvider(
                                        provider.id, provider.authMode, provider.isEnabled,
                                    ) == 1)
                                }
                            }
                        } catch (failure: Exception) {
                            throw IllegalStateException(
                                AppStrings.get(
                                    R.string.backup_err_import_oauth_cleanup_incomplete,
                                    "数据已导入，但订阅登录清理未完成。订阅连接保持停用，请重新选择登录方式并登录。",
                                ),
                                failure,
                            )
                        }
                        try {
                            phase = "restore_settings"
                            SettingsDataStore.setSelection(document.selectedProviderId, document.selectedModelId)
                            SettingsDataStore.setOfficialModelCatalogRevision(document.catalogRevision)
                            ProviderRepository.ensureBuiltInsMerged()
                            ProviderRepository.repairSelection()
                        } catch (failure: Exception) {
                            throw IllegalStateException(
                                AppStrings.get(
                                    R.string.backup_err_import_default_model_incomplete,
                                    "数据已导入，但默认模型设置未完全恢复，请重新选择服务商和模型。",
                                ),
                                failure,
                            )
                        }
                    }
                }
                summary
            }
        } catch (failure: Throwable) {
            logFailure("import", phase, failure)
            throw failure
        }
    }

    suspend fun inspect(
        context: Context,
        input: InputStream,
        passphrase: String? = null,
    ): EtaBackupSummary = withContext(Dispatchers.IO) {
        val decrypted = BackupCrypto.openForImport(input, passphrase)
        EtaBackupJsonStreams.stage(context.applicationContext, decrypted).use { EtaBackupValidation.validate(it) }
    }

    private suspend fun <T> exportRows(load: suspend (Int) -> List<T>, write: suspend (T) -> Unit) {
        var offset = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = load(offset)
            for (row in page) {
                currentCoroutineContext().ensureActive()
                write(row)
            }
            if (page.size < EXPORT_PAGE_SIZE) return
            offset += page.size
        }
    }

    private fun ProviderEntity.withoutOAuthSecrets(): ProviderEntity =
        if (authMode == ProviderAuthModes.API_KEY) this else copy(apiKey = "")

    private fun ProviderEntity.awaitingCredentialCleanup(): ProviderEntity =
        if (ProviderAuthModes.isOAuth(authMode)) {
            // 即使提交后进程中断，导入的相同 ID 也不能接上设备中尚未清除的旧授权。
            copy(authMode = ProviderAuthModes.API_KEY, apiKey = "", isEnabled = false)
        } else withoutOAuthSecrets()

    private fun logFailure(operation: String, phase: String, failure: Throwable) {
        if (failure is CancellationException) return
        AndroidAgentLogger.error("Agent backup failed: operation=$operation phase=$phase " +
            "type=${failure.safeLogType()}\n${failure.safeStackTrace()}")
    }
}
