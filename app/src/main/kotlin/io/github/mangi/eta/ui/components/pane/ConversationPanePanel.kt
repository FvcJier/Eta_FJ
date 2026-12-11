package io.github.mangi.eta.ui.components.pane

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.db.ConversationFolderEntity
import io.github.mangi.eta.data.db.ConversationTagEntity
import io.github.mangi.eta.data.repository.ConversationOrganizePolicy
import io.github.mangi.eta.data.repository.ConversationOrganizeRepository
import io.github.mangi.eta.data.repository.ConversationOrganization
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.model.ConversationPaneUiState
import io.github.mangi.eta.ui.model.ConversationSummaryUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassPopup
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.glass.GlassTransformPopup
import top.yukonga.miuix.kmp.glass.glassPopupAnchor
import top.yukonga.miuix.kmp.glass.glassPopupAnchorContent
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.BookOutline
import top.yukonga.miuix.kmp.icon.glass.ChevronForward
import top.yukonga.miuix.kmp.icon.glass.ClockOutline
import top.yukonga.miuix.kmp.icon.glass.Contacts
import top.yukonga.miuix.kmp.icon.glass.Delete
import top.yukonga.miuix.kmp.icon.glass.Download
import top.yukonga.miuix.kmp.icon.glass.Edit
import top.yukonga.miuix.kmp.icon.glass.GridView
import top.yukonga.miuix.kmp.icon.glass.More
import top.yukonga.miuix.kmp.icon.glass.Pin
import top.yukonga.miuix.kmp.icon.glass.Processor
import top.yukonga.miuix.kmp.icon.glass.Search
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import io.github.mangi.eta.ui.components.CharacterAvatar
import io.github.mangi.eta.ui.components.TopLayer
import io.github.mangi.eta.ui.components.captureGlassBackdrop
import io.github.mangi.eta.ui.components.color
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.label
import io.github.mangi.eta.ui.components.rememberGlassBackdrop
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** 侧栏自持的组织投影：文件夹列表、标签列表与会话归属。 */
internal data class ConversationPaneOrganizeUiState(
    val folders: List<ConversationFolderEntity> = emptyList(),
    val tags: List<ConversationTagEntity> = emptyList(),
    val tagIdsByConversation: Map<String, Set<String>> = emptyMap(),
    val folderIdByConversation: Map<String, String?> = emptyMap(),
    val archivedConversationIds: Set<String> = emptySet(),
) {
    val archivedCount: Int get() = archivedConversationIds.size

    /** 没有任何文件夹时不拆「未归类」，保持既有 Pinned/Today/Dated 分组。 */
    val showFolderGrouping: Boolean get() = folders.isNotEmpty()

    fun isArchived(conversationId: String): Boolean = conversationId in archivedConversationIds

    fun folderIdOf(conversationId: String): String? = folderIdByConversation[conversationId]

    fun tagNamesOf(conversationId: String): List<String> {
        val ids = tagIdsByConversation[conversationId].orEmpty()
        if (ids.isEmpty()) return emptyList()
        return tags.asSequence().filter { it.id in ids }.map { it.name }.toList()
    }

    companion object {
        val EMPTY = ConversationPaneOrganizeUiState()

        fun from(organization: ConversationOrganization): ConversationPaneOrganizeUiState =
            ConversationPaneOrganizeUiState(
                folders = organization.folders,
                tags = organization.tags,
                tagIdsByConversation = organization.tagIdsByConversation,
                folderIdByConversation = organization.folderIdByConversation,
                archivedConversationIds = organization.archivedConversationIds,
            )
    }
}

@Stable
private class PaneBarInsets {
    var top by mutableStateOf(0.dp)
    var bottom by mutableStateOf(0.dp)
}

