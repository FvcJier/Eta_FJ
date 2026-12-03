package io.github.mangi.eta.ui.screens.providers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.provider.ModelSpeedResult
import io.github.mangi.eta.agent.model.provider.ModelSpeedStatus
import io.github.mangi.eta.agent.model.provider.ModelSpeedTest
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ReasoningEffort
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class SpeedSort { SELECTION, FIRST_TEXT, TOKENS }

@Composable
internal fun ModelSpeedTestDialog(provider: ProviderSetting, backdrop: Backdrop?, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val supported = ModelSpeedTest.supportsProvider(provider)
    val candidates = remember(provider.models) { provider.models.filter(ModelSpeedTest::eligible) }
    var selected by remember(candidates) { mutableStateOf(candidates.filter(Model::isEnabled).map(Model::id).toSet()) }
    var query by remember { mutableStateOf("") }
    var roster by remember { mutableStateOf<List<Model>>(emptyList()) }
    val results = remember { mutableStateMapOf<String, ModelSpeedResult>() }
    var running by remember { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    var activeId by remember { mutableStateOf<String?>(null) }
    var expandedId by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var sort by remember { mutableStateOf(SpeedSort.SELECTION) }

    fun start(models: List<Model>, reset: Boolean) {
        if (models.isEmpty() || running || !supported) return
        if (reset) {
            results.clear()
            roster = models
            sort = SpeedSort.SELECTION
        } else {
            models.forEach { results.remove(it.id) }
        }
        running = true
        job = scope.launch {
            try {
                ModelSpeedTest.runBatch(
                    models,
                    measure = { ModelSpeedTest.measure(provider, it) },
                    onStarted = { activeId = it.id },
                    onResult = { model, result -> results[model.id] = result },
                )
            } finally {
                activeId = null
                running = false
                stopping = false
            }
        }
    }

    GlassDialog(
        show = true,
        backdrop = backdrop,
        title = stringResource(R.string.model_speed_title),
        onDismissRequest = {
            job?.cancel()
            onDismiss()
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                !supported -> Text(stringResource(R.string.model_speed_unsupported))
                candidates.isEmpty() && roster.isEmpty() -> Text(stringResource(R.string.model_speed_no_models))
                roster.isEmpty() -> {
                    val visible = remember(candidates, query) { filterProviderModels(candidates, query) }
                    val visibleIds = remember(visible) { visible.map(Model::id).toSet() }
                    val allChecked = visibleIds.isNotEmpty() && visibleIds.all { it in selected }
                    InputField(
                        query = query,
                        onQueryChange = { query = it },
                        label = stringResource(R.string.ui_search_model_df5586),
                        onSearch = {},
                        expanded = false,
                        onExpandedChange = {},
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(
                        text = stringResource(if (allChecked) R.string.model_speed_clear_all else R.string.model_speed_select_all),
                        enabled = visibleIds.isNotEmpty(),
                        onClick = { selected = if (allChecked) selected - visibleIds else selected + visibleIds },
                    )
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 290.dp)) {
                        items(visible, key = Model::id) { model ->
                            ArrowPreference(
                                title = model.displayName.ifBlank { model.modelId },
                                endActions = {
                                    Checkbox(
                                        state = if (model.id in selected) ToggleableState.On else ToggleableState.Off,
                                        onClick = { selected = selected.toggle(model.id) },
                                    )
                                },
                                onClick = { selected = selected.toggle(model.id) },
                            )
                        }
                    }
                    Text(stringResource(R.string.model_speed_cost, selected.size), style = MiuixTheme.textStyles.footnote2)
                    TextButton(
                        text = stringResource(R.string.model_speed_start, selected.size),
                        enabled = selected.isNotEmpty(),
                        onClick = { start(candidates.filter { it.id in selected }, reset = true) },
                    )
                }
                else -> {
                    val retry = if (running) emptyList() else roster.filter { results[it.id]?.status != ModelSpeedStatus.SUCCESS }
                    val ordered = when {
                        running || sort == SpeedSort.SELECTION -> roster
                        sort == SpeedSort.FIRST_TEXT -> roster.sortedBy { results[it.id]?.firstTextMs ?: Long.MAX_VALUE }
                        else -> roster.sortedByDescending { results[it.id]?.tokensPerSecond ?: Double.NEGATIVE_INFINITY }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.model_speed_progress, results.size, roster.size))
                        if (running) {
                            TextButton(
                                text = stringResource(R.string.model_speed_stop),
                                enabled = !stopping,
                                onClick = { stopping = true; job?.cancel() },
                            )
                        }
                    }
                    if (!running) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                text = stringResource(R.string.model_speed_first),
                                enabled = sort != SpeedSort.FIRST_TEXT && results.values.any { it.firstTextMs != null },
                                onClick = { sort = SpeedSort.FIRST_TEXT },
                            )
                            TextButton(
                                text = stringResource(R.string.model_speed_rate),
                                enabled = sort != SpeedSort.TOKENS && results.values.any { it.tokensPerSecond != null },
                                onClick = { sort = SpeedSort.TOKENS },
                            )
                        }
                    }
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 310.dp)) {
                        items(ordered, key = Model::id) { model ->
                            val result = results[model.id]
                            val summary = when {
                                result != null -> speedSummary(result)
                                activeId == model.id -> stringResource(R.string.model_speed_running)
                                running -> stringResource(R.string.model_speed_queued)
                                else -> stringResource(R.string.model_speed_untested)
                            }
                            ArrowPreference(
                                title = model.displayName.ifBlank { model.modelId },
                                summary = summary,
                                onClick = result?.let {
                                    { expandedId = if (expandedId == model.id) null else model.id }
                                },
                            )
                            if (result != null && expandedId == model.id) {
                                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                                    Text(speedDetails(result), style = MiuixTheme.textStyles.footnote2)
                                    if (!running) {
                                        TextButton(text = stringResource(R.string.model_speed_retry_one), onClick = {
                                            start(listOf(model), reset = false)
                                        })
                                    }
                                }
                            }
                        }
                    }
                    if (!running) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                text = stringResource(R.string.model_speed_reselect),
                                onClick = { roster = emptyList(); expandedId = null },
                            )
                            if (retry.isNotEmpty()) {
                                TextButton(
                                    text = stringResource(R.string.model_speed_retry, retry.size),
                                    onClick = { start(retry, reset = false) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun Set<String>.toggle(id: String): Set<String> = if (id in this) this - id else this + id

@Composable
private fun speedSummary(result: ModelSpeedResult): String {
    return when (result.status) {
        ModelSpeedStatus.SUCCESS -> {
            val first = result.firstTextMs
            val rate = result.tokensPerSecond
            when {
                first != null && rate != null -> stringResource(R.string.model_speed_summary, first / 1000.0, rate)
                first != null -> stringResource(R.string.model_speed_summary_first, first / 1000.0)
                else -> stringResource(R.string.model_speed_total, (result.totalMs ?: 0) / 1000.0)
            }
        }
        ModelSpeedStatus.TIMEOUT -> stringResource(R.string.model_speed_timeout)
        ModelSpeedStatus.AUTHENTICATION -> stringResource(R.string.model_speed_auth)
        ModelSpeedStatus.RATE_LIMIT -> stringResource(R.string.model_speed_rate_limit)
        ModelSpeedStatus.NO_TEXT -> stringResource(R.string.model_speed_no_text)
        ModelSpeedStatus.FAILURE -> result.httpCode?.let { stringResource(R.string.model_speed_http, it) }
            ?: stringResource(R.string.model_speed_failure)
    }
}

@Composable
private fun speedDetails(result: ModelSpeedResult): String = buildList {
    result.totalMs?.let { add(stringResource(R.string.model_speed_total, it / 1000.0)) }
    if (result.tokensPerSecond == null) {
        result.charactersPerSecond?.let { add(stringResource(R.string.model_speed_char_rate, it)) }
    }
    result.inputTokens?.let { add(stringResource(R.string.model_speed_input, it)) }
    result.outputTokens?.let { add(stringResource(R.string.model_speed_output, it)) }
    val effort = if (result.reasoningEffort == ReasoningEffort.DEFAULT) {
        stringResource(R.string.model_speed_effort_default)
    } else result.reasoningEffort.displayName
    add(stringResource(R.string.model_speed_effort, effort))
}.joinToString(" · ")
