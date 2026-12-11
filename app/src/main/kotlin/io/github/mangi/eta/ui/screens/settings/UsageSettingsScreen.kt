package io.github.mangi.eta.ui.screens.settings

import io.github.mangi.eta.ui.components.rememberSymbolVector
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Tune
import top.yukonga.miuix.kmp.icon.symbol.Wallet
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldLineLimits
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
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.db.ModelPriceEntity
import io.github.mangi.eta.data.db.UsageTotalsRow
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.repository.BudgetAction
import io.github.mangi.eta.data.repository.BudgetPeriod
import io.github.mangi.eta.data.repository.PriceSources
import io.github.mangi.eta.data.repository.UsageLedgerRepository
import io.github.mangi.eta.data.repository.UsageSummary
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.SettingsTextField
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import java.util.Locale
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 花费台账与预算设置页。
 *
 * 只读展示 + 三个可写项：预算上限、周期、达到上限的动作，以及每个模型的手动单价覆盖。
 * 金额一律由 [UsageLedgerRepository.formatMicros] 渲染，不在 UI 层做浮点运算。
 */
@Composable
internal fun UsageSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs.localAgentPreferences() }
    val scope = rememberCoroutineScope()

    var today by remember { mutableStateOf<UsageSummary?>(null) }
    var month by remember { mutableStateOf<UsageSummary?>(null) }
    var prices by remember { mutableStateOf<List<ModelPriceEntity>>(emptyList()) }
    var providers by remember { mutableStateOf<List<ProviderSetting>>(emptyList()) }
    var reloadToken by remember { mutableStateOf(0) }

    var period by remember { mutableStateOf(BudgetPeriod.fromWireValue(Prefs.budgetPeriod())) }
    var action by remember { mutableStateOf(BudgetAction.fromWireValue(Prefs.budgetAction())) }
    var limitDraft by remember { mutableStateOf(formatLimitDraft(Prefs.budgetMicros())) }
    var editingPrice by remember { mutableStateOf<PriceDraft?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(reloadToken) {
        today = UsageLedgerRepository.summary(BudgetPeriod.DAILY)
        month = UsageLedgerRepository.summary(BudgetPeriod.MONTHLY)
        prices = UsageLedgerRepository.prices()
        providers = runCatching {
            io.github.mangi.eta.data.repository.ProviderRepository.allProviders()
        }.getOrDefault(emptyList())
    }

    ScaffoldPage(
        title = stringResource(R.string.v41_usage_title),
        onBack = onBack,
        actions = {
            TopBarActionButton(
                icon = MiuixIcons.Symbol.Refresh,
                contentDescription = stringResource(R.string.usage_action_refresh),
                onClick = { reloadToken += 1 },
            )
        },
        overlay = {
            GlassDialog(
                show = editingPrice != null,
                backdrop = currentGlassOverlayBackdrop(),
                title = editingPrice?.let { draft ->
                    stringResource(R.string.usage_price_edit_title, draft.providerId, draft.modelId)
                }.orEmpty(),
                onDismissRequest = { editingPrice = null },
            ) {
                editingPrice?.let { draft ->
                    PriceEditorDialog(
                        draft = draft,
                        onDismiss = { editingPrice = null },
                        onSave = { saved ->
                            editingPrice = null
                            scope.launch {
                                UsageLedgerRepository.upsertManualPrice(
                                    providerId = saved.providerId,
                                    modelId = saved.modelId,
                                    inputMicros = saved.inputMicros,
                                    outputMicros = saved.outputMicros,
                                    cachedInputMicros = saved.cachedInputMicros,
                                    cacheWriteMicros = saved.cacheWriteMicros,
                                )
                                Toast.makeText(context, R.string.usage_price_saved, Toast.LENGTH_SHORT).show()
                                reloadToken += 1
                            }
                        },
                    )
                }
            }
            GlassDialog(
                show = showClearConfirm,
                backdrop = currentGlassOverlayBackdrop(),
                title = stringResource(R.string.usage_clear_title),
                onDismissRequest = { showClearConfirm = false },
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.usage_clear_summary),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    DialogActions(
                        confirmText = stringResource(R.string.usage_action_confirm),
                        destructive = true,
                        onCancel = { showClearConfirm = false },
                        onConfirm = {
                            showClearConfirm = false
                            scope.launch {
                                UsageLedgerRepository.clearAll()
                                Toast.makeText(context, R.string.usage_cleared, Toast.LENGTH_SHORT).show()
                                reloadToken += 1
                            }
                        },
                    )
                }
            }
        },
    ) {
        item(key = "usage_summary") {
            SmallTitle(text = stringResource(R.string.usage_group_summary))
            SettingsGroupCard {
                UsageSummaryRow(
                    title = stringResource(R.string.usage_today_title),
                    summary = today,
                )
                UsageSummaryRow(
                    title = stringResource(R.string.usage_month_title),
                    summary = month,
                )
                ArrowPreference(
                    title = stringResource(R.string.usage_action_clear),
                    startAction = { SettingsIcon(rememberSymbolVector(MiuixIcons.Symbol.Delete)) },
                    onClick = { showClearConfirm = true },
                )
            }
            FooterHint(text = stringResource(R.string.usage_note_estimate))
        }

        item(key = "usage_budget") {
            SmallTitle(text = stringResource(R.string.usage_group_budget))
            SettingsGroupCard {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TextField(
                        state = rememberDraftTextFieldState(limitDraft) { limitDraft = it },
                        label = stringResource(R.string.usage_budget_limit_hint),
                        lineLimits = TextFieldLineLimits.SingleLine,
                        useLabelAsPlaceholder = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    GlassDropdownPreference(
                        title = stringResource(R.string.usage_budget_period_title),
                        items = listOf(
                            stringResource(R.string.usage_budget_period_daily),
                            stringResource(R.string.usage_budget_period_monthly),
                        ),
                        selectedIndex = BudgetPeriod.entries.indexOf(period),
                        backdrop = currentGlassOverlayBackdrop(),
                        startAction = { SettingsIcon(rememberSymbolVector(MiuixIcons.Symbol.Tune)) },
                        onSelectedIndexChange = { index ->
                            BudgetPeriod.entries.getOrNull(index)?.let { next ->
                                period = next
                                prefs?.edit()?.putString(Prefs.Keys.AGENT_BUDGET_PERIOD, next.wireValue)?.apply()
                            }
                        },
                    )
                    GlassDropdownPreference(
                        title = stringResource(R.string.usage_budget_action_title),
                        items = listOf(
                            stringResource(R.string.usage_budget_action_warn),
                            stringResource(R.string.usage_budget_action_block),
                        ),
                        selectedIndex = BudgetAction.entries.indexOf(action),
                        backdrop = currentGlassOverlayBackdrop(),
                        startAction = { SettingsIcon(rememberSymbolVector(MiuixIcons.Symbol.Wallet)) },
                        onSelectedIndexChange = { index ->
                            BudgetAction.entries.getOrNull(index)?.let { next ->
                                action = next
                                prefs?.edit()?.putString(Prefs.Keys.AGENT_BUDGET_ACTION, next.wireValue)?.apply()
                            }
                        },
                    )
                    TextButton(
                        text = stringResource(R.string.usage_budget_save),
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val micros = parseAmountMicros(limitDraft)
                            if (micros == null) {
                                Toast.makeText(context, R.string.usage_budget_invalid, Toast.LENGTH_SHORT).show()
                            } else {
                                prefs?.edit()?.putLong(Prefs.Keys.AGENT_BUDGET_MICROS, micros)?.apply()
                                Toast.makeText(context, R.string.usage_budget_saved, Toast.LENGTH_SHORT).show()
                            }
                        },
                    )
                }
            }
        }

        item(key = "usage_models") {
            SmallTitle(text = stringResource(R.string.usage_group_models))
            SettingsGroupCard {
                val rows = month?.byModel.orEmpty()
                if (rows.isEmpty()) {
                    ListEmptyState(
                        title = stringResource(R.string.usage_empty_title),
                        summary = stringResource(R.string.usage_empty_summary),
                        icon = MiuixIcons.Symbol.Wallet,
                    )
                } else {
                    rows.forEach { row -> UsageModelRow(row) }
                }
            }
        }

        item(key = "usage_prices") {
            SmallTitle(text = stringResource(R.string.usage_group_prices))
            SettingsGroupCard {
                val targets = priceTargets(month?.byModel.orEmpty(), prices, providers)
                if (targets.isEmpty()) {
                    ListEmptyState(
                        title = stringResource(R.string.usage_empty_title),
                        summary = stringResource(R.string.usage_prices_summary),
                        icon = MiuixIcons.Symbol.Wallet,
                    )
                } else {
                    targets.forEach { target ->
                        ArrowPreference(
                            title = stringResource(R.string.usage_price_edit_title, target.providerId, target.modelId),
                            summary = target.summary,
                            startAction = { SettingsIcon(rememberSymbolVector(MiuixIcons.Symbol.Wallet)) },
                            onClick = { editingPrice = target.toDraft() },
                        )
                    }
                }
            }
            FooterHint(text = stringResource(R.string.usage_prices_summary))
        }
    }
}