@Composable
internal fun ConversationPanePanel(
    state: ConversationPaneUiState,
    width: Dp,
    listState: LazyListState,
    isRevealed: Boolean,
    activeModelLabel: String?,
    hasPermissionAttention: Boolean,
    onSearchChange: (String) -> Unit,
    onNewConversation: () -> Unit,
    onConversationSelected: (ConversationSummaryUi) -> Unit,
    onConversationTogglePin: (ConversationSummaryUi) -> Unit,
    onConversationRename: (ConversationSummaryUi) -> Unit,
    onConversationExport: (ConversationSummaryUi) -> Unit,
    onConversationDelete: (ConversationSummaryUi) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenModelProviders: () -> Unit,
    onOpenTools: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenScheduledTasks: () -> Unit = {},
    onOpenCharacters: () -> Unit,
    onOpenPermissions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // state.conversations 已由 AgentAppState 按标题、预览与消息内容过滤。
    val query = state.searchQuery.trim()
    val isSearching = query.isNotBlank()
    // 组织数据由侧栏自持：会话归属与归档写库后必须立刻反映到分组，不能依赖外部刷新。
    val context = LocalContext.current
    val organizeScope = rememberCoroutineScope()
    var organizeState by remember { mutableStateOf(ConversationPaneOrganizeUiState.EMPTY) }
    val reloadOrganization: () -> Unit = {
        organizeScope.launch {
            organizeState = withContext(Dispatchers.IO) {
                ConversationPaneOrganizeUiState.from(
                    ConversationOrganizeRepository.organization(context),
                )
            }
        }
    }
    LaunchedEffect(isRevealed) { if (isRevealed) reloadOrganization() }
    LaunchedEffect(state.conversations.size) { if (isRevealed) reloadOrganization() }
    // 归档会话默认不进主列表；搜索时始终命中，可原地恢复。
    var showArchived by remember { mutableStateOf(false) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    var folderPickerOpen by remember { mutableStateOf(false) }
    var tagPickerOpen by remember { mutableStateOf(false) }
    var deleteConfirmOpen by remember { mutableStateOf(false) }
    val visibleConversations = remember(state.conversations, showArchived, isSearching, organizeState) {
        state.conversations.filter { conversation ->
            showArchived ||
                isSearching ||
                conversation.hitMessageId != null ||
                !organizeState.isArchived(conversation.id)
        }
    }
    val groups = remember(visibleConversations, organizeState, showArchived) {
        if (showArchived) {
            visibleConversations.groupBy { it.archivedDrawerSection() }
                .map { (section, items) -> ConversationDrawerGroup(section, items) }
        } else {
            visibleConversations.groupForDrawer(organizeState)
        }
    }
    val activeSelectedIds = remember(selectedIds, visibleConversations) {
        selectedIds.filterTo(linkedSetOf()) { id -> visibleConversations.any { it.id == id } }
    }
    val batchMoveToFolder: (List<String>, String?) -> Unit = { ids, folderId ->
        if (ids.isNotEmpty()) {
            organizeScope.launch {
                withContext(Dispatchers.IO) {
                    ConversationOrganizeRepository.moveConversationsToFolder(context, ids, folderId)
                }
                reloadOrganization()
            }
        }
    }
    val batchAddTag: (List<String>, String) -> Unit = { ids, tagName ->
        if (ids.isNotEmpty() && tagName.isNotBlank()) {
            organizeScope.launch {
                withContext(Dispatchers.IO) {
                    ConversationOrganizeRepository.addTagToConversations(context, ids, tagName)
                }
                reloadOrganization()
            }
        }
    }
    val batchSetArchived: (List<String>, Boolean) -> Unit = { ids, archived ->
        if (ids.isNotEmpty()) {
            organizeScope.launch {
                withContext(Dispatchers.IO) {
                    ConversationOrganizeRepository.setArchived(context, ids, archived)
                }
                reloadOrganization()
            }
        }
    }
    val batchDelete: (List<String>) -> Unit = { ids ->
        if (ids.isNotEmpty()) {
            organizeScope.launch {
                withContext(Dispatchers.IO) {
                    ConversationOrganizeRepository.deleteConversations(context, ids)
                }
                reloadOrganization()
            }
        }
    }
    LaunchedEffect(isRevealed) {
        if (!isRevealed) {
            selectionMode = false
            selectedIds = emptySet()
            folderPickerOpen = false
            tagPickerOpen = false
            deleteConfirmOpen = false
        }
    }
    val containerColor = conversationPaneContainerColor()
    val paneBackdrop = rememberGlassBackdrop(containerColor)
    val barInsets = remember { PaneBarInsets() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) keyboard?.hide()
    }
    val bodyCaptureModifier = if (isRevealed && paneBackdrop != null) {
        Modifier.captureGlassBackdrop(paneBackdrop)
    } else {
        Modifier
    }
    val listScrollModifier = Modifier
        .scrollEndHaptic()
        .overScrollVertical()
    val flingBehavior = androidx.compose.foundation.gestures.ScrollableDefaults.flingBehavior()

    Box(
        modifier = modifier
            .width(width)
            .fillMaxHeight()
            .background(containerColor),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // 测量顶栏与底栏真实高度（含安全区与 IME），同步给滚动画布的 contentPadding，
            // 使列表自然穿梭于顶底浮层之下并分别被各自 backdrop 采样，同时避免 Subcompose 重组开销。
            Layout(
                modifier = Modifier.fillMaxSize(),
                content = {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(containerColor)
                            .then(bodyCaptureModifier),
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .clipToBounds()
                                .windowInsetsPadding(
                                    WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
                                )
                                .then(listScrollModifier),
                            contentPadding = PaddingValues(
                                top = barInsets.top + 10.dp,
                                bottom = barInsets.bottom + 10.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(ConversationPanelMetrics.RowGap),
                            flingBehavior = flingBehavior,
                            overscrollEffect = null,
                        ) {
                            if (!isSearching) {
                                item(key = "pane_workbench") {
                                    PaneWorkbenchSection(
                                        activeModelLabel = activeModelLabel,
                                        onOpenModelProviders = onOpenModelProviders,
                                        onOpenCharacters = onOpenCharacters,
                                        onOpenTools = onOpenTools,
                                        onOpenSkills = onOpenSkills,
                                        onOpenScheduledTasks = onOpenScheduledTasks,
                                    )
                                }
                                item(key = "pane_organize_bar") {
                                    PaneOrganizeBar(
                                        showArchived = showArchived,
                                        selectionMode = selectionMode,
                                        archivedCount = organizeState.archivedCount,
                                        onToggleArchived = { showArchived = !showArchived },
                                        onToggleSelectionMode = {
                                            selectionMode = !selectionMode
                                            if (!selectionMode) selectedIds = emptySet()
                                        },
                                    )
                                }
                            }

                            if (visibleConversations.isEmpty()) {
                                item(key = "pane_empty_conversations") {
                                    if (state.conversations.isNotEmpty() && showArchived) {
                                        EmptyOrganizeHint()
                                    } else {
                                        EmptyConversations(isSearching = isSearching)
                                    }
                                }
                            } else {
                                groups.forEachIndexed { groupIndex, group ->
                                    item(key = "section-${group.section}") {
                                        ConversationSectionHeader(
                                            group = group,
                                            isFirstSection = groupIndex == 0,
                                            hasWorkbenchAbove = !isSearching,
                                        )
                                    }
                                    items(
                                        items = group.items,
                                        // 键必须含会话 ID 与命中消息 ID：同一会话多条搜索命中会展开成多行，
                                        // 只用命中 ID 或只用会话 ID 都会导致 LazyColumn 键冲突与重复渲染。
                                        key = { "chat:${it.id}:hit:${it.hitMessageId.orEmpty()}" },
                                    ) { conversation ->
                                        ConversationHistoryRow(
                                            conversation = conversation,
                                            selected = conversation.id == state.selectedConversationId,
                                            backdrop = paneBackdrop,
                                            selectionMode = selectionMode,
                                            isChecked = conversation.id in activeSelectedIds,
                                            isArchived = organizeState.isArchived(conversation.id),
                                            tagNames = organizeState.tagNamesOf(conversation.id),
                                            onClick = {
                                                if (selectionMode) {
                                                    selectedIds = if (conversation.id in activeSelectedIds) {
                                                        activeSelectedIds - conversation.id
                                                    } else {
                                                        activeSelectedIds + conversation.id
                                                    }
                                                } else {
                                                    onConversationSelected(conversation)
                                                }
                                            },
                                            onLongPress = {
                                                selectionMode = true
                                                selectedIds = activeSelectedIds + conversation.id
                                            },
                                            onTogglePin = { onConversationTogglePin(conversation) },
                                            onRename = { onConversationRename(conversation) },
                                            onExport = { onConversationExport(conversation) },
                                            onDelete = { onConversationDelete(conversation) },
                                            onArchive = {
                                                batchSetArchived(
                                                    listOf(conversation.id),
                                                    !organizeState.isArchived(conversation.id),
                                                )
                                            },
                                            onMoveToFolder = {
                                                selectedIds = setOf(conversation.id)
                                                folderPickerOpen = true
                                            },
                                            onAddTag = {
                                                selectedIds = setOf(conversation.id)
                                                tagPickerOpen = true
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    ConversationPaneTopBar(
                        containerColor = containerColor,
                        backdrop = paneBackdrop,
                        onNewConversation = onNewConversation,
                    )
                    ConversationPaneBottomDock(
                        query = state.searchQuery,
                        isRevealed = isRevealed,
                        hasPermissionAttention = hasPermissionAttention,
                        containerColor = containerColor,
                        backdrop = paneBackdrop,
                        onSearchChange = onSearchChange,
                        onOpenPermissions = onOpenPermissions,
                        onOpenSettings = onOpenSettings,
                    )
                },
            ) { measurables, constraints ->
                val looseConstraints = constraints.copy(minWidth = 0, minHeight = 0)
                val topBar = measurables[1].measure(looseConstraints)
                val bottomDock = measurables[2].measure(looseConstraints)
                val topDp = topBar.height.toDp()
                val bottomDp = bottomDock.height.toDp()
                if (barInsets.top != topDp) barInsets.top = topDp
                if (barInsets.bottom != bottomDp) barInsets.bottom = bottomDp
                val body = measurables[0].measure(constraints)
                layout(constraints.maxWidth, constraints.maxHeight) {
                    body.placeRelative(0, 0)
                    topBar.placeRelative(0, 0)
                    bottomDock.placeRelative(0, constraints.maxHeight - bottomDock.height)
                }
            }

            // 侧栏物理右侧细微收边，保证浅/深/纯黑模式下与右侧聊天舞台始终保持利落边界。
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(0.5.dp)
                    .background(conversationPaneEdgeBorderColor()),
            )

            if (selectionMode) {
                PaneBatchActionBar(
                    selectedCount = activeSelectedIds.size,
                    showingArchived = showArchived,
                    onMoveToFolder = { folderPickerOpen = true },
                    onAddTag = { tagPickerOpen = true },
                    onArchive = {
                        val ids = activeSelectedIds.toList()
                        if (ids.isEmpty()) return@PaneBatchActionBar
                        batchSetArchived(ids, !showArchived)
                        selectedIds = emptySet()
                    },
                    onDelete = { if (activeSelectedIds.isNotEmpty()) deleteConfirmOpen = true },
                    onDone = {
                        selectionMode = false
                        selectedIds = emptySet()
                    },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }

        PaneFolderPickerDialog(
            show = folderPickerOpen,
            folders = organizeState.folders,
            onDismiss = { folderPickerOpen = false },
            onPick = { folderId ->
                folderPickerOpen = false
                val ids = activeSelectedIds.toList()
                if (ids.isNotEmpty()) {
                    batchMoveToFolder(ids, folderId)
                    selectedIds = emptySet()
                }
            },
        )
        PaneTagPickerDialog(
            show = tagPickerOpen,
            tags = organizeState.tags,
            onDismiss = { tagPickerOpen = false },
            onConfirm = { name ->
                tagPickerOpen = false
                val ids = activeSelectedIds.toList()
                if (ids.isNotEmpty() && name.isNotBlank()) {
                    batchAddTag(ids, name)
                    selectedIds = emptySet()
                }
            },
        )
        PaneBatchDeleteDialog(
            show = deleteConfirmOpen,
            count = activeSelectedIds.size,
            onDismiss = { deleteConfirmOpen = false },
            onConfirm = {
                deleteConfirmOpen = false
                val ids = activeSelectedIds.toList()
                if (ids.isNotEmpty()) {
                    batchDelete(ids)
                    selectedIds = emptySet()
                    selectionMode = false
                }
            },
        )
    }
}

private data class WorkbenchEntry(
    val icon: ImageVector,
    val title: String,
    val trailingValue: String? = null,
    val onClick: () -> Unit,
)

@Composable
private fun PaneWorkbenchSection(
    activeModelLabel: String?,
    onOpenModelProviders: () -> Unit,
    onOpenCharacters: () -> Unit,
    onOpenTools: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenScheduledTasks: () -> Unit = {},
) {
    val modelSummary = activeModelLabel?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.conversation_model_unconfigured)
    val entries = listOf(
        WorkbenchEntry(
            icon = MiuixIcons.Glass.Processor,
            title = stringResource(R.string.conversation_dock_models),
            trailingValue = modelSummary,
            onClick = onOpenModelProviders,
        ),
        WorkbenchEntry(
            icon = MiuixIcons.Glass.Contacts,
            title = stringResource(R.string.conversation_dock_characters),
            onClick = onOpenCharacters,
        ),
        WorkbenchEntry(
            icon = MiuixIcons.Glass.GridView,
            title = stringResource(R.string.route_tools),
            onClick = onOpenTools,
        ),
        WorkbenchEntry(
            icon = MiuixIcons.Glass.BookOutline,
            title = stringResource(R.string.route_skills),
            onClick = onOpenSkills,
        ),
        WorkbenchEntry(
            icon = MiuixIcons.Glass.ClockOutline,
            title = stringResource(R.string.route_scheduled_tasks),
            onClick = onOpenScheduledTasks,
        ),
    )

    val cardColor = conversationPaneCardColor()
    val dividerIndent = ConversationPanelMetrics.WorkbenchRowHorizontalPadding +
        ConversationPanelMetrics.WorkbenchIconSize +
        ConversationPanelMetrics.WorkbenchIconGap

    val colors = MiuixTheme.colorScheme
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ConversationPanelMetrics.PaneHorizontalPadding),
        colors = CardDefaults.defaultColors(color = cardColor),
    ) {
        entries.forEachIndexed { index, entry ->
            WorkbenchRow(entry = entry)
            if (index < entries.lastIndex) {
                HorizontalDivider(
                    modifier = Modifier.padding(
                        start = dividerIndent,
                        end = ConversationPanelMetrics.WorkbenchRowHorizontalPadding,
                    ),
                    thickness = 0.5.dp,
                    color = colors.dividerLine.copy(alpha = 0.45f),
                )
            }
        }
    }
}

@Composable
private fun WorkbenchRow(entry: WorkbenchEntry) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = ConversationPanelMetrics.WorkbenchRowMinHeight)
            .clickable(role = Role.Button, onClick = entry.onClick)
            .padding(
                horizontal = ConversationPanelMetrics.WorkbenchRowHorizontalPadding,
                vertical = 11.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = entry.icon,
            contentDescription = null,
            modifier = Modifier.size(ConversationPanelMetrics.WorkbenchIconSize),
            tint = colors.onSurface.copy(alpha = 0.85f),
        )
        Spacer(Modifier.width(ConversationPanelMetrics.WorkbenchIconGap))
        Text(
            text = entry.title,
            style = MiuixTheme.textStyles.body1.copy(fontSize = 15.sp),
            color = colors.onSurface,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!entry.trailingValue.isNullOrEmpty()) {
            Text(
                text = entry.trailingValue,
                style = MiuixTheme.textStyles.footnote1,
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier
                    .widthIn(max = 136.dp)
                    .padding(start = 8.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = MiuixIcons.Glass.ChevronForward,
            contentDescription = null,
            modifier = Modifier
                .padding(start = 4.dp)
                .size(15.dp),
            tint = colors.onSurfaceVariantActions,
        )
    }
}

@Composable
private fun ConversationSectionHeader(
    group: ConversationDrawerGroup,
    isFirstSection: Boolean,
    hasWorkbenchAbove: Boolean,
) {
    val label = group.localizedLabel()
    val topPadding = when {
        isFirstSection && hasWorkbenchAbove -> ConversationPanelMetrics.FirstSectionTopPadding
        isFirstSection -> 8.dp
        else -> ConversationPanelMetrics.SectionTopPadding
    }
    val horizontalInset = ConversationPanelMetrics.PaneHorizontalPadding +
        ConversationPanelMetrics.RowHorizontalPadding

    Text(
        text = label,
        style = MiuixTheme.textStyles.footnote1,
        fontWeight = FontWeight.Medium,
        color = MiuixTheme.colorScheme.onBackgroundVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = horizontalInset,
                top = topPadding,
                end = horizontalInset,
                bottom = ConversationPanelMetrics.SectionBottomPadding,
            )
            .semantics { heading() },
    )
}

/**
 * 侧栏会话行。
 *
 * 多选态下点击即切换选中，不再触发打开；长按直接进入多选并选中当前行。
 * 归档徽标与标签名在标题行内以小字呈现，避免额外撑高行高。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationHistoryRow(
    conversation: ConversationSummaryUi,
    selected: Boolean,
    backdrop: Backdrop?,
    selectionMode: Boolean,
    isChecked: Boolean,
    isArchived: Boolean,
    tagNames: List<String>,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    onTogglePin: () -> Unit,
    onRename: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onArchive: () -> Unit,
    onMoveToFolder: () -> Unit,
    onAddTag: () -> Unit,
) {
    var showActionMenu by remember { mutableStateOf(false) }
    var rowBounds by remember { mutableStateOf(Rect.Zero) }
    val hapticFeedback = LocalHapticFeedback.current
    val moreAnchor = rememberGlassPopupAnchor()
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f

    val rowBackground = when {
        isChecked -> colors.primary.copy(alpha = if (isDark) 0.24f else 0.16f)
        selected -> colors.tertiaryContainer.copy(alpha = if (isDark) 0.72f else 0.90f)
        else -> Color.Transparent
    }
    val rowModifier = Modifier.squircleSurface(
        color = rowBackground,
        cornerRadius = ConversationPanelMetrics.RowCornerRadius,
    )

    val titleColor = colors.onSurface
    val summaryColor = colors.onSurfaceVariantSummary
    val accentColor = colors.primary
    val avatarBorderColor = if (isDark) {
        Color.White.copy(alpha = 0.14f)
    } else {
        Color.Black.copy(alpha = 0.08f)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ConversationPanelMetrics.PaneHorizontalPadding),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ConversationPanelMetrics.RowMinHeight)
                .onGloballyPositioned { rowBounds = it.boundsInWindow() }
                .then(rowModifier)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = {
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongPress()
                    },
                )
                .padding(
                    start = ConversationPanelMetrics.RowHorizontalPadding,
                    end = if (selected && !selectionMode) 8.dp else ConversationPanelMetrics.RowHorizontalPadding,
                    top = ConversationPanelMetrics.RowVerticalPadding,
                    bottom = ConversationPanelMetrics.RowVerticalPadding,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectionMode) {
                Box(
                    modifier = Modifier
                        .padding(end = 10.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(if (isChecked) accentColor else Color.Transparent)
                        .border(
                            width = 1.5.dp,
                            color = if (isChecked) accentColor else summaryColor.copy(alpha = 0.55f),
                            shape = CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isChecked) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(12.dp),
                            tint = Color.White,
                        )
                    }
                }
            } else if (conversation.characterName != null) {
                CharacterAvatar(
                    name = conversation.characterName,
                    avatarPath = conversation.characterAvatarPath,
                    size = ConversationPanelMetrics.CharacterAvatarSize,
                    shape = CircleShape,
                    borderWidth = 0.5.dp,
                    borderColor = avatarBorderColor,
                )
                Spacer(Modifier.width(ConversationPanelMetrics.CharacterAvatarGap))
            }

            Column(modifier = Modifier.weight(1f)) {
                val title = conversation.title.ifBlank { conversation.preview }
                Text(
                    text = title,
                    color = titleColor,
                    style = MiuixTheme.textStyles.body1.copy(fontSize = 15.sp),
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // 标题与角色名相同（如尚未发起首轮对话的角色会话）时不再重复第二行。
                (if (conversation.hitMessageId != null) conversation.preview else conversation.characterName?.takeIf { it != title })?.let { name ->
                    Text(
                        text = name,
                        style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                        color = summaryColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                val badgeText = buildString {
                    if (isArchived) {
                        append(stringResource(R.string.v41_organize_section_archived))
                    }
                    if (tagNames.isNotEmpty()) {
                        if (isNotEmpty()) append(" · ")
                        append(tagNames.joinToString(" · "))
                    }
                }
                if (badgeText.isNotEmpty()) {
                    Text(
                        text = badgeText,
                        style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.sp),
                        color = summaryColor.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                conversation.runStatus?.let { status ->
                    Text(
                        text = status,
                        style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                        color = accentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }

            if (conversation.isActiveRun) {
                Box(
                    modifier = Modifier
                        .padding(start = ConversationPanelMetrics.ActiveDotGap)
                        .size(ConversationPanelMetrics.ActiveDotSize)
                        .clip(CircleShape)
                        .background(accentColor),
                )
            } else if (conversation.isPinned) {
                Icon(
                    imageVector = MiuixIcons.Glass.Pin,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(start = 6.dp)
                        .size(16.dp),
                    tint = summaryColor.copy(alpha = 0.72f),
                )
            }

            if (selected && !selectionMode) {
                val moreLabel = stringResource(R.string.action_more)
                Box(
                    modifier = Modifier
                        .padding(start = 4.dp)
                        .glassPopupAnchor(
                            anchor = moreAnchor,
                            cornerRadius = 14.dp,
                        )
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = moreLabel,
                        ) {
                            showActionMenu = true
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = MiuixIcons.Glass.More,
                        contentDescription = moreLabel,
                        modifier = Modifier
                            .size(20.dp)
                            .glassPopupAnchorContent(moreAnchor),
                        tint = summaryColor,
                    )
                }
            }
        }

        // 将选中指示条放在左内边距留白区，普通与角色会话共用同一套选中反馈语言与左对齐节奏。
        if (selected && !selectionMode) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 5.5.dp)
                    .width(2.5.dp)
                    .height(16.dp)
                    .clip(CircleShape)
                    .background(accentColor),
            )
        }

        val pinText = stringResource(
            if (conversation.isPinned) {
                R.string.action_unpin_conversation
            } else {
                R.string.action_pin_conversation
            },
        )
        val renameText = stringResource(R.string.action_rename)
        val exportText = stringResource(R.string.action_export)
        val deleteText = stringResource(R.string.action_delete)
        val archiveText = stringResource(
            if (isArchived) R.string.v41_organize_action_unarchive else R.string.v41_organize_action_archive,
        )
        val moveText = stringResource(R.string.v41_organize_action_move)
        val tagText = stringResource(R.string.v41_organize_action_tag)
        val overlayBackdrop = currentGlassOverlayBackdrop() ?: backdrop
        val menuContent: @Composable ColumnScope.() -> Unit = {
            GlassPopupItem(
                text = pinText,
                icon = MiuixIcons.Glass.Pin,
                onClick = {
                    showActionMenu = false
                    onTogglePin()
                },
            )
            GlassPopupItem(
                text = renameText,
                icon = MiuixIcons.Glass.Edit,
                onClick = {
                    showActionMenu = false
                    onRename()
                },
            )
            GlassPopupItem(
                text = exportText,
                icon = MiuixIcons.Glass.Download,
                onClick = {
                    showActionMenu = false
                    onExport()
                },
            )
            GlassPopupItem(
                text = moveText,
                icon = MiuixIcons.Glass.GridView,
                onClick = {
                    showActionMenu = false
                    onMoveToFolder()
                },
            )
            GlassPopupItem(
                text = tagText,
                icon = MiuixIcons.Glass.BookOutline,
                onClick = {
                    showActionMenu = false
                    onAddTag()
                },
            )
            GlassPopupItem(
                text = archiveText,
                icon = MiuixIcons.Glass.ClockOutline,
                onClick = {
                    showActionMenu = false
                    onArchive()
                },
            )
            HorizontalDivider(
                modifier = Modifier.padding(
                    horizontal = GlassPopupDefaults.DividerPaddingHorizontal,
                    vertical = GlassPopupDefaults.DividerPaddingVertical,
                ),
                thickness = GlassPopupDefaults.DividerThickness,
            )
            GlassPopupItem(
                text = deleteText,
                icon = MiuixIcons.Glass.Delete,
                contentColor = MiuixTheme.colorScheme.error,
                onClick = {
                    showActionMenu = false
                    onDelete()
                },
            )
        }
        TopLayer {
            if (selected && !selectionMode) {
                GlassTransformPopup(
                    show = showActionMenu,
                    onDismissRequest = { showActionMenu = false },
                    anchor = moreAnchor,
                    backdrop = overlayBackdrop,
                    anchorContent = {
                        Icon(
                            imageVector = MiuixIcons.Glass.More,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = summaryColor,
                        )
                    },
                    content = menuContent,
                )
            } else {
                GlassPopup(
                    show = showActionMenu,
                    onDismissRequest = { showActionMenu = false },
                    anchorBounds = rowBounds,
                    backdrop = overlayBackdrop,
                    content = menuContent,
                )
            }
        }
    }
}

@Composable
private fun EmptyConversations(isSearching: Boolean) {
    val primaryTextColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val badgeBg = conversationPaneCardColor()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = ConversationPanelMetrics.PaneHorizontalPadding + 12.dp,
                vertical = ConversationPanelMetrics.EmptyVerticalPadding,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .squircleSurface(color = badgeBg, cornerRadius = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isSearching) MiuixIcons.Glass.Search else ConversationPaneIcons.BrandEta,
                contentDescription = null,
                modifier = Modifier.size(if (isSearching) 24.dp else 20.dp),
                tint = primaryTextColor.copy(alpha = 0.72f),
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(
                if (isSearching) R.string.conversation_no_results else R.string.conversation_empty,
            ),
            color = primaryTextColor,
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
        if (!isSearching) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.conversation_empty_hint),
                color = primaryTextColor.copy(alpha = 0.75f),
                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 归档视图下没有任何归档会话时的提示。 */
@Composable
private fun EmptyOrganizeHint() {
    val primaryTextColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = ConversationPanelMetrics.PaneHorizontalPadding + 12.dp,
                vertical = ConversationPanelMetrics.EmptyVerticalPadding,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.v41_organize_archived_empty),
            color = primaryTextColor,
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
    }
}

