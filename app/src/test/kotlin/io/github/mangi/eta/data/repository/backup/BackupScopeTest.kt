package io.github.mangi.eta.data.repository.backup

import android.content.Context
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.db.ConversationEntity
import io.github.mangi.eta.data.db.ConversationFolderEntity
import io.github.mangi.eta.data.db.ConversationMessageEntity
import io.github.mangi.eta.data.db.ConversationTagEntity
import io.github.mangi.eta.data.db.ConversationTagLinkEntity
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.MemoryFactEntity
import io.github.mangi.eta.data.db.ModelPriceEntity
import io.github.mangi.eta.data.db.UsageLedgerEntity
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.repository.AgentMemoryRepository
import io.github.mangi.eta.data.repository.CharacterMemoryRepository
import io.github.mangi.eta.data.repository.CharacterRepository
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.agent.roleplay.CharacterCardCodec
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackupScopeTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        EtaDatabase.closeForTests()
        context.deleteDatabase("eta.db")
        SettingsDataStore.init(context)
        ProviderRepository.init(context)
        AgentMemoryRepository.init(context)
        AgentMemoryRepository.replaceAll("")
        runBlocking {
            SettingsDataStore.setSelection(null, null)
            SettingsDataStore.setOfficialModelCatalogRevision(0)
        }
    }

    private fun seedEveryDomain() = runBlocking {
        val database = EtaDatabase.get(context)
        val dao = database.conversationDao()
        dao.insertConversations(listOf(ConversationEntity("c1", "会话", false, createdAt = 1, updatedAt = 2)))
        dao.insertMessages(listOf(ConversationMessageEntity("m1", "c1", 0, "user", "你好")))
        val organize = database.conversationOrganizeDao()
        organize.upsertFolder(ConversationFolderEntity("folder-1", "工作", 0, 1L))
        organize.upsertTag(ConversationTagEntity("tag-1", "重要", 1L))
        organize.linkTag(ConversationTagLinkEntity("c1", "tag-1"))
        database.memoryFactDao().upsert(
            MemoryFactEntity(
                id = "fact-1", content = "用户偏好 Kotlin", category = "preference",
                createdAt = 1L, updatedAt = 2L,
            ),
        )
        database.usageLedgerDao().insert(
            UsageLedgerEntity(
                id = "usage-1", providerId = "p1", modelId = "m1",
                inputTokens = 10, outputTokens = 20, costMicros = 123L, createdAt = 1L,
            ),
        )
        database.usageLedgerDao().upsertPrice(
            ModelPriceEntity(
                providerId = "p1", modelId = "m1", inputMicros = 1L, outputMicros = 2L, updatedAt = 1L,
            ),
        )
        database.skillDao().upsertRegistryEntry(
            io.github.mangi.eta.data.db.SkillRegistryEntity("skill-1", true, "builtin", "installed"),
        )
        ProviderRepository.addProvider(
            OpenAiCompatibleProviderSetting(id = "p1", name = "测试服务商", baseUrl = "https://example.com/v1"),
        )
        AgentMemoryRepository.replaceAll("# 记忆")
        CharacterRepository.initialize(context)
        CharacterRepository.create(CharacterCardCodec.create("角色"))
    }

    private suspend fun providers(): List<io.github.mangi.eta.data.model.ProviderSetting> =
        ProviderRepository.allProviders()

    private fun exportJson(scopes: Set<BackupScope>): String {
        val output = ByteArrayOutputStream()
        runBlocking { EtaBackupRepository.export(context, output, passphrase = null, scopes = scopes) }
        return output.toString(Charsets.UTF_8.name())
    }

    @Test
    fun fullExportCarriesEveryDomain() {
        seedEveryDomain()
        val document = Json.decodeFromString<EtaBackupDocument>(exportJson(BackupScope.ALL))

        assertEquals(listOf(BackupScopeCodec.ALL), document.scopes)
        assertEquals(1, document.conversations.size)
        assertEquals(1, document.messages.size)
        assertEquals(1, document.conversationFolders.size)
        assertEquals(1, document.conversationTags.size)
        assertEquals(1, document.conversationTagLinks.size)
        assertEquals(1, document.memoryFacts.size)
        assertEquals(1, document.usageLedger.size)
        assertEquals(1, document.modelPrices.size)
        assertEquals(1, document.skillRegistry.size)
        assertTrue(document.providers.isNotEmpty())
        assertEquals("# 记忆", document.memoryMd)
        assertEquals(1, document.roleplay?.characters?.size)
    }

    @Test
    fun conversationsOnlyExportCarriesNoOtherDomain() {
        seedEveryDomain()
        val document = Json.decodeFromString<EtaBackupDocument>(
            exportJson(setOf(BackupScope.Conversations)),
        )

        assertEquals(listOf(BackupScope.Conversations.wireValue), document.scopes)
        assertEquals(1, document.conversations.size)
        assertEquals(1, document.messages.size)
        assertEquals(1, document.conversationFolders.size)
        assertEquals(1, document.conversationTags.size)
        assertEquals(1, document.conversationTagLinks.size)
        // 域未选中时必须彻底不出现，而不是空壳。
        assertTrue(document.providers.isEmpty())
        assertNull(document.selectedProviderId)
        assertNull(document.selectedModelId)
        assertEquals(0, document.catalogRevision)
        assertEquals("", document.memoryMd)
        assertTrue(document.memoryFacts.isEmpty())
        assertTrue(document.usageLedger.isEmpty())
        assertTrue(document.modelPrices.isEmpty())
        assertTrue(document.skillRegistry.isEmpty())
        assertTrue(document.mcpServers.isEmpty())
        assertTrue(document.scheduledTasks.isEmpty())
        assertNull(document.roleplay)
    }

    @Test
    fun memoryOnlyExportCarriesMemoryButNoConversations() {
        seedEveryDomain()
        val document = Json.decodeFromString<EtaBackupDocument>(exportJson(setOf(BackupScope.Memory)))

        assertEquals("# 记忆", document.memoryMd)
        assertEquals(1, document.memoryFacts.size)
        assertTrue(document.conversations.isEmpty())
        assertTrue(document.messages.isEmpty())
        assertTrue(document.providers.isEmpty())
        assertTrue(document.usageLedger.isEmpty())
    }

    @Test
    fun usageOnlyExportCarriesLedgerAndPricesOnly() {
        seedEveryDomain()
        val document = Json.decodeFromString<EtaBackupDocument>(exportJson(setOf(BackupScope.Usage)))

        assertEquals(1, document.usageLedger.size)
        assertEquals(1, document.modelPrices.size)
        assertTrue(document.conversations.isEmpty())
        assertTrue(document.memoryFacts.isEmpty())
        assertEquals("", document.memoryMd)
    }

    @Test
    fun partialImportLeavesUnselectedDomainsUntouched() {
        seedEveryDomain()
        val conversationsOnly = exportJson(setOf(BackupScope.Conversations))

        val database = EtaDatabase.get(context)
        runBlocking {
            database.memoryFactDao().deleteAll()
            database.usageLedgerDao().deleteAllEntries()
            database.skillDao().deleteRegistryEntries()
            AgentMemoryRepository.replaceAll("设备上的记忆")
            EtaBackupRepository.import(context, ByteArrayInputStream(conversationsOnly.toByteArray()))
        }

        // 备份里没有的域必须保持设备现状。
        assertEquals("设备上的记忆", AgentMemoryRepository.snapshot().content)
        assertTrue(runBlocking { database.memoryFactDao().all() }.isEmpty())
        assertTrue(runBlocking { database.usageLedgerDao().since(0L) }.isEmpty())
        assertTrue(runBlocking { database.skillDao().registryEntries() }.isEmpty())
        // 备份里有的域被替换。
        assertEquals(1, runBlocking { database.conversationDao().conversationEntities() }.size)
        assertEquals(1, runBlocking { database.conversationOrganizeDao().folders() }.size)
        assertEquals(1, runBlocking { database.conversationOrganizeDao().tags() }.size)
        assertEquals(1, runBlocking { database.conversationOrganizeDao().tagLinks() }.size)
    }

    @Test
    fun conversationsOnlyImportKeepsExistingProvidersAndTheirCredentials() {
        seedEveryDomain()
        val conversationsOnly = exportJson(setOf(BackupScope.Conversations))
        val forgotten = mutableListOf<String>()

        runBlocking {
            EtaBackupRepository.import(
                context,
                ByteArrayInputStream(conversationsOnly.toByteArray()),
                forgetCredentials = { forgotten += it },
            )
        }

        // 服务商域没被选中：既不能清库，也不能顺手清掉设备上的订阅凭据。
        assertTrue(forgotten.isEmpty())
        assertTrue(runBlocking { providers() }.any { it.id == "p1" })
    }

    @Test
    fun memoryOnlyImportLeavesCharacterMemoriesAlone() {
        seedEveryDomain()
        val character = runBlocking {
            CharacterRepository.initialize(context)
            CharacterRepository.create(CharacterCardCodec.create("剧情角色"))
        }
        CharacterMemoryRepository.replaceAll(context, character.id, "设备上的剧情记忆")
        val memoryOnly = exportJson(setOf(BackupScope.Memory))

        runBlocking {
            EtaBackupRepository.import(context, ByteArrayInputStream(memoryOnly.toByteArray()))
        }

        // 角色记忆属于角色域：只导入记忆域时不能被改写。
        assertEquals("设备上的剧情记忆", CharacterMemoryRepository.snapshot(context, character.id).content)
        assertEquals("剧情角色", runBlocking { CharacterRepository.get(character.id) }?.card?.name)
    }

    @Test
    fun roundTripOfTheNewEntitiesIsIdempotent() {
        seedEveryDomain()
        val full = exportJson(BackupScope.ALL)
        val database = EtaDatabase.get(context)

        runBlocking {
            EtaBackupRepository.import(context, ByteArrayInputStream(full.toByteArray()))
            EtaBackupRepository.import(context, ByteArrayInputStream(full.toByteArray()))
        }

        assertEquals(1, runBlocking { database.memoryFactDao().all() }.size)
        assertEquals(1, runBlocking { database.usageLedgerDao().since(0L) }.size)
        assertEquals(1, runBlocking { database.usageLedgerDao().prices() }.size)
        assertEquals(1, runBlocking { database.conversationOrganizeDao().folders() }.size)
        assertEquals(1, runBlocking { database.conversationOrganizeDao().tags() }.size)
        assertEquals(1, runBlocking { database.conversationOrganizeDao().tagLinks() }.size)
        assertEquals(1, runBlocking { database.skillDao().registryEntries() }.size)
    }

    @Test
    fun encryptedExportIsOpaqueAndRestoresWithThePassphrase() {
        seedEveryDomain()
        val plain = ByteArrayOutputStream()
        val encrypted = ByteArrayOutputStream()
        runBlocking {
            EtaBackupRepository.export(context, plain, passphrase = null)
            EtaBackupRepository.export(context, encrypted, passphrase = "passphrase-1234")
        }

        val raw = encrypted.toByteArray()
        assertTrue(BackupCrypto.isEncrypted(raw.copyOfRange(0, BackupCrypto.MAGIC.size)))
        assertFalse(raw.toString(Charsets.ISO_8859_1).contains("会话"))
        assertFalse(raw.toString(Charsets.ISO_8859_1).contains("用户偏好 Kotlin"))

        val database = EtaDatabase.get(context)
        runBlocking { database.conversationDao().deleteConversations() }
        runBlocking {
            EtaBackupRepository.import(
                context,
                ByteArrayInputStream(raw),
                passphrase = "passphrase-1234",
            )
        }
        assertEquals(1, runBlocking { database.conversationDao().conversationEntities() }.size)
        assertEquals(1, runBlocking { database.memoryFactDao().all() }.size)
    }

    @Test
    fun encryptedExportWithoutPassphraseIsRejectedBeforeAnyDataChanges() {
        seedEveryDomain()
        val encrypted = ByteArrayOutputStream()
        runBlocking { EtaBackupRepository.export(context, encrypted, passphrase = "passphrase-1234") }

        val failure = runCatching {
            runBlocking {
                EtaBackupRepository.import(context, ByteArrayInputStream(encrypted.toByteArray()))
            }
        }.exceptionOrNull()

        assertTrue(failure is BackupCrypto.BackupCryptoException)
        assertEquals(
            BackupCrypto.ErrorCode.PassphraseRequired,
            (failure as BackupCrypto.BackupCryptoException).code,
        )
        assertEquals(1, runBlocking { EtaDatabase.get(context).conversationDao().conversationEntities() }.size)
    }

    @Test
    fun publishedPlaintextBackupStillImports() {
        seedEveryDomain()
        val legacy = """
            {"format":"eta-backup","schemaVersion":4,"exportedAt":0,
             "conversations":[{"id":"legacy","title":"旧备份","thinkingEnabled":false,"createdAt":1,"updatedAt":2}],
             "messages":[{"id":"legacy-m","conversationId":"legacy","sortIndex":0,"type":"user","content":"旧消息"}]}
        """.trimIndent()

        val summary = runBlocking {
            EtaBackupRepository.import(context, ByteArrayInputStream(legacy.toByteArray()))
        }

        assertEquals(1, summary.conversationCount)
        assertEquals("旧消息", runBlocking {
            EtaDatabase.get(context).conversationDao().messages().single().content
        })
    }

    @Test
    fun scopeCodecRejectsUnknownScopes() {
        val failure = runCatching { BackupScopeCodec.decode(listOf("conversations", "wat")) }.exceptionOrNull()

        assertTrue(failure is EtaBackupException)
    }

    @Test
    fun legacyDocumentWithoutScopesFallsBackToTheV401DomainSet() {
        val document = EtaBackupDocument(exportedAt = 0L, scopes = null)

        assertEquals(BackupScope.LEGACY, document.resolvedScopes())
        assertTrue(BackupScope.Usage !in document.resolvedScopes())
        assertTrue(BackupScope.Conversations in document.resolvedScopes())
    }

    @Test
    fun allScopeEncodesAsASingleTokenAndDecodesBack() {
        assertEquals(listOf(BackupScopeCodec.ALL), BackupScopeCodec.encode(BackupScope.ALL))
        assertEquals(BackupScope.ALL, BackupScopeCodec.decode(listOf(BackupScopeCodec.ALL)))
    }
}
