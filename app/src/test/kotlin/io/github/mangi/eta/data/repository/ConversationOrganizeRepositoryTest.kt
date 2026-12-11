package io.github.mangi.eta.data.repository

import android.content.Context
import io.github.mangi.eta.data.db.ConversationEntity
import io.github.mangi.eta.data.db.ConversationFolderEntity
import io.github.mangi.eta.data.db.ConversationIdentity
import io.github.mangi.eta.data.db.ConversationTagEntity
import io.github.mangi.eta.data.db.EtaDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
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
class ConversationOrganizeRepositoryTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        EtaDatabase.closeForTests()
        context.deleteDatabase("eta.db")
    }

    @After
    fun tearDown() {
        EtaDatabase.closeForTests()
        context.deleteDatabase("eta.db")
    }

    // ── 纯策略 ─────────────────────────────────────────────────────────

    @Test
    fun tagSuggestionsPreferPrefixThenContainAndIgnoreCaseAndBlanks() {
        val tags = listOf(" Work ", "work-item", "workflow", "home", "", "   ")
        assertEquals(listOf("Work", "work-item", "workflow"), ConversationOrganizePolicy.suggestTags("wo", tags))
        assertEquals(listOf("Work", "work-item", "workflow"), ConversationOrganizePolicy.suggestTags("WO", tags))
        // 空前缀返回全部非空标签，按大小写不敏感排序。
        assertEquals(
            listOf("home", "Work", "work-item", "workflow"),
            ConversationOrganizePolicy.suggestTags("", tags),
        )
        // limit 生效。
        assertEquals(2, ConversationOrganizePolicy.suggestTags("wo", tags, limit = 2).size)
        assertEquals(emptyList<String>(), ConversationOrganizePolicy.suggestTags("wo", tags, limit = 0))
    }

    @Test
    fun tagSuggestionsFallBackToContainsWhenNoPrefixMatches() {
        val tags = listOf("my-work", "home")
        assertEquals(listOf("my-work"), ConversationOrganizePolicy.suggestTags("work", tags))
        assertEquals(emptyList<String>(), ConversationOrganizePolicy.suggestTags("zzz", tags))
    }

    @Test
    fun tagNamesAreNormalizedToSingleSpaces() {
        assertEquals("a b c", ConversationOrganizePolicy.normalizeTagName("  a\n b\t\tc  "))
        assertEquals("", ConversationOrganizePolicy.normalizeTagName("   \n\t "))
    }

    @Test
    fun quoteExcerptFlattensNewlinesAndTruncatesToLimit() {
        assertEquals("a b", ConversationOrganizePolicy.quoteExcerpt("  a\nb  "))
        val long = "x".repeat(400)
        val excerpt = ConversationOrganizePolicy.quoteExcerpt(long)
        assertEquals(ConversationOrganizePolicy.QUOTE_EXCERPT_CHARS, excerpt.length)
        assertTrue(excerpt.endsWith("…"))
        // 边界：恰好等于上限不截断。
        val exact = "y".repeat(ConversationOrganizePolicy.QUOTE_EXCERPT_CHARS)
        assertEquals(exact, ConversationOrganizePolicy.quoteExcerpt(exact))
        assertEquals("", ConversationOrganizePolicy.quoteExcerpt("abc", limit = 0))
        assertEquals("…", ConversationOrganizePolicy.quoteExcerpt("abc", limit = 1))
    }

    @Test
    fun batchIdsAreChunkedUnderTheSqliteVariableLimit() {
        val ids: List<String> = (1..1000).map { index: Int -> "conv-$index" }
        val chunks: List<List<String>> = ConversationOrganizePolicy.chunk<String>(ids)
        assertEquals(3, chunks.size)
        assertTrue(chunks.all { chunk: List<String> -> chunk.size <= ConversationOrganizePolicy.MAX_BATCH_IDS })
        assertEquals(ids, chunks.flatten())
        assertEquals(
            emptyList<List<String>>(),
            ConversationOrganizePolicy.chunk<String>(emptyList<String>()),
        )
    }

    @Test
    fun folderSortOrderAndMoveIndexStayInBounds() {
        assertEquals(0, ConversationOrganizePolicy.nextFolderSortOrder(emptyList<Int>()))
        assertEquals(4, ConversationOrganizePolicy.nextFolderSortOrder(listOf(0, 3, 1)))
        assertEquals(0, ConversationOrganizePolicy.moveFolderIndex(3, 1, -1))
        assertEquals(2, ConversationOrganizePolicy.moveFolderIndex(3, 1, 1))
        // 越界保持原位。
        assertEquals(0, ConversationOrganizePolicy.moveFolderIndex(3, 0, -1))
        assertEquals(2, ConversationOrganizePolicy.moveFolderIndex(3, 2, 1))
        assertEquals(7, ConversationOrganizePolicy.moveFolderIndex(3, 7, 1))
    }

    // ── 文件夹 ─────────────────────────────────────────────────────────

    @Test
    fun foldersAreCreatedRenamedReorderedAndDeletedWithoutLosingConversations() = runBlocking {
        val conversationId = insertConversation("conv-1")
        // JUnit 4 的 assertNotNull 返回 void，不能用它接返回值；创建后按名称查回实体再断言。
        val first = requireNotNull(ConversationOrganizeRepository.createFolder(context, " 工作 "))
        val second = requireNotNull(ConversationOrganizeRepository.createFolder(context, "个人"))
        assertEquals("工作", first.name)
        assertEquals(0, first.sortOrder)
        assertEquals(1, second.sortOrder)
        assertNull(ConversationOrganizeRepository.createFolder(context, "   "))

        ConversationOrganizeRepository.moveConversationsToFolder(context, listOf(conversationId), first.id)
        assertEquals(first.id, ConversationOrganizeRepository.organization(context).folderIdOf(conversationId))

        // 重命名与排序。
        assertTrue(ConversationOrganizeRepository.renameFolder(context, first.id, "工作区"))
        assertEquals("工作区", ConversationOrganizeRepository.folders(context).first { it.id == first.id }.name)
        assertTrue(ConversationOrganizeRepository.moveFolder(context, second.id, -1))
        val reordered: List<ConversationFolderEntity> = ConversationOrganizeRepository.folders(context)
        assertEquals(listOf(second.id, first.id), reordered.map { folder: ConversationFolderEntity -> folder.id })
        assertEquals(listOf(0, 1), reordered.map { folder: ConversationFolderEntity -> folder.sortOrder })
        // 已在首位再上移不产生写入。
        assertFalse(ConversationOrganizeRepository.moveFolder(context, second.id, -1))

        // 删除文件夹：会话退回未归类，但会话本身仍在。
        ConversationOrganizeRepository.deleteFolder(context, first.id)
        val afterDelete = ConversationOrganizeRepository.organization(context)
        assertEquals(listOf(second.id), afterDelete.folders.map { folder: ConversationFolderEntity -> folder.id })
        assertNull(afterDelete.folderIdOf(conversationId))
        assertEquals(
            listOf(conversationId),
            EtaDatabase.get(context).conversationDao().conversationIdentities()
                .map { identity: ConversationIdentity -> identity.id },
        )
    }

    @Test
    fun renameFolderRejectsBlankNamesAndUnknownIds() = runBlocking {
        val folder = requireNotNull(ConversationOrganizeRepository.createFolder(context, "A"))
        assertFalse(ConversationOrganizeRepository.renameFolder(context, folder.id, "  "))
        assertFalse(ConversationOrganizeRepository.renameFolder(context, "missing", "B"))
        assertEquals("A", ConversationOrganizeRepository.folders(context).single().name)
    }

    // ── 标签 ───────────────────────────────────────────────────────────

    @Test
    fun tagsAreUniqueByNameAndLinksAreIdempotent() = runBlocking {
        val first = requireNotNull(ConversationOrganizeRepository.ensureTag(context, " 重要 "))
        val second = requireNotNull(ConversationOrganizeRepository.ensureTag(context, "重要"))
        assertEquals(first.id, second.id)
        assertEquals("重要", second.name)
        assertEquals(1, ConversationOrganizeRepository.tags(context).size)
        assertNull(ConversationOrganizeRepository.ensureTag(context, "  "))

        val conversationId = insertConversation("conv-1")
        assertTrue(ConversationOrganizeRepository.addTagToConversations(context, listOf(conversationId), "重要"))
        // 重复加同一标签不产生第二条链接。
        ConversationOrganizeRepository.addTagToConversations(context, listOf(conversationId), "重要")
        assertEquals(listOf(first.id), ConversationOrganizeRepository.tagIdsFor(context, conversationId))
        assertEquals(listOf("重要"), ConversationOrganizeRepository.organization(context).tagNamesOf(conversationId))
    }

    @Test
    fun tagRenameRejectsDuplicatesAndDeleteRemovesEveryLink() = runBlocking {
        val conversationId = insertConversation("conv-1")
        val keep = requireNotNull(ConversationOrganizeRepository.ensureTag(context, "keep"))
        val drop = requireNotNull(ConversationOrganizeRepository.ensureTag(context, "drop"))
        ConversationOrganizeRepository.addTagToConversations(context, listOf(conversationId), "keep")
        ConversationOrganizeRepository.addTagToConversations(context, listOf(conversationId), "drop")
        assertEquals(2, ConversationOrganizeRepository.tagIdsFor(context, conversationId).size)

        // 重命名到已存在的名称被拒绝，原名保留。
        assertFalse(ConversationOrganizeRepository.renameTag(context, keep.id, "drop"))
        assertTrue(ConversationOrganizeRepository.renameTag(context, keep.id, "kept"))
        assertEquals(
            listOf("drop", "kept"),
            ConversationOrganizeRepository.tags(context).map { tag: ConversationTagEntity -> tag.name },
        )

        ConversationOrganizeRepository.deleteTag(context, drop.id)
        assertEquals(
            listOf("kept"),
            ConversationOrganizeRepository.tags(context).map { tag: ConversationTagEntity -> tag.name },
        )
        assertEquals(listOf(keep.id), ConversationOrganizeRepository.tagIdsFor(context, conversationId))

        ConversationOrganizeRepository.removeTagFromConversations(context, listOf(conversationId), keep.id)
        assertEquals(emptyList<String>(), ConversationOrganizeRepository.tagIdsFor(context, conversationId))
    }

    // ── 批量操作 ───────────────────────────────────────────────────────

    @Test
    fun batchArchiveAndMoveCoverEveryChunkedConversation() = runBlocking {
        val ids: List<String> = (1..450).map { index: Int -> insertConversation("conv-$index") }
        ConversationOrganizeRepository.setArchived(context, ids, true)
        val archived = ConversationOrganizeRepository.organization(context).archivedConversationIds
        assertEquals(ids.toSet(), archived)

        val folder = requireNotNull(ConversationOrganizeRepository.createFolder(context, "批量"))
        ConversationOrganizeRepository.moveConversationsToFolder(context, ids, folder.id)
        val organization = ConversationOrganizeRepository.organization(context)
        assertTrue(ids.all { id: String -> organization.folderIdOf(id) == folder.id })

        ConversationOrganizeRepository.setArchived(context, ids, false)
        assertTrue(ConversationOrganizeRepository.organization(context).archivedConversationIds.isEmpty())
    }

    @Test
    fun batchDeleteRemovesConversationsAndPublishesEvent() = runBlocking {
        val keep = insertConversation("conv-keep")
        val remove: List<String> = (1..3).map { index: Int -> insertConversation("conv-remove-$index") }
        val events = mutableListOf<ConversationOrganizeEvent>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            ConversationOrganizeBus.events.collect { event -> events += event }
        }
        try {
            val deleted = ConversationOrganizeRepository.deleteConversations(context, remove)
            assertEquals(3, deleted)
            assertEquals(
                listOf(keep),
                EtaDatabase.get(context).conversationDao().conversationIdentities()
                    .map { identity: ConversationIdentity -> identity.id },
            )
            val deletedEvent = events.filterIsInstance<ConversationOrganizeEvent.ConversationsDeleted>().single()
            assertEquals(remove, deletedEvent.conversationIds)
        } finally {
            job.cancel()
        }
        assertEquals(0, ConversationOrganizeRepository.deleteConversations(context, emptyList<String>()))
    }

    @Test
    fun organizationProjectsFoldersTagsAndArchiveState() = runBlocking {
        val folder = requireNotNull(ConversationOrganizeRepository.createFolder(context, "F"))
        val conversationId = insertConversation("conv-1")
        ConversationOrganizeRepository.moveConversationsToFolder(context, listOf(conversationId), folder.id)
        ConversationOrganizeRepository.setArchived(context, listOf(conversationId), true)
        ConversationOrganizeRepository.addTagToConversations(context, listOf(conversationId), "t")

        val organization = ConversationOrganizeRepository.organization(context)
        assertEquals(listOf(folder.id), organization.folders.map { item: ConversationFolderEntity -> item.id })
        assertEquals(listOf("t"), organization.tags.map { tag: ConversationTagEntity -> tag.name })
        assertEquals(folder.id, organization.folderIdOf(conversationId))
        assertTrue(organization.isArchived(conversationId))
        assertEquals(listOf("t"), organization.tagNamesOf(conversationId))
        // 未归类会话读回 null 而不是抛错。
        assertNull(ConversationOrganization.EMPTY.folderIdOf("unknown"))
        assertFalse(ConversationOrganization.EMPTY.isArchived("unknown"))
        assertEquals(emptyList<String>(), ConversationOrganization.EMPTY.tagNamesOf("unknown"))
    }

    private fun insertConversation(id: String): String {
        val dao = EtaDatabase.get(context).conversationDao()
        runBlocking {
            dao.insertConversations(
                listOf(
                    ConversationEntity(
                        id = id,
                        title = id,
                        thinkingEnabled = false,
                        createdAt = 1L,
                        updatedAt = 1L,
                    ),
                ),
            )
        }
        return id
    }
}