/** 归档视图开关与多选入口；工作台下方的一行轻量 chip。 */
@Composable
private fun PaneOrganizeBar(
    showArchived: Boolean,
    selectionMode: Boolean,
    archivedCount: Int,
    onToggleArchived: () -> Unit,
    onToggleSelectionMode: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = ConversationPanelMetrics.PaneHorizontalPadding,
                vertical = 10.dp,
            ),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PaneOrganizeChip(
            text = stringResource(
                if (showArchived) R.string.v41_organize_view_main else R.string.v41_organize_view_archived,
            ),
            trailing = if (!showArchived && archivedCount > 0) archivedCount.toString() else null,
            active = showArchived,
            onClick = onToggleArchived,
        )
        PaneOrganizeChip(
            text = stringResource(
                if (selectionMode) R.string.v41_organize_batch_exit else R.string.v41_organize_batch_select,
            ),
            trailing = null,
            active = selectionMode,
            onClick = onToggleSelectionMode,
        )
        Spacer(Modifier.weight(1f))
        if (selectionMode) {
            Text(
                text = stringResource(R.string.v41_organize_batch_done),
                style = MiuixTheme.textStyles.footnote1,
                color = colors.primary,
                modifier = Modifier.clickable(role = Role.Button, onClick = onToggleSelectionMode),
            )
        }
    }
}

