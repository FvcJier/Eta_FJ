package io.github.mangi.eta.ui.state

import io.github.mangi.eta.agent.model.AgentFileReferencePromptCodec
import io.github.mangi.eta.ui.model.AgentChatMessageUi
import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.MessageSourceUi
import io.github.mangi.eta.ui.model.SystemNoticeMessageUi
import io.github.mangi.eta.ui.model.ThinkingMessageUi
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolSummaryMessageUi
import io.github.mangi.eta.ui.model.UserMessageUi
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 会话导出：把内存消息流投影为自持的 HTML 文档。
 *
 * 结构与 [ConversationMarkdownExporter] 一一对应（同样的消息类型、同一套文案注入、
 * 同一个 [AgentFileReferencePromptCodec] 引用解析），区别只在呈现层：
 * - 样式全部内联在 `<style>` 里，不引用任何外链资源，离线可直接打开；
 * - 图片要么走 data URL（自包含），要么走调用方给的本地相对路径，默认只留数量说明；
 * - 正文一律经 [escape] 转义，模型输出的 `<script>` 之类不会在打开导出文件时执行。
 */
internal object ConversationHtmlExporter {

    /** HTML 独有的三段文案；其余全部复用 [ConversationMarkdownExporter.Labels]。 */
    data class Extras(
        val referencesTitle: String,
        val sourcesTitle: String,
        /** 只带一个占位符：导出时间戳。 */
        val exportedAtFormat: String,
    )

    /** 单张图片内联后的字节上限，超出就退化成数量说明，避免导出文件膨胀到打不开。 */
    const val MAX_INLINE_IMAGE_CHARS = 2 * 1024 * 1024

    /**
     * 导出 HTML。
     *
     * [labels] 复用 [ConversationMarkdownExporter.Labels]：角色、工具与通知文案完全一致，
     * 调用方（AgentAppState）只需再补三个 HTML 专用文案。
     */
    fun export(
        title: String,
        messages: List<AgentChatMessageUi>,
        labels: ConversationMarkdownExporter.Labels,
        extras: Extras,
        exportedAtMillis: Long = System.currentTimeMillis(),
    ): String {
        val safeTitle = title.replace('\n', ' ').trim()
        val stamp = SimpleDateFormat(FILENAME_TIMESTAMP_PATTERN, Locale.US).format(Date(exportedAtMillis))
        return buildString {
            append("<!DOCTYPE html>\n")
            append("<html lang=\"").append(DOCUMENT_LANG).append("\">\n<head>\n")
            append("<meta charset=\"utf-8\">\n")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n")
            append("<meta name=\"generator\" content=\"Eta\">\n")
            append("<title>").append(escape(safeTitle)).append("</title>\n")
            append("<style>\n").append(STYLE).append("\n</style>\n")
            append("</head>\n<body>\n")
            append("<main class=\"conversation\">\n")
            append("<header class=\"page-head\">\n")
            append("<h1>").append(escape(safeTitle)).append("</h1>\n")
            append("<p class=\"meta\">").append(escape(extras.exportedAtFormat.format(stamp))).append("</p>\n")
            append("</header>\n")
            messages.forEach { message ->
                val block = message.toHtmlBlock(labels, extras)
                if (block != null) append(block).append('\n')
            }
            append("</main>\n</body>\n</html>\n")
        }
    }

    /** 与 [ConversationMarkdownExporter.defaultFileName] 同规则，只是扩展名换成 .html。 */
    fun defaultFileName(
        title: String,
        fallback: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): String = ConversationMarkdownExporter.defaultFileName(title, fallback, nowMillis)
        .removeSuffix(".md") + ".html"

