package io.github.mangi.eta.ui.screens.settings

import io.github.mangi.eta.ui.components.rememberSymbolVector
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.Mic
import top.yukonga.miuix.kmp.icon.symbol.Microphone
import top.yukonga.miuix.kmp.icon.symbol.SoundWave
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.voice.wake.WakeWordMatcher
import io.github.mangi.eta.agent.voice.wake.WakeWordPhase
import io.github.mangi.eta.agent.voice.wake.WakeWordProblem
import io.github.mangi.eta.agent.voice.wake.WakeWordService
import io.github.mangi.eta.agent.voice.wake.WakeWordSettings
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.ArrowPreference

/**
 * 唤醒词设置页：开关、唤醒词与别名编辑、监听状态与耗电提示。
 *
 * 开关走 [Prefs.Keys.WAKE_WORD_ENABLED]（主代理已加的键），监听是否真的拉起由
 * [WakeWordSettings.enabled] 与服务状态共同决定；关闭时服务立刻停循环并释放 AudioRecord。
 */
@Composable
internal fun WakeWordSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val status by WakeWordService.statusFlow.collectAsStateWithLifecycle()
    var enabled by remember { mutableStateOf(WakeWordSettings.enabled()) }
    var phrase by remember { mutableStateOf(WakeWordSettings.phrase()) }
    var savedPhrase by remember { mutableStateOf(phrase) }
    var aliases by remember { mutableStateOf(WakeWordSettings.aliases().joinToString("\n")) }
    var savedAliases by remember { mutableStateOf(aliases) }
    var permissionGranted by remember {
        mutableStateOf(
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionGranted = granted
        if (granted) WakeWordService.start(context)
    }

    val openAppSettings: () -> Unit = {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            Unit
        }.onFailure {
            Toast.makeText(context, R.string.settings_write_failed, Toast.LENGTH_SHORT).show()
        }
    }

    // 开关由 SwitchPref 直接写 Prefs；这里只负责把服务的起停跟上去。
    val toggleListener = remember {
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == Prefs.Keys.WAKE_WORD_ENABLED) {
                val next = WakeWordSettings.enabled()
                if (next != enabled) enabled = next
                WakeWordService.sync(context, next)
            }
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        val prefs = Prefs.localAgentPreferences()
        prefs?.registerOnSharedPreferenceChangeListener(toggleListener)
        onDispose { prefs?.unregisterOnSharedPreferenceChangeListener(toggleListener) }
    }

    val phrases = WakeWordMatcher.phrases(phrase, WakeWordSettings.parseAliases(aliases))
    val phraseDirty = phrase.trim() != savedPhrase.trim()
    val aliasesDirty = aliases.trim() != savedAliases.trim()

    ScaffoldPage(
        title = stringResource(R.string.v41_wake_word_title),
        onBack = onBack,
    ) {
        item(key = "wake_switch") {
            SmallTitle(text = stringResource(R.string.v41_wake_group_listen))
            SettingsGroupCard {
                SwitchPref(
                    context = context,
                    prefs = remember { Prefs.localAgentPreferences() },
                    title = stringResource(R.string.v41_wake_enabled_title),
                    summary = stringResource(R.string.v41_wake_enabled_summary),
                    key = Prefs.Keys.WAKE_WORD_ENABLED,
                )
                BasicComponent(
                    title = stringResource(R.string.v41_wake_status_title),
                    summary = statusText(status.phase, status.problem, status.detail, enabled),
                    startAction = { SettingsIcon(rememberSymbolVector(MiuixIcons.Symbol.Microphone)) },
                )
                if (enabled && !permissionGranted) {
                    ArrowPreference(
                        title = stringResource(R.string.v41_wake_grant_permission),
                        summary = stringResource(R.string.v41_wake_error_permission),
                        startAction = { SettingsIcon(rememberSymbolVector(MiuixIcons.Symbol.Mic)) },
                        onClick = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    )
                    ArrowPreference(
                        title = stringResource(R.string.v41_wake_open_app_settings),
                        startAction = { SettingsIcon(rememberSymbolVector(MiuixIcons.Symbol.Info)) },
                        onClick = openAppSettings,
                    )
                }
                if (enabled && status.problem == WakeWordProblem.ASR_UNCONFIGURED) {
                    BasicComponent(
                        title = stringResource(R.string.v41_wake_status_asr_missing),
                        summary = status.detail.ifBlank {
                            stringResource(R.string.v41_wake_status_asr_missing_summary)
                        },
                        startAction = { SettingsIcon(rememberSymbolVector(MiuixIcons.Symbol.Info)) },
                    )
                }
            }
        }

        item(key = "wake_phrase") {
            SmallTitle(text = stringResource(R.string.v41_wake_group_phrase))
            SettingsGroupCard {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TextField(
                        state = rememberDraftTextFieldState(phrase) { phrase = it },
                        label = stringResource(R.string.v41_wake_phrase_label),
                        lineLimits = TextFieldLineLimits.SingleLine,
                        useLabelAsPlaceholder = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextField(
                        state = rememberDraftTextFieldState(aliases) { aliases = it },
                        label = stringResource(R.string.v41_wake_aliases_label),
                        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3),
                        useLabelAsPlaceholder = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    BasicComponent(
                        title = stringResource(R.string.v41_wake_matched_title),
                        summary = if (phrases.isEmpty()) {
                            stringResource(R.string.v41_wake_phrase_too_short)
                        } else {
                            phrases.joinToString(" / ")
                        },
                        enabled = false,
                    )
                    TextButton(
                        text = stringResource(
                            if (phraseDirty || aliasesDirty) R.string.v41_wake_save else R.string.v41_wake_saved,
                        ),
                        enabled = phraseDirty || aliasesDirty,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val phraseSaved = WakeWordSettings.setPhrase(phrase)
                            val aliasesSaved = WakeWordSettings.setAliases(aliases)
                            if (phraseSaved && aliasesSaved) {
                                savedPhrase = phrase
                                savedAliases = aliases
                                Toast.makeText(context, R.string.v41_wake_saved, Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, R.string.settings_write_failed, Toast.LENGTH_SHORT).show()
                            }
                        },
                    )
                }
            }
            FooterHint(text = stringResource(R.string.v41_wake_battery_hint))
        }
    }
}

@Composable
private fun statusText(
    phase: WakeWordPhase,
    problem: WakeWordProblem,
    detail: String,
    enabled: Boolean,
): String = when {
    !enabled -> stringResource(R.string.v41_wake_status_disabled)
    problem == WakeWordProblem.PERMISSION -> stringResource(R.string.v41_wake_status_no_permission)
    problem == WakeWordProblem.ASR_UNCONFIGURED ||
        problem == WakeWordProblem.ASR_DISABLED -> stringResource(R.string.v41_wake_status_asr_missing)
    problem == WakeWordProblem.FOREGROUND_DENIED -> stringResource(R.string.v41_wake_status_foreground_denied)
    problem == WakeWordProblem.MICROPHONE_BUSY -> stringResource(R.string.v41_wake_status_mic_busy)
    problem == WakeWordProblem.ERROR -> detail.ifBlank { stringResource(R.string.v41_wake_status_error) }
    phase == WakeWordPhase.LISTENING -> stringResource(R.string.v41_wake_status_listening)
    phase == WakeWordPhase.RECOGNIZING -> stringResource(R.string.v41_wake_status_recognizing)
    phase == WakeWordPhase.STOPPED -> stringResource(R.string.v41_wake_status_stopped)
    else -> stringResource(R.string.v41_wake_status_waiting)
}
