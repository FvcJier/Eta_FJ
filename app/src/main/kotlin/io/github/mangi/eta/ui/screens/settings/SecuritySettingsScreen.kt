package io.github.mangi.eta.ui.screens.settings

import io.github.mangi.eta.ui.components.rememberSymbolVector
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.GlobalVpn
import top.yukonga.miuix.kmp.icon.symbol.GridView
import top.yukonga.miuix.kmp.icon.symbol.Lock
import top.yukonga.miuix.kmp.icon.symbol.Schedule
import top.yukonga.miuix.kmp.icon.symbol.Unlock
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.security.AppLockController
import io.github.mangi.eta.security.AppLockPolicy
import io.github.mangi.eta.security.EgressGuard
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import org.json.JSONArray
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference

/**
 * 安全设置页：应用锁开关与宽限时间、外发确认开关与白名单编辑、桌面入口状态。
 *
 * 样式照 [ArmorSettingsScreen]：ScaffoldPage + SmallTitle + SettingsGroupCard。
 * 白名单只写 App 私有偏好，页面不打印任何域名到日志。
 */
@Composable
internal fun SecuritySettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs.localAgentPreferences() }
    val graceOptions = remember { listOf(0, 15, 30, 60, 300) }
    var graceIndex by remember {
        val current = AppLockPolicy.normalizeGraceSeconds(Prefs.appLockGraceSeconds())
        mutableIntStateOf(graceOptions.indexOf(current).takeIf { it >= 0 } ?: 0)
    }
    var deviceSecure by remember { mutableStateOf(AppLockController.deviceSecure()) }
    var locked by remember { mutableStateOf(AppLockController.isLocked()) }

    var allowlist by remember { mutableStateOf(Prefs.egressAllowlist().sorted().joinToString("\n")) }
    var savedAllowlist by remember { mutableStateOf(allowlist) }
    var presetCount by remember { mutableIntStateOf(EgressGuard.cachedPresetHosts().size) }

    val allowlistDirty = allowlist.trim() != savedAllowlist.trim()

    ScaffoldPage(
        title = stringResource(R.string.v41_security_title),
        onBack = onBack,
    ) {
        item(key = "security_lock") {
            SmallTitle(text = stringResource(R.string.v41_security_lock_group))
            SettingsGroupCard {
                SwitchPref(
                    context = context,
                    prefs = prefs,
                    title = stringResource(R.string.v41_security_lock_enabled_title),
                    summary = stringResource(R.string.v41_security_lock_enabled_summary),
                    key = Prefs.Keys.APP_LOCK_ENABLED,
                )
                GlassDropdownPreference(
                    title = stringResource(R.string.v41_security_lock_grace_title),
                    items = listOf(
                        stringResource(R.string.v41_security_lock_grace_immediate),
                        stringResource(R.string.v41_security_lock_grace_15s),
                        stringResource(R.string.v41_security_lock_grace_30s),
                        stringResource(R.string.v41_security_lock_grace_60s),
                        stringResource(R.string.v41_security_lock_grace_300s),
                    ),
                    selectedIndex = graceIndex,
                    backdrop = currentGlassOverlayBackdrop(),
                    startAction = { SettingsIcon(rememberSymbolVector(MiuixIcons.Symbol.Schedule)) },
                    onSelectedIndexChange = { index ->
                        graceIndex = index
                        prefs?.edit()
                            ?.putInt(Prefs.Keys.APP_LOCK_GRACE_SECONDS, graceOptions[index])
                            ?.apply()
                    },
                )
                BasicComponent(
                    title = stringResource(R.string.v41_security_lock_status_title),
                    summary = when {
                        !Prefs.isEnabled(Prefs.Keys.APP_LOCK_ENABLED) ->
                            stringResource(R.string.v41_security_lock_status_disabled)
                        deviceSecure == false ->
                            stringResource(R.string.v41_security_lock_status_no_credential)
                        locked -> stringResource(R.string.v41_security_lock_status_locked)
                        else -> stringResource(R.string.v41_security_lock_status_unlocked)
                    },
                    startAction = {
                        SettingsIcon(
                            icon = if (locked) rememberSymbolVector(MiuixIcons.Symbol.Lock) else rememberSymbolVector(MiuixIcons.Symbol.Unlock),
                            enabled = Prefs.isEnabled(Prefs.Keys.APP_LOCK_ENABLED),
                        )
                    },
                )
                if (deviceSecure == false) {
                    BasicComponent(
                        title = stringResource(R.string.v41_security_lock_status_no_credential),
                        summary = stringResource(R.string.v41_security_lock_status_no_credential_summary),
                        enabled = false,
                    )
                }
                ArrowPreference(
                    title = stringResource(R.string.v41_security_lock_now),
                    startAction = { SettingsIcon(rememberSymbolVector(MiuixIcons.Symbol.Lock)) },
                    onClick = {
                        AppLockController.lockNow()
                        locked = true
                        deviceSecure = AppLockController.deviceSecure()
                    },
                )
            }
            FooterHint(text = stringResource(R.string.v41_security_lock_secure_note))
        }

        item(key = "security_egress") {
            SmallTitle(text = stringResource(R.string.v41_security_egress_group))
            SettingsGroupCard {
                SwitchPref(
                    context = context,
                    prefs = prefs,
                    title = stringResource(R.string.v41_security_egress_enabled_title),
                    summary = stringResource(R.string.v41_security_egress_enabled_summary),
                    key = Prefs.Keys.EGRESS_CONFIRM_ENABLED,
                )
                BasicComponent(
                    title = stringResource(R.string.v41_security_egress_preset_title),
                    summary = stringResource(R.string.v41_security_egress_preset_summary, presetCount),
                    startAction = { SettingsIcon(rememberSymbolVector(MiuixIcons.Symbol.GlobalVpn)) },
                )
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TextField(
                        state = rememberDraftTextFieldState(allowlist) { allowlist = it },
                        label = stringResource(R.string.v41_security_egress_allowlist_label),
                        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 4),
                        useLabelAsPlaceholder = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (allowlist.isBlank()) {
                        BasicComponent(
                            title = stringResource(R.string.v41_security_egress_allowlist_empty),
                            enabled = false,
                        )
                    }
                    TextButton(
                        text = stringResource(
                            if (allowlistDirty) {
                                R.string.v41_security_egress_save
                            } else {
                                R.string.v41_security_egress_saved
                            },
                        ),
                        enabled = allowlistDirty,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val entries = allowlist.lineSequence()
                                .map(String::trim)
                                .filter(String::isNotEmpty)
                                .distinct()
                                .sorted()
                                .toList()
                            val target = prefs
                            val saved = if (target == null) {
                                false
                            } else {
                                runCatching {
                                    target.edit()
                                        .putString(
                                            Prefs.Keys.EGRESS_ALLOWLIST_JSON,
                                            JSONArray(entries).toString(),
                                        )
                                        .commit()
                                }.getOrDefault(false)
                            }
                            if (saved) {
                                allowlist = entries.joinToString("\n")
                                savedAllowlist = allowlist
                                presetCount = EgressGuard.cachedPresetHosts().size
                                Toast.makeText(
                                    context,
                                    R.string.v41_security_egress_saved,
                                    Toast.LENGTH_SHORT,
                                ).show()
                            } else {
                                Toast.makeText(
                                    context,
                                    R.string.v41_security_egress_save_failed,
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                    )
                }
            }
            FooterHint(text = stringResource(R.string.v41_security_egress_allowlist_hint))
            FooterHint(text = stringResource(R.string.v41_security_egress_note))
        }

        item(key = "security_entry") {
            SmallTitle(text = stringResource(R.string.v41_security_entry_group))
            SettingsGroupCard {
                BasicComponent(
                    title = stringResource(R.string.v41_security_entry_shortcuts_title),
                    summary = stringResource(R.string.v41_security_entry_shortcuts_summary),
                    startAction = { SettingsIcon(rememberSymbolVector(MiuixIcons.Symbol.GridView)) },
                )
                BasicComponent(
                    title = stringResource(R.string.v41_security_entry_tile_title),
                    summary = stringResource(R.string.v41_security_entry_tile_summary),
                    startAction = { SettingsIcon(rememberSymbolVector(MiuixIcons.Symbol.GridView)) },
                )
                BasicComponent(
                    title = stringResource(R.string.v41_security_entry_widget_title),
                    summary = stringResource(R.string.v41_security_entry_widget_summary),
                    startAction = { SettingsIcon(rememberSymbolVector(MiuixIcons.Symbol.GridView)) },
                )
            }
        }
    }
}