    private fun AgentChatMessageUi.toHtmlBlock(
        labels: ConversationMarkdownExporter.Labels,
        extras: Extras,
    ): String? = when (this) {
        is UserMessageUi -> buildString {
            append("<section class=\"message user\">\n")
            append("<h2>").append(escape(labels.user)).append("</h2>\n")
            val prompt = AgentFileReferencePromptCodec.parse(content)
            if (prompt.request.isNotBlank()) {
                append("<div class=\"body\">").append(escape(prompt.request)).append("</div>\n")
            }
            if (prompt.references.isNotEmpty()) {
                append("<div class=\"references\">\n<p class=\"references-title\">")
                append(escape(extras.referencesTitle)).append("</p>\n<ul>\n")
                prompt.references.forEach { reference ->
                    append("<li><code>").append(escape(reference.absolutePath)).append("</code></li>\n")
                }
                append("</ul>\n</div>\n")
            }
            appendImages(images, labels)
            append("</section>\n")
        }

        is AgentMessageUi -> content.takeIf { it.isNotBlank() }?.let { text ->
            buildString {
                append("<section class=\"message assistant\">\n")
                append("<h2>").append(escape(labels.assistant)).append("</h2>\n")
                append("<div class=\"body\">").append(escape(text)).append("</div>\n")
                appendSources(sources, extras)
                append("</section>\n")
            }
        }

        is ThinkingMessageUi -> content.takeIf { it.isNotBlank() }?.let { text ->
            buildString {
                append("<section class=\"message thinking\">\n")
                append("<details>\n<summary>").append(escape(labels.thinking)).append("</summary>\n")
                append("<div class=\"body\">").append(escape(text)).append("</div>\n")
                append("</details>\n</section>\n")
            }
        }

        is ToolActivityMessageUi -> buildString {
            append("<section class=\"message tool\">\n<blockquote>\n")
            append("<p class=\"tool-line\">").append(escape(
                labels.toolLineFormat.format(toolName, labels.toolStatus(status)),
            )).append("</p>\n")
            command?.takeIf { it.isNotBlank() }?.let {
                append("<pre class=\"command\">").append(escape(it)).append("</pre>\n")
            }
            argumentsSummary.takeIf { it.isNotBlank() }?.let {
                append("<p>").append(escape(labels.argumentsFormat.format(it))).append("</p>\n")
            }
            resultSummary?.takeIf { it.isNotBlank() }?.let {
                append("<p>").append(escape(labels.resultFormat.format(it))).append("</p>\n")
            }
            append("</blockquote>\n</section>\n")
        }

        is ToolSummaryMessageUi -> buildString {
            append("<section class=\"message tool\">\n<blockquote>\n<p>")
            append(escape(labels.toolsLineFormat.format(tools.joinToString(", "))))
            append("</p>\n</blockquote>\n</section>\n")
        }

        is SystemNoticeMessageUi -> buildString {
            append("<section class=\"message notice\">\n<blockquote>\n<p>")
            append(escape(labels.notice(code)))
            append("</p>\n")
            detail?.takeIf { it.isNotBlank() }?.let {
                append("<p>").append(escape(it)).append("</p>\n")
            }
            append("</blockquote>\n</section>\n")
        }

        else -> null
    }

    private fun StringBuilder.appendImages(
        images: List<String>,
        labels: ConversationMarkdownExporter.Labels,
    ) {
        if (images.isEmpty()) return
        val inlinable = images.filter { isInlineImage(it) }
        val skipped = images.size - inlinable.size
        inlinable.forEach { source ->
            append("<figure><img src=\"").append(escape(source)).append("\" alt=\"\"></figure>\n")
        }
        if (skipped > 0) {
            append("<p class=\"note\"><em>").append(escape(labels.imagesFormat.format(skipped))).append("</em></p>\n")
        }
    }

    private fun StringBuilder.appendSources(sources: List<MessageSourceUi>, extras: Extras) {
        if (sources.isEmpty()) return
        append("<div class=\"sources\">\n<p class=\"sources-title\">")
        append(escape(extras.sourcesTitle)).append("</p>\n<ul>\n")
        sources.forEach { source ->
            append("<li>")
            val title = source.title.ifBlank { source.url }
            if (source.url.startsWith("http://") || source.url.startsWith("https://")) {
                append("<a href=\"").append(escape(source.url)).append("\" rel=\"noreferrer noopener\">")
                append(escape(title)).append("</a>")
            } else {
                append(escape(title))
            }
            append("</li>\n")
        }
        append("</ul>\n</div>\n")
    }

