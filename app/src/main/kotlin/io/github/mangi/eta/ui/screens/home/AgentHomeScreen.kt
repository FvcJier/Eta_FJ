package io.github.mangi.eta.ui.screens.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import io.github.mangi.eta.data.model.ChatWallpaperStyle
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.chat.ChatWallpaper
import io.github.mangi.eta.ui.components.chat.LocalChatCardOpacity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.ui.components.chat.AgentChatBody
import io.github.mangi.eta.ui.components.chat.AgentConversationLoadState
import io.github.mangi.eta.ui.components.LocalRoleplayChat
import io.github.mangi.eta.ui.components.LocalAgentBrowserSession
import io.github.mangi.eta.agent.browser.BrowserSessionRegistry
import io.github.mangi.eta.ui.components.chat.chatConversationCompositionKey
import io.github.mangi.eta.ui.model.AgentChatHomeUiState
import io.github.mangi.eta.ui.model.ConversationHistoryLoadState
import io.github.mangi.eta.ui.model.AgentHomeAction
import io.github.mangi.eta.ui.model.AgentModelPickerUiState
import io.github.mangi.eta.ui.model.roleplayChatUi

/**
 * AgentChatHome：首屏为聊天主舞台。
 *
 * 顶部入口统一由 [io.github.mangi.eta.ui.app.AgentAppShell] 提供，
 * 本 Screen 只负责消息流、Run trace、工具摘要和底部输入框。
 */