@Composable
private fun UsageSummaryRow(title: String, summary: UsageSummary?) {
    val cost = UsageLedgerRepository.formatMicros(summary?.costMicros ?: 0L)
    val tokens = (summary?.totalTokens ?: 0L).toString()
    val requests = summary?.byModel?.sumOf { it.requestCount } ?: 0
    BasicComponent(
        title = title,
        summary = stringResource(R.string.usage_summary_row_summary, tokens, requests.toString()),
        startAction = { SettingsIcon(rememberSymbolVector(MiuixIcons.Symbol.Wallet)) },
        endActions = {
            Text(
                text = cost,
                style = MiuixTheme.textStyles.body1,
                color = MiuixTheme.colorScheme.onSurface,
            )
        },
    )
}

@Composable
private fun UsageModelRow(row: UsageTotalsRow) {
    val cost = UsageLedgerRepository.formatMicros(row.costMicros)
    BasicComponent(
        title = stringResource(R.string.usage_model_row_title, row.providerId, row.modelId),
        summary = stringResource(
            R.string.usage_model_row_summary,
            row.requestCount.toString(),
            row.inputTokens.toString(),
            row.cachedTokens.toString(),
            row.outputTokens.toString(),
        ),
        endActions = {
            Text(
                text = cost,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        },
    )
}

@Composable
private fun PriceEditorDialog(
    draft: PriceDraft,
    onDismiss: () -> Unit,
    onSave: (PriceDraft) -> Unit,
) {
    var input by remember(draft) { mutableStateOf(formatLimitDraft(draft.inputMicros)) }
    var output by remember(draft) { mutableStateOf(formatLimitDraft(draft.outputMicros)) }
    var cached by remember(draft) { mutableStateOf(formatLimitDraft(draft.cachedInputMicros)) }
    var cacheWrite by remember(draft) { mutableStateOf(formatLimitDraft(draft.cacheWriteMicros)) }
    var error by remember(draft) { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (draft.manualOnly) {
            Text(
                text = stringResource(R.string.usage_price_manual_only),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        SettingsTextField(
            label = stringResource(R.string.usage_price_input_label),
            value = input,
            onChange = { input = it },
        )
        SettingsTextField(
            label = stringResource(R.string.usage_price_output_label),
            value = output,
            onChange = { output = it },
        )
        SettingsTextField(
            label = stringResource(R.string.usage_price_cached_label),
            value = cached,
            onChange = { cached = it },
        )
        SettingsTextField(
            label = stringResource(R.string.usage_price_cache_write_label),
            value = cacheWrite,
            onChange = { cacheWrite = it },
        )
        if (error) {
            Text(
                text = stringResource(R.string.usage_price_invalid),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.error,
            )
        }
        DialogActions(
            confirmText = stringResource(R.string.usage_price_save),
            onCancel = onDismiss,
            onConfirm = {
                val parsed = listOf(input, output, cached, cacheWrite).map(::parseAmountMicros)
                if (parsed.any { it == null }) {
                    error = true
                } else {
                    onSave(
                        draft.copy(
                            inputMicros = parsed[0] ?: 0L,
                            outputMicros = parsed[1] ?: 0L,
                            cachedInputMicros = parsed[2] ?: 0L,
                            cacheWriteMicros = parsed[3] ?: 0L,
                        ),
                    )
                }
            },
        )
    }
}

/** 单价编辑目标：来自台账聚合或已有单价行。 */
private data class PriceDraft(
    val providerId: String,
    val modelId: String,
    val inputMicros: Long,
    val outputMicros: Long,
    val cachedInputMicros: Long,
    val cacheWriteMicros: Long,
    val source: String,
) {
    val manualOnly: Boolean get() = source == PriceSources.UNKNOWN
}

private data class PriceTarget(
    val providerId: String,
    val modelId: String,
    val price: ModelPriceEntity?,
) {
    val summary: String
        get() = price?.let {
            "in ${UsageLedgerRepository.formatMicros(it.inputMicros)} · " +
                "out ${UsageLedgerRepository.formatMicros(it.outputMicros)} · " +
                "cached ${UsageLedgerRepository.formatMicros(it.cachedInputMicros)} (${it.source})"
        } ?: PriceSources.UNKNOWN

    fun toDraft(): PriceDraft = PriceDraft(
        providerId = providerId,
        modelId = modelId,
        inputMicros = price?.inputMicros ?: 0L,
        outputMicros = price?.outputMicros ?: 0L,
        cachedInputMicros = price?.cachedInputMicros ?: 0L,
        cacheWriteMicros = price?.cacheWriteMicros ?: 0L,
        source = price?.source ?: PriceSources.UNKNOWN,
    )
}

/** 单价列表 = 台账出现过的模型 ∪ 已缓存单价 ∪ 已配置服务商的首个模型。 */
private fun priceTargets(
    rows: List<UsageTotalsRow>,
    prices: List<ModelPriceEntity>,
    providers: List<ProviderSetting>,
): List<PriceTarget> {
    val byKey = linkedMapOf<String, PriceTarget>()
    rows.forEach { row ->
        val key = "${row.providerId} ${row.modelId}"
        byKey.putIfAbsent(key, PriceTarget(row.providerId, row.modelId, null))
    }
    prices.forEach { price ->
        val key = "${price.providerId} ${price.modelId}"
        byKey[key] = PriceTarget(price.providerId, price.modelId, price)
    }
    providers.forEach { provider ->
        provider.models.forEach { model ->
            val key = "${provider.id} ${model.modelId}"
            byKey.putIfAbsent(key, PriceTarget(provider.id, model.modelId, null))
        }
    }
    return byKey.values.toList()
}

/** 百万分之一货币单位 → 可编辑的小数字符串。 */
private fun formatLimitDraft(micros: Long): String {
    if (micros <= 0L) return ""
    val whole = micros / 1_000_000L
    val fraction = micros % 1_000_000L
    if (fraction == 0L) return whole.toString()
    return String.format(Locale.US, "%d.%s", whole, fraction.toString().padStart(6, '0').trimEnd('0'))
}

/** 小数字符串 → 百万分之一货币单位；非法输入返回 null。 */
private fun parseAmountMicros(raw: String): Long? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return 0L
    if (!trimmed.matches(Regex("\\d+(\\.\\d{1,6})?"))) return null
    val parts = trimmed.split('.')
    val whole = parts[0].toLongOrNull() ?: return null
    val fraction = parts.getOrNull(1).orEmpty().padEnd(6, '0').toLongOrNull() ?: return null
    if (whole > 1_000_000_000L) return null
    return whole * 1_000_000L + fraction
}