    /** data URL 才会内联；本地绝对路径、content:// 之类只留数量说明，导出文件不该带着设备路径。 */
    private fun isInlineImage(source: String): Boolean {
        if (!source.startsWith("data:image/")) return false
        val separator = source.indexOf(',')
        if (separator < 0 || separator + 1 >= source.length) return false
        if (source.substring(0, separator).contains('"')) return false
        return source.length <= MAX_INLINE_IMAGE_CHARS
    }

    internal fun escape(value: String): String = buildString(value.length + 16) {
        value.forEach { character ->
            when (character) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> if (!character.isISOControl() || character == '\n' || character == '\t') {
                    append(character)
                }
            }
        }
    }

    private fun String.format(vararg args: Any): String = String.format(Locale.ROOT, this, *args)

    private const val DOCUMENT_LANG = "und"
    private const val FILENAME_TIMESTAMP_PATTERN = "yyyyMMdd-HHmm"

    /** 全部内联：浅色底 + 系统字体，不引用任何外链资源。 */
    private val STYLE = """
        :root { color-scheme: light dark; }
        * { box-sizing: border-box; }
        body {
            margin: 0; padding: 24px 16px 64px;
            background: #f6f7f9; color: #1b1c1f;
            font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "Noto Sans CJK SC", sans-serif;
            font-size: 15px; line-height: 1.65;
        }
        .conversation { max-width: 820px; margin: 0 auto; }
        .page-head { border-bottom: 1px solid #d9dce2; padding-bottom: 12px; margin-bottom: 20px; }
        .page-head h1 { font-size: 22px; margin: 0 0 4px; }
        .meta { margin: 0; color: #6a6f7a; font-size: 13px; }
        .message { background: #ffffff; border: 1px solid #e3e6eb; border-radius: 12px; padding: 12px 14px; margin: 12px 0; }
        .message h2 { font-size: 13px; margin: 0 0 8px; color: #5b6170; font-weight: 600; letter-spacing: .02em; }
        .message.user { border-left: 3px solid #4f7cff; }
        .message.assistant { border-left: 3px solid #17a67a; }
        .message.thinking { background: #fbfbfd; }
        .message.tool, .message.notice { background: #f9fafb; }
        .body { white-space: pre-wrap; word-break: break-word; }
        blockquote { margin: 0; padding-left: 12px; border-left: 3px solid #d0d4dc; }
        blockquote p { margin: 0 0 6px; }
        .tool-line { font-weight: 600; }
        pre.command { margin: 0 0 6px; padding: 8px 10px; background: #eef0f4; border-radius: 8px; overflow-x: auto; font-size: 13px; }
        code { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 13px; }
        .references, .sources { margin-top: 10px; font-size: 13px; color: #4d5260; }
        .references-title, .sources-title { margin: 0 0 4px; font-weight: 600; }
        .references ul, .sources ul { margin: 0; padding-left: 20px; }
        .references li, .sources li { margin: 2px 0; word-break: break-all; }
        .note { margin: 8px 0 0; color: #6a6f7a; font-size: 13px; }
        figure { margin: 10px 0 0; }
        figure img { max-width: 100%; height: auto; border-radius: 8px; border: 1px solid #e3e6eb; }
        details > summary { cursor: pointer; color: #5b6170; font-size: 13px; }
        a { color: #2f6bff; }
        @media (prefers-color-scheme: dark) {
            body { background: #14161a; color: #e6e8ec; }
            .message { background: #1c1f25; border-color: #2b2f38; }
            .message.thinking, .message.tool, .message.notice { background: #191c21; }
            pre.command { background: #23272f; }
            .page-head { border-bottom-color: #2b2f38; }
            figure img { border-color: #2b2f38; }
            .meta, .note { color: #9aa0ac; }
        }
    """.trimIndent()
}