@Composable
private fun PaneOrganizeChip(
    text: String,
    trailing: String?,
    active: Boolean,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(
                if (active) colors.primary.copy(alpha = 0.16f) else conversationPaneCardColor(),
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1,
            color = if (active) colors.primary else colors.onSurfaceVariantSummary,
            maxLines = 1,
        )
        if (!trailing.isNullOrEmpty()) {
            Spacer(Modifier.width(4.dp))
            Text(
                text = trailing,
                style = MiuixTheme.textStyles.footnote1,
                color = colors.onSurfaceVariantSummary.copy(alpha = 0.72f),
                maxLines = 1,
            )
        }
    }
}

/** 多选态底部批量操作条。 */
@Composable
private fun PaneBatchActionBar(
    selectedCount: Int,
    showingArchived: Boolean,
    onMoveToFolder: () -> Unit,
    onAddTag: () -> Unit,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val enabled = selectedCount > 0
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = ConversationPanelMetrics.PaneHorizontalPadding)
            .padding(bottom = ConversationPanelMetrics.BottomDockHeight + 24.dp)
            .clip(CircleShape)
            .background(colors.surfaceContainerHigh),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(
                text = stringResource(R.string.v41_organize_batch_selected, selectedCount),
                style = MiuixTheme.textStyles.footnote1,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PaneBatchAction(
                    text = stringResource(R.string.v41_organize_batch_move),
                    enabled = enabled,
                    onClick = onMoveToFolder,
                )
                PaneBatchAction(
                    text = stringResource(R.string.v41_organize_batch_tag),
                    enabled = enabled,
                    onClick = onAddTag,
                )
                PaneBatchAction(
                    text = stringResource(
                        if (showingArchived) R.string.v41_organize_batch_unarchive else R.string.v41_organize_batch_archive,
                    ),
                    enabled = enabled,
                    onClick = onArchive,
                )
                PaneBatchAction(
                    text = stringResource(R.string.v41_organize_batch_delete),
                    enabled = enabled,
                    destructive = true,
                    onClick = onDelete,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.v41_organize_batch_done),
                style = MiuixTheme.textStyles.footnote1,
                color = colors.primary,
                modifier = Modifier
                    .align(Alignment.End)
                    .clickable(role = Role.Button, onClick = onDone),
            )
        }
    }
}