@Composable
internal fun AgentHomeScreen(
    state: AgentChatHomeUiState,
    modelPickerState: AgentModelPickerUiState,
    conversationKey: String?,
    searchMessageId: String? = null,
    onSearchJumpFinished: () -> Unit = {},
    // v4.1 引用回复、多选与搜索高亮；不传时行为与 v4.0.1 一致。
    highlightQuery: String? = null,
    selectionMode: Boolean = false,
    selectedMessageIds: Set<String> = emptySet(),
    onQuoteMessage: (String) -> Unit = {},
    canSelectMessages: Boolean = false,
    onExitMessageSelection: () -> Unit = {},
    onJumpToMessage: (String) -> Unit = {},
    onAction: (AgentHomeAction) -> Unit,
    isLoadingConversation: Boolean = false,
    conversationLoadFailed: Boolean = false,
    historyLoadState: ConversationHistoryLoadState = ConversationHistoryLoadState.Idle,
    isDrawerOpen: Boolean = false,
    isBranching: Boolean = false,
    topInset: Dp = 0.dp,
    emptyContent: (@Composable (Modifier) -> Unit)? = null,
    inputPlaceholderOverride: String? = null,
    modifier: Modifier = Modifier,
) {
    BackHandler(enabled = selectionMode && !isDrawerOpen, onBack = onExitMessageSelection)
    // key 内保持完整分支，避免提前返回遗留无法转换为 DEX 的编译器标记。
    key(chatConversationCompositionKey(conversationKey)) {
        if (!state.isConversationLoaded) {
            AgentConversationLoadState(
                isLoading = isLoadingConversation,
                failed = conversationLoadFailed,
                onRetry = { onAction(AgentHomeAction.RetryConversationLoad) },
                modifier = modifier,
            )
        } else {
            val browser = remember(conversationKey) {
                BrowserSessionRegistry.get(conversationKey ?: BrowserSessionRegistry.MANUAL_SESSION_KEY)
            }
            val appearance = LocalAppearanceSettings.current
            val wallpaperEnabled = appearance.chatWallpaperStyle != ChatWallpaperStyle.NONE
            Box(modifier) {
                if (wallpaperEnabled) ChatWallpaper(appearance, Modifier.matchParentSize())
                CompositionLocalProvider(
                    LocalChatCardOpacity provides appearance.chatCardOpacity.takeIf { wallpaperEnabled }?.div(100f),
                    LocalRoleplayChat provides state.roleplayChatUi(),
                    LocalAgentBrowserSession provides browser,
                ) {
                    AgentChatBody(
                        messages = state.messages,
                        modelPickerState = modelPickerState,
                        topInset = topInset,
                        isCompacting = state.isCompacting,
                        isBranching = isBranching,
                        input = state.input,
                        isStreaming = state.isStreaming,
                        reasoningEffort = state.reasoningEffort,
                        availableReasoningEfforts = state.availableReasoningEfforts,
                        pendingImages = state.pendingImages,
                        pendingFileReferences = state.pendingFileReferences,
                        queuedMessages = state.queuedMessages,
                        inputSyncVersion = state.inputSyncVersion,
                        focusInputOnSync = state.focusInputOnSync,
                        messageEdit = state.messageEdit,
                        onReasoningEffortChange = { onAction(AgentHomeAction.ReasoningEffortChanged(it)) },
                        onCompactContext = { onAction(AgentHomeAction.CompactContext) },
                        canCompactContext = state.canCompactContext,
                        onModelSelected = { onAction(AgentHomeAction.ModelSelected(it)) },
                        onSubmit = { text -> onAction(AgentHomeAction.SubmitMessage(text)) },
                        onInterruptAndSubmit = { text -> onAction(AgentHomeAction.InterruptAndSubmitMessage(text)) },
                        onSteerQueuedMessage = { id -> onAction(AgentHomeAction.SteerQueuedMessage(id)) },
                        onRecallQueuedMessage = { id, draft -> onAction(AgentHomeAction.RecallQueuedMessage(id, draft)) },
                        onRemoveQueuedMessage = { id -> onAction(AgentHomeAction.RemoveQueuedMessage(id)) },
                        onStop = { onAction(AgentHomeAction.StopRun) },
                        onAttachImage = { uri -> onAction(AgentHomeAction.ImageAttached(uri)) },
                        onGeneratedImageAction = { action -> onAction(AgentHomeAction.SubmitImageGeneration(action)) },
                        onMoveImage = { id, target -> onAction(AgentHomeAction.MoveImage(id, target)) },
                        onRemoveImage = { id -> onAction(AgentHomeAction.RemoveImage(id)) },
                        onAttachFiles = { uris -> onAction(AgentHomeAction.FilesAttached(uris)) },
                        onAttachFolder = { uri -> onAction(AgentHomeAction.FolderAttached(uri)) },
                        onAttachFilePath = { path -> onAction(AgentHomeAction.FilePathAttached(path)) },
                        onRemoveFileReference = { id -> onAction(AgentHomeAction.RemoveFileReference(id)) },
                        onEditMessage = { id -> onAction(AgentHomeAction.EditMessage(id)) },
                        onCancelMessageEdit = { onAction(AgentHomeAction.CancelMessageEdit) },
                        onDeleteMessage = { id -> onAction(AgentHomeAction.DeleteMessage(id)) },
                        onRegenerateMessage = { id -> onAction(AgentHomeAction.RegenerateMessage(id)) },
                        onRegenerateWithModel = { id -> onAction(AgentHomeAction.RegenerateWithModel(id)) },
                        onBranchMessage = { id ->
                            conversationKey?.let { onAction(AgentHomeAction.BranchConversation(it, id)) }
                        },
                        onSelectReplyCandidate = { id, index -> onAction(AgentHomeAction.SelectReplyCandidate(id, index)) },
                        onSuggestionClick = { prompt ->
                            onAction(AgentHomeAction.SubmitMessage(prompt))
                        },
                        onRunTraceClick = { onAction(AgentHomeAction.ExpandRunTrace) },
                        onOpenBrowser = { onAction(AgentHomeAction.OpenBrowser) },
                        searchMessageId = searchMessageId,
                        onSearchJumpFinished = onSearchJumpFinished,
                        highlightQuery = highlightQuery,
                        selectionMode = selectionMode,
                        selectedMessageIds = selectedMessageIds,
                        onQuoteMessage = onQuoteMessage,
                        onToggleMessageSelected = if (canSelectMessages) {
                            { id -> onAction(AgentHomeAction.ToggleMessageSelected(id)) }
                        } else null,
                        onExitMessageSelection = onExitMessageSelection,
                        onDeleteSelectedMessages = { ids -> onAction(AgentHomeAction.DeleteSelectedMessages(ids)) },
                        onJumpToMessage = onJumpToMessage,
                        hasEarlierMessages = state.hasEarlierMessages,
                        messageStartIndex = state.messageStartIndex,
                        historyLoadState = historyLoadState,
                        onLoadEarlierMessages = { onAction(AgentHomeAction.LoadEarlierMessages) },
                        onHistoryViewportChanged = { onAction(AgentHomeAction.HistoryViewportChanged(it)) },
                        isDrawerOpen = isDrawerOpen,
                        emptyContent = emptyContent,
                        inputPlaceholderOverride = inputPlaceholderOverride,
                    )
                }
            }
        }
    }
}
