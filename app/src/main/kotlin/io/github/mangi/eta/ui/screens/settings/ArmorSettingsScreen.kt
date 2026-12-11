package io.github.mangi.eta.ui.screens.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import io.github.mangi.eta.data.repository.ArmorRuleRepository
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference

/**
 * 破甲设置页。
 *
 * 只保留三个真正影响行为的开关/参数：
 * - 规则层总开关（决定是否注入 25 KB 规则集）
 * - 拒答重试开关（决定是否检测并重跑）
 * - 重试次数（0 = 只检测不重试，1-3 = 逐级改写）
 * 加上自定义规则编辑。
 *
 * 注入位置（head/tail/both）已移除：在 Eta 里破甲层是一次 run 内不变的独立 system
 * 消息，DSH 那边「tail 拒绝率更低」的缓存代价前提不成立，且未在 Eta 上实测出差异，
 * 留一个未验证的调参项只会误导。
 */
@Composable
internal fun ArmorSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs.localAgentPreferences() }
    val scope = rememberCoroutineScope()
    var retryCount by remember { mutableIntStateOf(Prefs.armorRetryMax()) }

    var rules by remember { mutableStateOf(ArmorRuleRepository.read()) }
    var savedRules by remember { mutableStateOf(rules) }
    var saving by remember { mutableStateOf(false) }
    // 规则是否被改动过：决定保存按钮的可用状态与提示文案。
    var dirty by remember { mutableStateOf(false) }

    ScaffoldPage(
        title = stringResource(R.string.armor_settings_title),
        onBack = onBack,
    ) {
        item(key = "armor_switches") {
            SmallTitle(text = stringResource(R.string.armor_group_layer))
            SettingsGroupCard {
                SwitchPref(
                    context = context,
                    prefs = prefs,
                    title = stringResource(R.string.armor_enabled),
                    summary = stringResource(R.string.armor_enabled_summary),
                    key = Prefs.Keys.AGENT_ARMOR_ENABLED,
                    icon = Icons.Rounded.Security,
                )
                SwitchPref(
                    context = context,
                    prefs = prefs,
                    title = stringResource(R.string.armor_retry_enabled),
                    summary = stringResource(R.string.armor_retry_enabled_summary),
                    key = Prefs.Keys.AGENT_ARMOR_RETRY_ENABLED,
                    icon = Icons.Rounded.SystemUpdate,
                )
                GlassDropdownPreference(
                    title = stringResource(R.string.armor_retry_max_title),
                    items = listOf(stringResource(R.string.armor_retry_chip_off), "1", "2", "3"),
                    selectedIndex = retryCount,
                    backdrop = currentGlassOverlayBackdrop(),
                    startAction = { SettingsIcon(Icons.Rounded.Tune) },
                    onSelectedIndexChange = { count ->
                        retryCount = count
                        prefs?.edit()?.putInt(Prefs.Keys.AGENT_ARMOR_RETRY_MAX, count)?.apply()
                    },
                )
            }
        }

        item(key = "armor_rules") {
            SmallTitle(text = stringResource(R.string.armor_rules_title))
            SettingsGroupCard {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TextField(
                        state = rememberDraftTextFieldState(rules) {
                            rules = it
                            dirty = it != savedRules
                        },
                        label = stringResource(R.string.armor_rules_placeholder),
                        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 4),
                        useLabelAsPlaceholder = true,
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(
                        text = stringResource(
                            when {
                                saving -> R.string.armor_rules_saving
                                dirty -> R.string.armor_rules_save
                                else -> R.string.armor_rules_saved
                            },
                        ),
                        enabled = !saving && dirty,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val pending = rules
                            saving = true
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    ArmorRuleRepository.write(pending)
                                }
                                saving = false
                                if (result.isSuccess) {
                                    savedRules = pending
                                    dirty = false
                                    Toast.makeText(
                                        context,
                                        R.string.armor_rules_saved,
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                } else {
                                    Toast.makeText(
                                        context,
                                        R.string.armor_rules_save_failed,
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}
