package io.github.mangi.eta.ui.screens.backup

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.core.safeStackTrace
import io.github.mangi.eta.data.repository.backup.BackupCrypto
import io.github.mangi.eta.data.repository.backup.BackupScope
import io.github.mangi.eta.data.repository.backup.EtaBackupSummary
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.SecureTextField
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.glassOverlayTextFieldColors
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.CheckboxLocation
import top.yukonga.miuix.kmp.preference.CheckboxPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val MIN_PASSPHRASE_LENGTH = 8

/**
 * 备份页。
 *
 * [onExport] / [onImport] 是 v4.0.1 的明文全量回调，保留给尚未接入新能力的调用方；
 * [onExportScoped] / [onImportWithPassphrase] 接上之后口令与导出范围才真正生效，
 * [onExportHtml] 接上之后 HTML 入口才出现。任一为 null 时页面自动退回旧行为。
 */
@Composable
internal fun DataBackupScreen(
    context: Context,
    onBack: () -> Unit,
    onExport: suspend (OutputStream) -> EtaBackupSummary,
    onImport: suspend (InputStream) -> EtaBackupSummary,
    onExportScoped: (suspend (OutputStream, String?, Set<BackupScope>) -> EtaBackupSummary)? = null,
    onImportWithPassphrase: (suspend (InputStream, String?) -> EtaBackupSummary)? = null,
    onExportHtml: (suspend () -> String?)? = null,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var showImportDialog by remember { mutableStateOf(false) }
    var importEncrypted by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf<String?>(null) }
    var exportError by remember { mutableStateOf<String?>(null) }

    val passphraseState = remember { TextFieldState() }
    val confirmState = remember { TextFieldState() }
    val importPassphraseState = remember { TextFieldState() }
    var selectedScopes by remember { mutableStateOf(BackupScope.ALL) }

    fun showFailure(throwable: Throwable) {
        if (throwable is CancellationException) throw throwable
        AndroidAgentLogger.error("Agent backup UI failed: type=${throwable.safeLogType()}\n${throwable.safeStackTrace()}")
        Toast.makeText(
            context,
            throwable.message ?: context.getString(R.string.data_backup_failed),
            Toast.LENGTH_LONG,
        ).show()
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            exportError = null
            try {
                val passphrase = passphraseState.text.toString().takeIf { it.isNotEmpty() }
                val output = context.contentResolver.openOutputStream(uri)
                    ?: error(context.getString(R.string.data_backup_file_open_failed))
                val summary = output.use { stream ->
                    val scoped = onExportScoped
                    if (scoped != null) {
                        scoped(stream, passphrase, selectedScopes)
                    } else {
                        onExport(stream)
                    }
                }
                Toast.makeText(
                    context,
                    context.getString(
                        R.string.data_backup_exported,
                        summary.conversationCount,
                        summary.providerCount,
                    ),
                    Toast.LENGTH_SHORT,
                ).show()
            } catch (throwable: Throwable) {
                showFailure(throwable)
            } finally {
                busy = false
            }
        }
    }

    val htmlLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/html"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val exporter = onExportHtml ?: return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            try {
                val html = exporter() ?: error(context.getString(R.string.v41_backup_html_no_conversation))
                val output = context.contentResolver.openOutputStream(uri)
                    ?: error(context.getString(R.string.data_backup_file_open_failed))
                withContext(Dispatchers.IO) {
                    output.use { it.write(html.toByteArray(Charsets.UTF_8)) }
                }
                Toast.makeText(
                    context,
                    context.getString(R.string.v41_backup_html_exported),
                    Toast.LENGTH_SHORT,
                ).show()
            } catch (throwable: Throwable) {
                showFailure(throwable)
            } finally {
                busy = false
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            pendingImportUri = uri
            importError = null
            importPassphraseState.setTextAndPlaceCursorAtEnd("")
            importEncrypted = false
            showImportDialog = true
            scope.launch {
                // 先探格式：加密备份要口令，明文备份不需要。
                importEncrypted = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            BackupCrypto.isEncrypted(BackupCrypto.peekHead(input))
                        } ?: false
                    }.getOrDefault(false)
                }
            }
        }
    }

    val confirmImportText = if (busy) {
        stringResource(R.string.data_backup_working)
    } else {
        stringResource(R.string.action_import)
    }
    val onDismissImport: () -> Unit = {
        if (!busy) {
            showImportDialog = false
            pendingImportUri = null
            importError = null
        }
    }
    val onConfirmImport: () -> Unit = {
        val uri = pendingImportUri
        if (uri != null) {
            showImportDialog = false
            scope.launch {
                busy = true
                try {
                    val passphrase = importPassphraseState.text.toString().takeIf { it.isNotEmpty() }
                    val input = context.contentResolver.openInputStream(uri)
                        ?: error(context.getString(R.string.data_backup_file_open_failed))
                    val summary = input.use { stream ->
                        val withPassphrase = onImportWithPassphrase
                        if (withPassphrase != null) {
                            withPassphrase(stream, passphrase)
                        } else {
                            onImport(stream)
                        }
                    }
                    Toast.makeText(
                        context,
                        context.getString(
                            R.string.data_backup_imported,
                            summary.conversationCount,
                            summary.providerCount,
                        ),
                        Toast.LENGTH_SHORT,
                    ).show()
                    pendingImportUri = null
                } catch (throwable: Throwable) {
                    if (throwable is BackupCrypto.BackupCryptoException) {
                        // 口令错误与文件损坏要在界面里区分开，不直接吞成一条通用失败。
                        importEncrypted = true
                        importError = when (throwable.code) {
                            BackupCrypto.ErrorCode.WrongPassphrase ->
                                context.getString(R.string.v41_backup_passphrase_wrong)
                            BackupCrypto.ErrorCode.PassphraseRequired ->
                                context.getString(R.string.v41_backup_passphrase_required)
                            else -> throwable.message ?: context.getString(R.string.data_backup_failed)
                        }
                        pendingImportUri = uri
                        showImportDialog = true
                    } else {
                        pendingImportUri = null
                        showFailure(throwable)
                    }
                } finally {
                    busy = false
                }
            }
        }
    }

    ScaffoldPage(
        title = stringResource(R.string.data_backup_title),
        onBack = onBack,
        overlay = {
            GlassDialog(
                show = showImportDialog,
                backdrop = currentGlassOverlayBackdrop(),
                title = stringResource(R.string.data_backup_import_confirm_title),
                summary = if (importEncrypted) {
                    stringResource(R.string.v41_backup_encrypted_summary)
                } else {
                    stringResource(R.string.v41_backup_import_scope_summary)
                },
                onDismissRequest = onDismissImport,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (importEncrypted) {
                        Text(
                            text = stringResource(R.string.v41_backup_encrypted_badge),
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.primary,
                        )
                        SecureTextField(
                            state = importPassphraseState,
                            label = stringResource(R.string.v41_backup_passphrase_hint),
                            colors = glassOverlayTextFieldColors(),
                            enabled = !busy,
                            visible = false,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    importError?.let {
                        Text(
                            text = it,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.error,
                        )
                    }
                    DialogActions(
                        confirmText = confirmImportText,
                        destructive = true,
                        cancelEnabled = !busy,
                        confirmEnabled = !busy,
                        onCancel = onDismissImport,
                        onConfirm = onConfirmImport,
                    )
                }
            }
        },
    ) {
        item(key = "warning") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(top = 8.dp, bottom = 12.dp),
            ) {
                BasicComponent(
                    title = stringResource(R.string.data_backup_warning_title),
                    summary = stringResource(R.string.data_backup_warning_summary),
                )
            }
        }
        item(key = "encryption") {
            SmallTitle(stringResource(R.string.v41_backup_passphrase_title))
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.v41_backup_passphrase_summary),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                    )
                    SecureTextField(
                        state = passphraseState,
                        label = stringResource(R.string.v41_backup_passphrase_hint),
                        colors = glassOverlayTextFieldColors(),
                        enabled = !busy,
                        visible = false,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SecureTextField(
                        state = confirmState,
                        label = stringResource(R.string.v41_backup_passphrase_confirm_hint),
                        colors = glassOverlayTextFieldColors(),
                        enabled = !busy,
                        visible = false,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    exportError?.let {
                        Text(
                            text = it,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
        item(key = "scopes") {
            SmallTitle(stringResource(R.string.v41_backup_scope_title))
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.v41_backup_scope_summary),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                    CheckboxPreference(
                        title = stringResource(R.string.v41_backup_scope_all),
                        checked = selectedScopes.size == BackupScope.ALL.size,
                        enabled = !busy,
                        checkboxLocation = CheckboxLocation.End,
                        onCheckedChange = { checked ->
                            selectedScopes = if (checked) BackupScope.ALL else emptySet()
                        },
                    )
                    BackupScope.entries.forEach { entry ->
                        CheckboxPreference(
                            title = stringResource(entry.labelRes()),
                            checked = entry in selectedScopes,
                            enabled = !busy,
                            checkboxLocation = CheckboxLocation.End,
                            onCheckedChange = { checked ->
                                selectedScopes = if (checked) {
                                    selectedScopes + entry
                                } else {
                                    selectedScopes - entry
                                }
                            },
                        )
                    }
                }
            }
        }
        item(key = "actions") {
            SmallTitle(stringResource(R.string.data_backup_actions))
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                ArrowPreference(
                    title = stringResource(R.string.data_backup_export),
                    summary = if (busy) stringResource(R.string.data_backup_working) else null,
                    enabled = !busy,
                    endActions = {
                        if (busy) {
                            InfiniteProgressIndicator(size = 20.dp)
                        }
                    },
                    onClick = {
                        val passphrase = passphraseState.text.toString()
                        val confirm = confirmState.text.toString()
                        val message = when {
                            selectedScopes.isEmpty() -> context.getString(R.string.v41_backup_scope_empty)
                            passphrase.isNotEmpty() && passphrase.length < MIN_PASSPHRASE_LENGTH ->
                                context.getString(R.string.v41_backup_passphrase_too_short)
                            passphrase != confirm -> context.getString(R.string.v41_backup_passphrase_mismatch)
                            else -> null
                        }
                        if (message != null) {
                            exportError = message
                            return@ArrowPreference
                        }
                        exportError = null
                        exportLauncher.launch(defaultBackupFileName(passphrase.isNotEmpty()))
                    },
                )
                ArrowPreference(
                    title = stringResource(R.string.data_backup_import),
                    enabled = !busy,
                    onClick = {
                        importLauncher.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
                    },
                )
                if (onExportHtml != null) {
                    ArrowPreference(
                        title = stringResource(R.string.v41_backup_html_title),
                        summary = stringResource(R.string.v41_backup_html_summary),
                        enabled = !busy,
                        onClick = {
                            htmlLauncher.launch(defaultHtmlFileName())
                        },
                    )
                }
            }
        }
    }
}

private fun BackupScope.labelRes(): Int = when (this) {
    BackupScope.Conversations -> R.string.v41_backup_scope_conversations
    BackupScope.Providers -> R.string.v41_backup_scope_providers
    BackupScope.Characters -> R.string.v41_backup_scope_characters
    BackupScope.Skills -> R.string.v41_backup_scope_skills
    BackupScope.Mcp -> R.string.v41_backup_scope_mcp
    BackupScope.Scheduled -> R.string.v41_backup_scope_scheduled
    BackupScope.Memory -> R.string.v41_backup_scope_memory
    BackupScope.Usage -> R.string.v41_backup_scope_usage
}

private fun defaultBackupFileName(encrypted: Boolean): String {
    val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
    // 加密备份不是 JSON，扩展名要能一眼区分。
    return if (encrypted) "Eta-backup-$stamp.eta-backup" else "Eta-backup-$stamp.eta-backup.json"
}

private fun defaultHtmlFileName(): String =
    "Eta-conversation-${SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())}.html"
