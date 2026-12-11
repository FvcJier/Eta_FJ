package io.github.mangi.eta.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.tool.AttachmentParser
import io.github.mangi.eta.agent.tool.VideoFrameSampler
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.ui.components.ScaffoldPage
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text

/**
 * 附件设置页。
 *
 * 只接两个真正改变行为的开关：视频附件与 PDF/Office 预解析。
 * 页面同时把当前生效的硬上限直接写在摘要里——这些上限是防 OOM 与防上下文爆炸的硬约束，
 * 不提供滑杆：让用户看到实际边界，比让他们调出一个会崩的值更有用。
 */
@Composable
internal fun AttachmentSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs.localAgentPreferences() }

    ScaffoldPage(
        title = stringResource(R.string.v41_attachment_title),
        onBack = onBack,
    ) {
        item(key = "attachment_switches") {
            SmallTitle(text = stringResource(R.string.attachment_group_input))
            SettingsGroupCard {
                SwitchPref(
                    context = context,
                    prefs = prefs,
                    title = stringResource(R.string.attachment_video_enabled),
                    summary = stringResource(R.string.attachment_video_enabled_summary),
                    key = Prefs.Keys.AGENT_VIDEO_INPUT_ENABLED,
                    icon = Icons.Rounded.Videocam,
                )
                SwitchPref(
                    context = context,
                    prefs = prefs,
                    title = stringResource(R.string.attachment_parser_enabled),
                    summary = stringResource(R.string.attachment_parser_enabled_summary),
                    key = Prefs.Keys.AGENT_ATTACHMENT_PARSER_ENABLED,
                    icon = Icons.Rounded.Description,
                )
            }
        }

        item(key = "attachment_limits") {
            SmallTitle(text = stringResource(R.string.attachment_group_limits))
            SettingsGroupCard {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = stringResource(
                            R.string.attachment_limits_summary,
                            VideoFrameSampler.MAX_VIDEO_BYTES / (1024 * 1024),
                            VideoFrameSampler.MIN_FRAMES,
                            VideoFrameSampler.MAX_FRAMES,
                            VideoFrameSampler.MAX_FRAME_LONG_EDGE_PX,
                            AttachmentParser.MAX_SOURCE_BYTES / (1024 * 1024),
                            AttachmentParser.MAX_OUTPUT_CHARS,
                            AttachmentParser.PARSE_TIMEOUT_MS / 1_000,
                        ),
                        color = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        style = top.yukonga.miuix.kmp.theme.MiuixTheme.textStyles.body2,
                    )
                    Text(
                        text = stringResource(
                            R.string.attachment_limits_native_summary,
                            VideoFrameSampler.MAX_NATIVE_VIDEO_BYTES / (1024 * 1024),
                        ),
                        color = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        style = top.yukonga.miuix.kmp.theme.MiuixTheme.textStyles.body2,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
    }
}