@Composable
private fun PaneBatchAction(
    text: String,
    enabled: Boolean,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val tint = when {
        !enabled -> colors.onSurfaceVariantSummary.copy(alpha = 0.4f)
        destructive -> colors.error
        else -> colors.onSurface
    }
    Text(
        text = text,
        style = MiuixTheme.textStyles.body2,
        color = tint,
        maxLines = 1,
        modifier = Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    )
}

@Composable
private fun PaneFolderPickerDialog(
    show: Boolean,
    folders: List<ConversationFolderEntity>,
    onDismiss: () -> Unit,
    onPick: (String?) -> Unit,
) {
    GlassDialog(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        title = stringResource(R.string.v41_organize_pick_folder),
        onDismissRequest = onDismiss,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            PanePickerRow(
                text = stringResource(R.string.v41_organize_section_uncategorized),
                onClick = { onPick(null) },
            )
            folders.forEach { folder ->
                PanePickerRow(text = folder.name, onClick = { onPick(folder.id) })
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.action_cancel),
                style = MiuixTheme.textStyles.body1,
                color = MiuixTheme.colorScheme.primary,
                modifier = Modifier
                    .align(Alignment.End)
                    .clickable(role = Role.Button, onClick = onDismiss),
            )
        }
    }
}

@Composable
private fun PaneTagPickerDialog(
    show: Boolean,
    tags: List<ConversationTagEntity>,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val nameState = remember(show) { TextFieldState("") }
    var name by remember(show) { mutableStateOf("") }
    LaunchedEffect(nameState, show) {
        snapshotFlow { nameState.text.toString() }.collect { text -> name = text }
    }
    val suggestions = remember(name, tags) {
        ConversationOrganizePolicy.suggestTags(name, tags.map { it.name })
    }
    GlassDialog(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        title = stringResource(R.string.v41_organize_pick_tag),
        onDismissRequest = onDismiss,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            GlassTextField(
                state = nameState,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = stringResource(R.string.v41_organize_tag_hint),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            if (suggestions.isEmpty()) {
                Text(
                    text = stringResource(R.string.v41_organize_no_suggestions),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            } else {
                suggestions.forEach { suggestion ->
                    PanePickerRow(
                        text = suggestion,
                        onClick = { onConfirm(suggestion) },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            DialogActions(
                confirmText = stringResource(R.string.action_save),
                onCancel = onDismiss,
                confirmEnabled = name.isNotBlank(),
                onConfirm = { onConfirm(ConversationOrganizePolicy.normalizeTagName(name)) },
            )
        }
    }
}

@Composable
private fun PaneBatchDeleteDialog(
    show: Boolean,
    count: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    GlassDialog(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        title = stringResource(R.string.v41_organize_batch_delete_title),
        summary = stringResource(R.string.v41_organize_batch_delete_summary, count),
        onDismissRequest = onDismiss,
    ) {
        DialogActions(
            confirmText = stringResource(R.string.action_delete),
            destructive = true,
            onCancel = onDismiss,
            onConfirm = onConfirm,
        )
    }
}

@Composable
private fun PanePickerRow(text: String, onClick: () -> Unit) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.body1,
        color = MiuixTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp),
    )
}

private data class ConversationDrawerGroup(
    val section: ConversationDrawerSection,
    val items: List<ConversationSummaryUi>,
)

/**
 * 侧栏分组：置顶 → 文件夹（按 sortOrder）→ 未归类的时间分组。
 *
 * 归档视图只保留时间分组，避免归档列表又被文件夹二次拆分。文件夹分组必须显式排序，
 * 否则 groupBy 的首次出现顺序会随会话更新时间漂移。
 */
private sealed interface ConversationDrawerSection {
    data object Pinned : ConversationDrawerSection
    data class Folder(val folderId: String, val name: String, val sortOrder: Int) : ConversationDrawerSection
    data object Uncategorized : ConversationDrawerSection
    data object Today : ConversationDrawerSection
    data class Dated(val label: String) : ConversationDrawerSection
}

@Composable
private fun ConversationDrawerGroup.localizedLabel(): String = when (val value = section) {
    ConversationDrawerSection.Pinned -> stringResource(R.string.conversation_section_pinned)
    is ConversationDrawerSection.Folder -> value.name
    ConversationDrawerSection.Uncategorized -> stringResource(R.string.v41_organize_section_uncategorized)
    ConversationDrawerSection.Today -> stringResource(R.string.conversation_section_today)
    is ConversationDrawerSection.Dated -> value.label
}

private fun List<ConversationSummaryUi>.groupForDrawer(
    organizeState: ConversationPaneOrganizeUiState,
): List<ConversationDrawerGroup> {
    if (isEmpty()) return emptyList()
    val foldersById = organizeState.folders.associateBy { it.id }
    return groupBy { it.drawerSection(organizeState, foldersById) }
        .map { (section, items) -> ConversationDrawerGroup(section, items) }
        .sortedWith(
            compareBy<ConversationDrawerGroup> { group ->
                when (val section = group.section) {
                    ConversationDrawerSection.Pinned -> 0
                    is ConversationDrawerSection.Folder -> 1_000 + section.sortOrder
                    ConversationDrawerSection.Uncategorized -> 2_000
                    ConversationDrawerSection.Today -> 3_000
                    is ConversationDrawerSection.Dated -> 4_000
                }
            }.thenBy { group ->
                // 同一分组键必须稳定排序，否则 LazyColumn 的 item 顺序随数据到达顺序抖动。
                group.items.minOfOrNull { it.id }.orEmpty()
            },
        )
}

private fun ConversationSummaryUi.drawerSection(
    organizeState: ConversationPaneOrganizeUiState,
    foldersById: Map<String, ConversationFolderEntity>,
): ConversationDrawerSection = when {
    isPinned -> ConversationDrawerSection.Pinned
    // 没有任何文件夹时保持既有 Pinned/Today/Dated 分组，不额外插入「未归类」空段。
    organizeState.showFolderGrouping -> {
        val folder = organizeState.folderIdOf(id)?.let(foldersById::get)
        if (folder != null) {
            ConversationDrawerSection.Folder(folder.id, folder.name, folder.sortOrder)
        } else {
            // 归属指向已删除的文件夹时按未归类处理。
            ConversationDrawerSection.Uncategorized
        }
    }
    isActiveRun || isUpdatedToday(updatedAtMillis) -> ConversationDrawerSection.Today
    else -> ConversationDrawerSection.Dated(timeLabel)
}

/** 归档视图下的分组只看时间，不看文件夹归属。 */
private fun ConversationSummaryUi.archivedDrawerSection(): ConversationDrawerSection = when {
    isActiveRun || isUpdatedToday(updatedAtMillis) -> ConversationDrawerSection.Today
    else -> ConversationDrawerSection.Dated(timeLabel)
}

private fun isUpdatedToday(timestampMillis: Long): Boolean {
    if (timestampMillis <= 0L) return true
    val now = java.util.Calendar.getInstance()
    val target = java.util.Calendar.getInstance().apply { timeInMillis = timestampMillis }
    return now.get(java.util.Calendar.ERA) == target.get(java.util.Calendar.ERA) &&
        now.get(java.util.Calendar.YEAR) == target.get(java.util.Calendar.YEAR) &&
        now.get(java.util.Calendar.DAY_OF_YEAR) == target.get(java.util.Calendar.DAY_OF_YEAR)
}
