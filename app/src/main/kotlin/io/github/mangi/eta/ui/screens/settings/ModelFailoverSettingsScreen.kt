package io.github.mangi.eta.ui.screens.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Cached
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.R
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.ModelPickerSheetContent
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import io.github.mangi.eta.ui.model.AgentModelOptionUi
import io.github.mangi.eta.ui.model.AgentModelPickerProjector
import org.json.JSONArray
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.preference.ArrowPreference

/**
 * 模型可靠性设置页。
 *
 * 三件事：故障转移总开关、稳定 prompt_cache_key 开关、备用链与触发状态码。
 * 备用链元素是本地 Model.id，保存前剔除空白与重复项，顺序即尝试顺序。
 */
@Composable
internal fun ModelFailoverSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs.localAgentPreferences() }
    val providers by ProviderRepository.providersFlow().collectAsStateWithLifecycle(initialValue = emptyList())
    val primaryProviderId by RuntimeConfigRepository.selectedProviderIdFlow()
        .collectAsStateWithLifecycle(initialValue = null)
    val primaryModelId by RuntimeConfigRepository.selectedModelIdFlow()
        .collectAsStateWithLifecycle(initialValue = null)

    LaunchedEffect(Unit) {
        RuntimeConfigRepository.ensureDefaults(EtaApp.serviceInstance)
    }

    val pickerState = remember(providers, primaryProviderId, primaryModelId) {
        AgentModelPickerProjector.project(providers, primaryProviderId, primaryModelId)
    }
    val allModels = remember(pickerState) {
        pickerState.providerGroups.flatMap { it.models }
    }
    val modelsById = remember(allModels) { allModels.associateBy(AgentModelOptionUi::id) }

    var chain by remember { mutableStateOf(Prefs.failoverChain()) }
    var showPicker by remember { mutableStateOf(false) }
    var statusDraft by remember {
        mutableStateOf(Prefs.failoverStatusCodes().sorted().joinToString(", "))
    }
    var statusError by remember { mutableStateOf(false) }

    fun persistChain(next: List<String>) {
        val cleaned = next.map(String::trim).filter(String::isNotEmpty).distinct()
        chain = cleaned
        if (!Prefs.setFailoverChain(cleaned)) {
            Toast.makeText(context, R.string.v41_model_chain_save_failed, Toast.LENGTH_SHORT).show()
        }
    }

    ScaffoldPage(
        title = stringResource(R.string.v41_model_failover_title),
        onBack = onBack,
        overlay = {
            GlassBottomSheet(
                show = showPicker,
                backdrop = currentGlassOverlayBackdrop(),
                progressiveBlur = false,
                title = stringResource(R.string.v41_model_picker_title),
                onDismissRequest = { showPicker = false },
                insideMargin = DpSize(0.dp, 0.dp),
            ) { _ ->
                ModelPickerSheetContent(
                    pickerState = pickerState,
                    selectedModelId = null,
                    followOption = null,
                    onSelectModel = { modelId ->
                        showPicker = false
                        if (modelId != null && modelId !in chain) persistChain(chain + modelId)
                    },
                )
            }
        },
    ) {
        item(key = "model_failover_switches") {
            SmallTitle(text = stringResource(R.string.v41_model_group_failover))
            SettingsGroupCard {
                SwitchPref(
                    context = context,
                    prefs = prefs,
                    title = stringResource(R.string.v41_model_enabled),
                    summary = stringResource(R.string.v41_model_enabled_summary),
                    key = Prefs.Keys.AGENT_FAILOVER_ENABLED,
                    icon = Icons.Rounded.SwapHoriz,
                )
            }
        }

        item(key = "model_prompt_cache_key") {
            SmallTitle(text = stringResource(R.string.v41_model_group_cache))
            SettingsGroupCard {
                SwitchPref(
                    context = context,
                    prefs = prefs,
                    title = stringResource(R.string.v41_model_prompt_cache_key_enabled),
                    summary = stringResource(R.string.v41_model_prompt_cache_key_enabled_summary),
                    key = Prefs.Keys.AGENT_PROMPT_CACHE_KEY_ENABLED,
                    icon = Icons.Rounded.Cached,
                )
            }
        }

        item(key = "model_failover_chain") {
            SmallTitle(text = stringResource(R.string.v41_model_group_chain))
            SettingsGroupCard {
                if (chain.isEmpty()) {
                    BasicComponent(
                        title = stringResource(R.string.v41_model_chain_empty),
                        enabled = false,
                    )
                }
                chain.forEachIndexed { index, modelId ->
                    val option = modelsById[modelId]
                    val label = option?.let { "${it.providerName} / ${it.displayName}" } ?: modelId
                    BasicComponent(
                        title = label,
                        summary = "${index + 1}",
                        endActions = {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(
                                    text = stringResource(R.string.v41_model_chain_move_up),
                                    enabled = index > 0,
                                    onClick = {
                                        val next = chain.toMutableList()
                                        val moved = next.removeAt(index)
                                        next.add(index - 1, moved)
                                        persistChain(next)
                                    },
                                )
                                TextButton(
                                    text = stringResource(R.string.v41_model_chain_move_down),
                                    enabled = index < chain.lastIndex,
                                    onClick = {
                                        val next = chain.toMutableList()
                                        val moved = next.removeAt(index)
                                        next.add(index + 1, moved)
                                        persistChain(next)
                                    },
                                )
                                TextButton(
                                    text = stringResource(R.string.v41_model_chain_remove),
                                    onClick = { persistChain(chain - modelId) },
                                )
                            }
                        },
                    )
                }
                ArrowPreference(
                    title = stringResource(R.string.v41_model_chain_add),
                    startAction = { SettingsIcon(Icons.Rounded.Add) },
                    onClick = { showPicker = true },
                )
            }
            FooterHint(text = stringResource(R.string.v41_model_chain_order_hint))
        }

        item(key = "model_failover_status") {
            SmallTitle(text = stringResource(R.string.v41_model_group_status))
            SettingsGroupCard {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TextField(
                        state = rememberDraftTextFieldState(statusDraft) {
                            statusDraft = it
                            statusError = false
                        },
                        label = stringResource(R.string.v41_model_group_status),
                        lineLimits = TextFieldLineLimits.SingleLine,
                        useLabelAsPlaceholder = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(
                        text = stringResource(R.string.v41_model_status_saved),
                        enabled = !statusError,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val parsed = statusDraft.split(',', ' ', '\n')
                                .mapNotNull { it.trim().toIntOrNull() }
                                .filter { it in 100..599 }
                            if (parsed.isEmpty()) {
                                statusError = true
                                Toast.makeText(
                                    context,
                                    R.string.v41_model_status_invalid,
                                    Toast.LENGTH_SHORT,
                                ).show()
                                return@TextButton
                            }
                            val ok = prefs?.edit()
                                ?.putString(
                                    Prefs.Keys.AGENT_FAILOVER_STATUS_JSON,
                                    JSONArray(parsed.distinct()).toString(),
                                )
                                ?.commit() == true
                            if (ok) {
                                statusError = false
                                Toast.makeText(
                                    context,
                                    R.string.v41_model_status_saved,
                                    Toast.LENGTH_SHORT,
                                ).show()
                            } else {
                                Toast.makeText(
                                    context,
                                    R.string.v41_model_status_save_failed,
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                    )
                }
            }
            FooterHint(text = stringResource(R.string.v41_model_status_hint))
            FooterHint(text = stringResource(R.string.v41_model_note))
        }
    }
}
