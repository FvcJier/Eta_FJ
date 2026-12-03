package io.github.mangi.eta.data.repository

import android.content.Context
import androidx.room.withTransaction
import io.github.mangi.eta.data.db.ConversationDao
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.openTextStream
import java.io.Reader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException

internal data class MessageSearchHit(val messageId: String, val excerpt: String)

internal fun String.searchExcerpt(query: String): String? {
    val match = indexOf(query, ignoreCase = true)
    if (match < 0) return null
    val start = (match - 18).coerceAtLeast(0)
    val end = (match.toLong() + query.length.coerceAtMost(64) + 36).coerceAtMost(length.toLong()).toInt()
    return (if (start > 0) "…" else "") + substring(start, end).replace('\n', ' ').replace('\r', ' ')
}

internal object ConversationSearchRepository {
    suspend fun search(
        context: Context,
        query: String,
        noticeLabels: Map<String, String>,
    ): Map<String, List<MessageSearchHit>> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyMap()
        val database = EtaDatabase.get(context.applicationContext)
        database.withTransaction { searchMessages(database.conversationDao(), query, noticeLabels) }
    }

    private suspend fun searchMessages(
        dao: ConversationDao,
        query: String,
        noticeLabels: Map<String, String>,
    ): Map<String, List<MessageSearchHit>> {
        val matches = mutableMapOf<String, MutableList<MessageSearchHit>>()
        val cancellation = currentCoroutineContext()
        dao.messageSearchCursor().use { cursor ->
            while (cursor.moveToNext()) {
                cancellation.ensureActive()
                val id = cursor.getString(0)
                val type = cursor.getString(2)
                val content = if (type in textMessageTypes) {
                    dao.openTextStream("conversation_messages", id, "content", cursor.getString(3))
                        .reader(Charsets.UTF_8).use { it.findExcerpt(query, cancellation::ensureActive) }
                } else null
                val excerpt = content ?: when (type) {
                    "tool" -> (4..6).firstNotNullOfOrNull { cursor.getString(it)?.searchExcerpt(query) }
                    "system_notice" -> noticeLabels[cursor.getString(3)] ?: cursor.getString(6)?.searchExcerpt(query)
                    "tool_summary" -> toolExcerpt(cursor.getString(7), query)
                    else -> null
                }
                if (excerpt != null) matches.getOrPut(cursor.getString(1)) { mutableListOf() }
                    .add(MessageSearchHit(id, excerpt))
            }
        }
        return matches
    }

    private fun toolExcerpt(stored: String, query: String): String? {
        val names = try { JSONArray(stored) } catch (_: JSONException) { return null }
        return (0 until names.length()).firstNotNullOfOrNull { names.optString(it).searchExcerpt(query) }
    }

    private fun Reader.findExcerpt(query: String, checkCancelled: () -> Unit): String? {
        val buffer = CharArray(DEFAULT_BUFFER_SIZE)
        var overlap = ""
        while (true) {
            checkCancelled()
            val count = read(buffer)
            if (count < 0) return null
            val candidate = overlap + String(buffer, 0, count)
            candidate.searchExcerpt(query)?.let { return it }
            overlap = candidate.takeLast(query.length - 1)
        }
    }

    private val textMessageTypes = setOf("user", "assistant", "thinking", "tool")
}
