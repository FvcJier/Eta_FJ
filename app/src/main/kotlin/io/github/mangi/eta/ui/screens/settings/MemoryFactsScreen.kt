package io.github.mangi.eta.ui.screens.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FactCheck
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.db.MemoryFactEntity
import io.github.mangi.eta.data.repository.MemoryFactCategory
import io.github.mangi.eta.data.repository.MemoryFactDraft
import io.github.mangi.eta.data.repository.MemoryFactRepository
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.Add
import top.yukonga.miuix.kmp.icon.glass.Delete
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 长期记忆事实页。
 *
 * 三块内容：提取开关与注入条数、待确认候选列表、按类别分组的已入库事实。
 * 搜索走 [MemoryFactRepository.search]，与运行时注入共用同一套 BM25 排序。
 */
@Composable
internal fun MemoryFactsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs.localAgentPreferences() }
    val scope = rememberCoroutineScope()
    // 回调里不能用 stringResource，也不能用 LocalContext.current 的 resources（配置变化后可能陈旧）；
    // 这两条文案在组合期取好，回调只读已解析的字符串。
    val emptyContentMessage = stringResource(R.string.v41_memory_empty_content)
    val purgedFormat = stringResource(R.string.v41_memory_purged)

    var pending by remember { mutableStateOf<List<MemoryFactEntity>>(emptyList()) }
    var stored by remember { mutableStateOf<List<MemoryFactEntity>>(emptyList()) }
    var searchResults by remember { mutableStateOf<List<MemoryFactEntity>?>(null) }
    var maxInject by remember { mutableIntStateOf(Prefs.memoryMaxInject()) }

    val searchState = remember { TextFieldState("") }
    var searchQuery by remember { mutableStateOf("") }
    LaunchedEffect(searchState) {
        snapshotFlow { searchState.text.toString() }.collect { searchQuery = it }
    }

    var editorDraft by remember { mutableStateOf<FactDraft?>(null) }
    var retainedDraft by remember { mutableStateOf<FactDraft?>(null) }
    var editorError by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<MemoryFactEntity?>(null) }
    var retainedDeleteTarget by remember { mutableStateOf<MemoryFactEntity?>(null) }

    suspend fun reload() {
        withContext(Dispatchers.IO) {
            pending = MemoryFactRepository.pending(context)
            stored = MemoryFactRepository.all(context)
        }
    }

    LaunchedEffect(Unit) { reload() }

    LaunchedEffect(searchQuery) {
        val query = searchQuery.trim()
        if (query.isEmpty()) {
            searchResults = null
            return@LaunchedEffect
        }
        searchResults = withContext(Dispatchers.IO) {
            MemoryFactRepository.search(query, limit = SEARCH_LIMIT, context = context)
        }
    }

    val maxInjectOptions = remember { listOf(0, 4, 8, 12, 16, 24, 32, 40) }
    val maxInjectIndex = remember(maxInject, maxInjectOptions) {
        maxInjectOptions.indexOf(maxInject).takeIf { it >= 0 } ?: maxInjectOptions.indexOf(12)
    }

    val categoryLabels = MemoryFactCategory.ALL.map { categoryLabel(it) }
    val activeDraft = editorDraft ?: retainedDraft

    ScaffoldPage(
        title = stringResource(R.string.v41_memory_facts_title),
        onBack = onBack,
        actions = {
            TopBarActionButton(
                icon = MiuixIcons.Glass.Add,
                contentDescription = stringResource(R.string.v41_memory_add),
                onClick = {
                    editorError = null
                    editorDraft = FactDraft()
                },
            )
        },
        overlay = {
            val overlayBackdrop = currentGlassOverlayBackdrop()
            GlassDialog(
                show = editorDraft != null,
                backdrop = overlayBackdrop,
                title = stringResource(
                    if (activeDraft?.originalId != null) {
                        R.string.v41_memory_edit_title
                    } else {
                        R.string.v41_memory_add_title
                    },
                ),
                onDismissRequest = { editorDraft = null },
                onDismissFinished = { if (editorDraft == null) retainedDraft = null },
            ) {
                if (activeDraft != null) {
                    Column(modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            GlassTextField(
                                state = activeDraft.content,
                                lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 6),
                                label = stringResource(R.string.v41_memory_field_content),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            GlassDropdownPreference(
                                title = stringResource(R.string.v41_memory_field_category),
                                items = categoryLabels,
                                selectedIndex = activeDraft.categoryIndex,
                                backdrop = overlayBackdrop,
                                onSelectedIndexChange = { index ->
                                    editorDraft = activeDraft.copy(categoryIndex = index)
                                },
                            )
                            GlassDropdownPreference(
                                title = stringResource(R.string.v41_memory_field_expires),
                                items = expiryLabels(),
                                selectedIndex = activeDraft.expiryIndex,
                                backdrop = overlayBackdrop,
                                onSelectedIndexChange = { index ->
                                    editorDraft = activeDraft.copy(expiryIndex = index)
                                },
                            )
                            Text(
                                text = stringResource(
                                    R.string.v41_memory_confidence_label,
                                    (activeDraft.confidence * 100).toInt(),
                                ),
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            editorError?.let { message ->
                                Text(
                                    text = message,
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = StatusError,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        DialogActions(
                            confirmText = stringResource(R.string.action_save),
                            onCancel = { editorDraft = null },
                            onConfirm = {
                                val content = activeDraft.content.text.toString().trim()
                                if (content.isEmpty()) {
                                    editorError = emptyContentMessage
                                    return@DialogActions
                                }
                                editorError = null
                                editorDraft = null
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val category = MemoryFactCategory.ALL.getOrElse(activeDraft.categoryIndex) {
                                                MemoryFactCategory.PREFERENCE
                                            }
                                            val expiresAt = ExpiryOption.entries
                                                .getOrElse(activeDraft.expiryIndex) { ExpiryOption.NEVER }
                                                .resolve(System.currentTimeMillis())
                                            val id = activeDraft.originalId
                                            if (id == null) {
                                                MemoryFactRepository.upsert(
                                                    MemoryFactDraft(
                                                        content = content,
                                                        category = category,
                                                        confidence = activeDraft.confidence,
                                                        expiresAt = expiresAt,
                                                        confirmed = true,
                                                    ),
                                                    context = context,
                                                )
                                            } else {
                                                MemoryFactRepository.edit(
                                                    id = id,
                                                    content = content,
                                                    category = category,
                                                    confidence = activeDraft.confidence,
                                                    expiresAt = expiresAt,
                                                    context = context,
                                                )
                                            }
                                        }
                                    }
                                    reload()
                                    Toast.makeText(
                                        context,
                                        if (result.isSuccess) {
                                            R.string.v41_memory_saved
                                        } else {
                                            R.string.v41_memory_save_failed
                                        },
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                        )
                    }
                }
            }

            GlassDialog(
                show = deleteTarget != null,
                backdrop = overlayBackdrop,
                title = stringResource(R.string.v41_memory_delete_title),
                summary = stringResource(R.string.v41_memory_delete_confirm),
                onDismissRequest = { deleteTarget = null },
                onDismissFinished = { if (deleteTarget == null) retainedDeleteTarget = null },
            ) {
                DialogActions(
                    confirmText = stringResource(R.string.action_delete),
                    destructive = true,
                    onCancel = { deleteTarget = null },
                    onConfirm = {
                        val target = deleteTarget
                        deleteTarget = null
                        if (target != null) {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    MemoryFactRepository.delete(target.id, context)
                                }
                                reload()
                            }
                        }
                    },
                )
            }
        },
    ) {
        item(key = "memory_settings") {
            SmallTitle(text = stringResource(R.string.v41_memory_settings_group))
            SettingsGroupCard {
                SwitchPref(
                    context = context,
                    prefs = prefs,
                    title = stringResource(R.string.v41_memory_extract_enabled),
                    summary = stringResource(R.string.v41_memory_extract_enabled_summary),
                    key = Prefs.Keys.AGENT_MEMORY_EXTRACT_ENABLED,
                    icon = Icons.Rounded.FactCheck,
                )
                SwitchPref(
                    context = context,
                    prefs = prefs,
                    title = stringResource(R.string.v41_memory_require_confirm),
                    summary = stringResource(R.string.v41_memory_require_confirm_summary),
                    key = Prefs.Keys.AGENT_MEMORY_REQUIRE_CONFIRM,
                    icon = Icons.Rounded.Memory,
                )
                GlassDropdownPreference(
                    title = stringResource(R.string.v41_memory_max_inject),
                    items = maxInjectOptions.map { it.toString() },
                    selectedIndex = maxInjectIndex,
                    backdrop = currentGlassOverlayBackdrop(),
                    startAction = { SettingsIcon(Icons.Rounded.Memory) },
                    onSelectedIndexChange = { index ->
                        val value = maxInjectOptions.getOrElse(index) { 12 }
                        maxInject = value
                        prefs?.edit()?.putInt(Prefs.Keys.AGENT_MEMORY_MAX_INJECT, value)?.apply()
                    },
                )
            }
            FooterHint(text = stringResource(R.string.v41_memory_note))
        }

        item(key = "memory_search") {
            SettingsGroupCard {
                Column(modifier = Modifier.padding(12.dp)) {
                    TextField(
                        state = searchState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        label = stringResource(R.string.v41_memory_search_placeholder),
                        useLabelAsPlaceholder = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        item(key = "memory_pending") {
            SmallTitle(text = stringResource(R.string.v41_memory_pending_title))
            SettingsGroupCard {
                if (pending.isEmpty()) {
                    ListEmptyState(
                        title = stringResource(R.string.v41_memory_pending_empty_title),
                        summary = stringResource(R.string.v41_memory_pending_empty_summary),
                        icon = Icons.Rounded.FactCheck,
                    )
                } else {
                    pending.forEach { fact ->
                        FactRow(
                            fact = fact,
                            onClick = {
                                editorError = null
                                editorDraft = FactDraft.of(fact)
                            },
                            trailing = {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(
                                        text = stringResource(R.string.v41_memory_confirm),
                                        onClick = {
                                            scope.launch {
                                                withContext(Dispatchers.IO) {
                                                    MemoryFactRepository.confirm(fact.id, context = context)
                                                }
                                                reload()
                                            }
                                        },
                                    )
                                    TextButton(
                                        text = stringResource(R.string.v41_memory_discard),
                                        onClick = {
                                            deleteTarget = fact
                                            retainedDeleteTarget = fact
                                        },
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }

        val results = searchResults
        if (results != null) {
            item(key = "memory_search_results") {
                SmallTitle(text = stringResource(R.string.v41_memory_count, results.size))
                SettingsGroupCard {
                    if (results.isEmpty()) {
                        ListEmptyState(
                            title = stringResource(R.string.v41_memory_search_empty_title),
                            summary = stringResource(R.string.v41_memory_search_empty_summary),
                            icon = Icons.Rounded.Search,
                        )
                    } else {
                        results.forEach { fact ->
                            FactRow(
                                fact = fact,
                                onClick = {
                                    editorError = null
                                    editorDraft = FactDraft.of(fact)
                                },
                                trailing = {
                                    TopBarActionButton(
                                        icon = MiuixIcons.Glass.Delete,
                                        contentDescription = stringResource(R.string.action_delete),
                                        onClick = {
                                            deleteTarget = fact
                                            retainedDeleteTarget = fact
                                        },
                                    )
                                },
                            )
                        }
                    }
                }
            }
        } else {
            MemoryFactCategory.ALL.forEach { category ->
                val group = stored.filter { MemoryFactCategory.fromWireValue(it.category) == category }
                if (group.isEmpty()) return@forEach
                item(key = "memory_stored_${category.wireValue}") {
                    SmallTitle(text = categoryLabel(category))
                    SettingsGroupCard {
                        group.forEach { fact ->
                            FactRow(
                                fact = fact,
                                onClick = {
                                    editorError = null
                                    editorDraft = FactDraft.of(fact)
                                },
                                trailing = {
                                    TopBarActionButton(
                                        icon = MiuixIcons.Glass.Delete,
                                        contentDescription = stringResource(R.string.action_delete),
                                        onClick = {
                                            deleteTarget = fact
                                            retainedDeleteTarget = fact
                                        },
                                    )
                                },
                            )
                        }
                    }
                }
            }
            if (stored.isEmpty()) {
                item(key = "memory_stored_empty") {
                    SmallTitle(text = stringResource(R.string.v41_memory_stored_title))
                    SettingsGroupCard {
                        ListEmptyState(
                            title = stringResource(R.string.v41_memory_stored_empty_title),
                            summary = stringResource(R.string.v41_memory_stored_empty_summary),
                            icon = Icons.Rounded.Memory,
                        )
                    }
                }
            }
        }

        item(key = "memory_purge") {
            SettingsGroupCard {
                BasicComponent(
                    title = stringResource(R.string.v41_memory_purge),
                    startAction = { SettingsIcon(Icons.Rounded.Delete) },
                    onClick = {
                        scope.launch {
                            val removed = withContext(Dispatchers.IO) {
                                MemoryFactRepository.purge(context = context)
                            }
                            reload()
                            Toast.makeText(
                                context,
                                purgedFormat.format(removed),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                )
            }
        }
    }
}

private const val SEARCH_LIMIT = 40

@Composable
private fun expiryLabels(): List<String> = ExpiryOption.entries.map { stringResource(it.labelRes) }

private class FactDraft(
    val content: TextFieldState = TextFieldState(""),
    val categoryIndex: Int = 0,
    val expiryIndex: Int = 0,
    val confidence: Float = 1f,
    val originalId: String? = null,
) {
    fun copy(categoryIndex: Int = this.categoryIndex, expiryIndex: Int = this.expiryIndex): FactDraft =
        FactDraft(content, categoryIndex, expiryIndex, confidence, originalId)

    companion object {
        fun of(fact: MemoryFactEntity): FactDraft = FactDraft(
            content = TextFieldState(fact.content),
            categoryIndex = MemoryFactCategory.ALL
                .indexOfFirst { it.wireValue == fact.category }
                .takeIf { it >= 0 } ?: 0,
            expiryIndex = ExpiryOption.entries.indexOfFirst { it.matches(fact.expiresAt) }
                .takeIf { it >= 0 } ?: 0,
            confidence = fact.confidence,
            originalId = fact.id,
        )
    }
}

private enum class ExpiryOption(val days: Int, val labelRes: Int) {
    NEVER(0, R.string.v41_memory_expires_never),
    WEEK(7, R.string.v41_memory_expires_7d),
    MONTH(30, R.string.v41_memory_expires_30d),
    QUARTER(90, R.string.v41_memory_expires_90d),
    YEAR(365, R.string.v41_memory_expires_1y);

    fun resolve(now: Long): Long =
        if (days == 0) 0L else now + days.toLong() * 24L * 60L * 60L * 1000L

    /** 允许 1 天的抖动：编辑时不必因为写库时间差几秒而落到"不过期"。 */
    fun matches(expiresAt: Long): Boolean {
        if (expiresAt == 0L) return days == 0
        if (days == 0) return false
        val window = days.toLong() * 24L * 60L * 60L * 1000L
        val remaining = expiresAt - System.currentTimeMillis()
        return remaining in (window / 2)..(window + DAY_MS)
    }

    private companion object {
        const val DAY_MS = 24L * 60L * 60L * 1000L
    }
}

@Composable
private fun categoryLabel(category: MemoryFactCategory): String = stringResource(
    when (category) {
        MemoryFactCategory.PREFERENCE -> R.string.v41_memory_category_preference
        MemoryFactCategory.PROJECT -> R.string.v41_memory_category_project
        MemoryFactCategory.TEMPORARY -> R.string.v41_memory_category_temporary
        MemoryFactCategory.ENTITY -> R.string.v41_memory_category_entity
        MemoryFactCategory.INSTRUCTION -> R.string.v41_memory_category_instruction
    },
)

@Composable
private fun FactRow(
    fact: MemoryFactEntity,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    BasicComponent(
        title = fact.content,
        summary = stringResource(
            R.string.v41_memory_confidence_label,
            (fact.confidence * 100).toInt(),
        ),
        onClick = onClick,
        endActions = { trailing() },
    )
}
