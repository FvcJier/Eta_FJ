package io.github.mangi.eta.ui.screens.settings

import io.github.mangi.eta.ui.components.rememberSymbolVector
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.Tags
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.db.ConversationFolderEntity
import io.github.mangi.eta.data.db.ConversationTagEntity
import io.github.mangi.eta.data.repository.ConversationOrganizePolicy
import io.github.mangi.eta.data.repository.ConversationOrganizeRepository
import io.github.mangi.eta.data.repository.ConversationOrganization
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.icon.MiuixIcons

/**
 * 会话组织设置页：文件夹增删改排序与标签管理。
 *
 * 删除文件夹走 deleteFolderAndRelease，把会话退回未归类；删除标签连带清掉所有会话上的链接。
 * 两者都不会删掉任何会话。
 */
@Composable
internal fun ConversationOrganizeScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var organization by remember { mutableStateOf(ConversationOrganization.EMPTY) }
    var folderDraft by remember { mutableStateOf<FolderDraft?>(null) }
    var retainedFolderDraft by remember { mutableStateOf<FolderDraft?>(null) }
    var tagDraft by remember { mutableStateOf<TagDraft?>(null) }
    var retainedTagDraft by remember { mutableStateOf<TagDraft?>(null) }
    var folderDeleteTarget by remember { mutableStateOf<ConversationFolderEntity?>(null) }
    var retainedFolderDelete by remember { mutableStateOf<ConversationFolderEntity?>(null) }
    var tagDeleteTarget by remember { mutableStateOf<ConversationTagEntity?>(null) }
    var retainedTagDelete by remember { mutableStateOf<ConversationTagEntity?>(null) }

    suspend fun reload() {
        organization = withContext(Dispatchers.IO) {
            ConversationOrganizeRepository.organization(context)
        }
    }

    LaunchedEffect(Unit) { reload() }

    val activeFolderDraft = folderDraft ?: retainedFolderDraft
    val activeTagDraft = tagDraft ?: retainedTagDraft
    val folderCountById = remember(organization) {
        organization.folderIdByConversation.values.filterNotNull().groupingBy { it }.eachCount()
    }

    ScaffoldPage(
        title = stringResource(R.string.v41_organize_title),
        onBack = onBack,
        actions = {
            TopBarActionButton(
                icon = MiuixIcons.Symbol.Add,
                contentDescription = stringResource(R.string.v41_organize_folder_add),
                onClick = { folderDraft = FolderDraft() },
            )
        },
        overlay = {
            val overlayBackdrop = currentGlassOverlayBackdrop()

            GlassDialog(
                show = folderDraft != null,
                backdrop = overlayBackdrop,
                title = stringResource(
                    if (activeFolderDraft?.originalId != null) {
                        R.string.v41_organize_folder_rename
                    } else {
                        R.string.v41_organize_folder_add
                    },
                ),
                onDismissRequest = { folderDraft = null },
                onDismissFinished = { if (folderDraft == null) retainedFolderDraft = null },
            ) {
                if (activeFolderDraft != null) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        GlassTextField(
                            state = activeFolderDraft.name,
                            lineLimits = TextFieldLineLimits.SingleLine,
                            label = stringResource(R.string.v41_organize_folder_name),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(16.dp))
                        DialogActions(
                            confirmText = stringResource(R.string.action_save),
                            onCancel = { folderDraft = null },
                            confirmEnabled = activeFolderDraft.name.text.isNotBlank(),
                            onConfirm = {
                                val name = activeFolderDraft.name.text.toString().trim()
                                val originalId = activeFolderDraft.originalId
                                folderDraft = null
                                if (name.isEmpty()) return@DialogActions
                                scope.launch {
                                    val saved = withContext(Dispatchers.IO) {
                                        runCatching {
                                            if (originalId == null) {
                                                ConversationOrganizeRepository.createFolder(context, name) != null
                                            } else {
                                                ConversationOrganizeRepository.renameFolder(context, originalId, name)
                                            }
                                        }.getOrDefault(false)
                                    }
                                    reload()
                                    Toast.makeText(
                                        context,
                                        if (saved) {
                                            R.string.v41_organize_folder_saved
                                        } else {
                                            R.string.v41_organize_folder_save_failed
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
                show = tagDraft != null,
                backdrop = overlayBackdrop,
                title = stringResource(
                    if (activeTagDraft?.originalId != null) {
                        R.string.v41_organize_tag_rename
                    } else {
                        R.string.v41_organize_tag_add
                    },
                ),
                onDismissRequest = { tagDraft = null },
                onDismissFinished = { if (tagDraft == null) retainedTagDraft = null },
            ) {
                if (activeTagDraft != null) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        GlassTextField(
                            state = activeTagDraft.name,
                            lineLimits = TextFieldLineLimits.SingleLine,
                            label = stringResource(R.string.v41_organize_tag_name),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(16.dp))
                        DialogActions(
                            confirmText = stringResource(R.string.action_save),
                            onCancel = { tagDraft = null },
                            confirmEnabled = activeTagDraft.name.text.isNotBlank(),
                            onConfirm = {
                                val name = ConversationOrganizePolicy
                                    .normalizeTagName(activeTagDraft.name.text.toString())
                                val originalId = activeTagDraft.originalId
                                tagDraft = null
                                if (name.isEmpty()) return@DialogActions
                                scope.launch {
                                    val saved = withContext(Dispatchers.IO) {
                                        runCatching {
                                            if (originalId == null) {
                                                ConversationOrganizeRepository.ensureTag(context, name) != null
                                            } else {
                                                ConversationOrganizeRepository.renameTag(context, originalId, name)
                                            }
                                        }.getOrDefault(false)
                                    }
                                    reload()
                                    Toast.makeText(
                                        context,
                                        if (saved) R.string.v41_organize_tag_saved else R.string.v41_organize_tag_duplicate,
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                        )
                    }
                }
            }

            GlassDialog(
                show = folderDeleteTarget != null,
                backdrop = overlayBackdrop,
                title = stringResource(R.string.v41_organize_folder_delete_title),
                summary = stringResource(R.string.v41_organize_folder_delete_summary),
                onDismissRequest = { folderDeleteTarget = null },
                onDismissFinished = { if (folderDeleteTarget == null) retainedFolderDelete = null },
            ) {
                DialogActions(
                    confirmText = stringResource(R.string.action_delete),
                    destructive = true,
                    onCancel = { folderDeleteTarget = null },
                    onConfirm = {
                        val target = folderDeleteTarget
                        folderDeleteTarget = null
                        if (target != null) {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    ConversationOrganizeRepository.deleteFolder(context, target.id)
                                }
                                reload()
                            }
                        }
                    },
                )
            }

            GlassDialog(
                show = tagDeleteTarget != null,
                backdrop = overlayBackdrop,
                title = stringResource(R.string.v41_organize_tag_delete_title),
                summary = stringResource(R.string.v41_organize_tag_delete_summary),
                onDismissRequest = { tagDeleteTarget = null },
                onDismissFinished = { if (tagDeleteTarget == null) retainedTagDelete = null },
            ) {
                DialogActions(
                    confirmText = stringResource(R.string.action_delete),
                    destructive = true,
                    onCancel = { tagDeleteTarget = null },
                    onConfirm = {
                        val target = tagDeleteTarget
                        tagDeleteTarget = null
                        if (target != null) {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    ConversationOrganizeRepository.deleteTag(context, target.id)
                                }
                                reload()
                            }
                        }
                    },
                )
            }
        },
    ) {
        item(key = "organize_folders_title") {
            SmallTitle(text = stringResource(R.string.v41_organize_folders_title))
        }
        item(key = "organize_folders") {
            SettingsGroupCard {
                if (organization.folders.isEmpty()) {
                    ListEmptyState(
                        title = stringResource(R.string.v41_organize_folders_empty),
                        icon = MiuixIcons.Symbol.Folder,
                    )
                } else {
                    organization.folders.forEachIndexed { index, folder ->
                        BasicComponent(
                            title = folder.name,
                            summary = stringResource(
                                R.string.v41_organize_folder_count,
                                folderCountById[folder.id] ?: 0,
                            ),
                            onClick = {
                                retainedFolderDraft = FolderDraft.of(folder)
                                folderDraft = retainedFolderDraft
                            },
                            endActions = {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(
                                        text = stringResource(R.string.v41_organize_folder_move_up),
                                        enabled = index > 0,
                                        onClick = {
                                            scope.launch {
                                                withContext(Dispatchers.IO) {
                                                    ConversationOrganizeRepository.moveFolder(context, folder.id, -1)
                                                }
                                                reload()
                                            }
                                        },
                                    )
                                    TextButton(
                                        text = stringResource(R.string.v41_organize_folder_move_down),
                                        enabled = index < organization.folders.lastIndex,
                                        onClick = {
                                            scope.launch {
                                                withContext(Dispatchers.IO) {
                                                    ConversationOrganizeRepository.moveFolder(context, folder.id, 1)
                                                }
                                                reload()
                                            }
                                        },
                                    )
                                    TopBarActionButton(
                                        icon = MiuixIcons.Symbol.Delete,
                                        contentDescription = stringResource(R.string.action_delete),
                                        onClick = {
                                            retainedFolderDelete = folder
                                            folderDeleteTarget = folder
                                        },
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }

        item(key = "organize_folder_add") {
            SettingsGroupCard {
                BasicComponent(
                    title = stringResource(R.string.v41_organize_folder_add),
                    startAction = { SettingsIcon(rememberSymbolVector(MiuixIcons.Symbol.Folder)) },
                    onClick = { folderDraft = FolderDraft() },
                )
            }
            FooterHint(text = stringResource(R.string.v41_organize_note))
        }

        item(key = "organize_tags_title") {
            SmallTitle(text = stringResource(R.string.v41_organize_tags_title))
        }
        item(key = "organize_tags") {
            SettingsGroupCard {
                if (organization.tags.isEmpty()) {
                    ListEmptyState(
                        title = stringResource(R.string.v41_organize_tags_empty),
                        icon = MiuixIcons.Symbol.Tags,
                    )
                } else {
                    organization.tags.forEach { tag ->
                        BasicComponent(
                            title = tag.name,
                            onClick = {
                                retainedTagDraft = TagDraft.of(tag)
                                tagDraft = retainedTagDraft
                            },
                            endActions = {
                                TopBarActionButton(
                                    icon = MiuixIcons.Symbol.Delete,
                                    contentDescription = stringResource(R.string.action_delete),
                                    onClick = {
                                        retainedTagDelete = tag
                                        tagDeleteTarget = tag
                                    },
                                )
                            },
                        )
                    }
                }
            }
        }

        item(key = "organize_tag_add") {
            SettingsGroupCard {
                BasicComponent(
                    title = stringResource(R.string.v41_organize_tag_add),
                    startAction = { SettingsIcon(rememberSymbolVector(MiuixIcons.Symbol.Tags)) },
                    onClick = { tagDraft = TagDraft() },
                )
            }
        }
    }
}

private class FolderDraft(
    val name: TextFieldState = TextFieldState(""),
    val originalId: String? = null,
) {
    companion object {
        fun of(folder: ConversationFolderEntity): FolderDraft =
            FolderDraft(TextFieldState(folder.name), folder.id)
    }
}

private class TagDraft(
    val name: TextFieldState = TextFieldState(""),
    val originalId: String? = null,
) {
    companion object {
        fun of(tag: ConversationTagEntity): TagDraft = TagDraft(TextFieldState(tag.name), tag.id)
    }
}
