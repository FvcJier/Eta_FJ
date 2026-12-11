package io.github.mangi.eta.ui.state

import io.github.mangi.eta.agent.model.AgentFileReference
import io.github.mangi.eta.agent.model.AgentFileReferenceKind
import io.github.mangi.eta.agent.model.AgentFileReferencePromptCodec
import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.MessageSourceUi
import io.github.mangi.eta.ui.model.RunTraceMessageUi
import io.github.mangi.eta.ui.model.SuggestionChipsMessageUi
import io.github.mangi.eta.ui.model.SystemNoticeCode
import io.github.mangi.eta.ui.model.SystemNoticeMessageUi
import io.github.mangi.eta.ui.model.ThinkingMessageUi
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import io.github.mangi.eta.ui.model.ToolSummaryMessageUi
import io.github.mangi.eta.ui.model.UserMessageUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationHtmlExporterTest {

    private val labels = ConversationMarkdownExporter.Labels(
        user = "User",
        assistant = "Assistant",
        thinking = "Thinking",
        toolLineFormat = "Tool: %1\$s (%2\$s)",
        toolsLineFormat = "Tools: %1\$s",
        argumentsFormat = "Arguments: %1\$s",
        resultFormat = "Result: %1\$s",
        imagesFormat = "Images: %1\$d",
        toolStatusRunning = "Running",
        toolStatusSuccess = "Completed",
        toolStatusFailed = "Failed",
        toolStatusUnknown = "Result unknown",
        noticeStopped = "Stopped",
        noticeEmptyResult = "Empty result",
        noticeModelRetry = "Retrying",
        noticeRuntimeFailed = "Runtime failed",
        noticeInterrupted = "Interrupted",
    )

    private val extras = ConversationHtmlExporter.Extras(
        referencesTitle = "Files mentioned by the user",
        sourcesTitle = "Sources",
        exportedAtFormat = "Exported %1\$s",
    )

    private fun export(title: String, messages: List<io.github.mangi.eta.ui.model.AgentChatMessageUi>) =
        ConversationHtmlExporter.export(title, messages, labels, extras, exportedAtMillis = 0L)

    @Test
    fun exportRendersEveryMessageTypeInOrder() {
        val result = export("周会纪要", listOf(
            UserMessageUi(id = "u1", content = "你好"),
            AgentMessageUi(id = "a1", content = "你好！**有什么可以帮你？**"),
            ThinkingMessageUi(id = "t1", content = "先思考", isStreaming = false),
            ToolActivityMessageUi(
                id = "tool1",
                toolName = "run_terminal_command",
                status = ToolActivityStatusUi.Success,
                argumentsSummary = "ls -la",
                command = "ls -la",
                resultSummary = "ok",
            ),
            ToolSummaryMessageUi(id = "ts1", tools = listOf("observe_screen", "tap_element")),
            SystemNoticeMessageUi(id = "n1", code = SystemNoticeCode.Stopped, detail = "用户取消"),
            AgentMessageUi(id = "a2", content = "结束"),
        ))

        assertTrue(result.startsWith("<!DOCTYPE html>"))
        assertTrue(result.contains("<title>周会纪要</title>"))
        assertTrue(result.contains("<h1>周会纪要</h1>"))
        assertTrue(result.contains("<h2>User</h2>"))
        assertTrue(result.contains("<h2>Assistant</h2>"))
        assertTrue(result.contains("<summary>Thinking</summary>"))
        assertTrue(result.contains("Tool: run_terminal_command (Completed)"))
        assertTrue(result.contains("<pre class=\"command\">ls -la</pre>"))
        assertTrue(result.contains("Arguments: ls -la"))
        assertTrue(result.contains("Result: ok"))
        assertTrue(result.contains("Tools: observe_screen, tap_element"))
        assertTrue(result.contains("Stopped"))
        assertTrue(result.contains("用户取消"))
        assertTrue(result.contains("结束"))
        assertTrue(result.trimEnd().endsWith("</html>"))
    }

    @Test
    fun documentIsSelfContainedWithNoExternalReferences() {
        val result = export("t", listOf(UserMessageUi(id = "u", content = "hi")))

        assertTrue(result.contains("<style>"))
        // 不引用任何外链资源：没有 <link>、没有外部 <script>、没有 http(s) 资源引用。
        assertFalse(result.contains("<link"))
        assertFalse(result.contains("<script"))
        assertFalse(Regex("""(src|href)\s*=\s*"https?://""").containsMatchIn(result))
    }

    @Test
    fun escapesMarkupSoExportedContentCannotExecute() {
        val result = export(
            "<script>alert(1)</script>",
            listOf(
                UserMessageUi(id = "u", content = "<img src=x onerror=alert(1)>"),
                AgentMessageUi(id = "a", content = "a & b < c > d \" e ' f"),
            ),
        )

        assertFalse(result.contains("<script>alert(1)</script>"))
        assertFalse(result.contains("<img src=x onerror=alert(1)>"))
        assertTrue(result.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertTrue(result.contains("&lt;img src=x onerror=alert(1)&gt;"))
        assertTrue(result.contains("a &amp; b &lt; c &gt; d &quot; e &#39; f"))
    }

    @Test
    fun parsesFileReferencesInUserContent() {
        val content = AgentFileReferencePromptCodec.format(
            request = "总结一下这个文件",
            references = listOf(
                AgentFileReference("notes.txt", "/sdcard/notes.txt", AgentFileReferenceKind.File),
            ),
        )

        val result = export("t", listOf(UserMessageUi(id = "u", content = content)))

        assertTrue(result.contains("总结一下这个文件"))
        assertTrue(result.contains("<code>/sdcard/notes.txt</code>"))
        assertTrue(result.contains("Files mentioned by the user"))
        assertFalse(result.contains("# Files mentioned by the user:"))
    }

    @Test
    fun inlinesDataUrlImagesAndOnlyCountsTheRest() {
        val result = export("t", listOf(UserMessageUi(
            id = "u",
            content = "看图",
            images = listOf(
                "data:image/png;base64,AAAA",
                "content://media/external/images/1",
                "/storage/emulated/0/DCIM/a.jpg",
            ),
        )))

        assertTrue(result.contains("<img src=\"data:image/png;base64,AAAA\""))
        // 设备本地路径不能写进导出文件，只保留数量说明。
        assertFalse(result.contains("content://"))
        assertFalse(result.contains("/storage/emulated"))
        assertTrue(result.contains("Images: 2"))
    }

    @Test
    fun rendersHttpSourcesAsLinksAndOtherSchemesAsText() {
        val result = export("t", listOf(AgentMessageUi(
            id = "a",
            content = "有来源",
            sources = listOf(
                MessageSourceUi(url = "https://example.com/a", title = "示例"),
                MessageSourceUi(url = "javascript:alert(1)", title = "危险"),
            ),
        )))

        assertTrue(result.contains("<a href=\"https://example.com/a\" rel=\"noreferrer noopener\">示例</a>"))
        assertFalse(result.contains("javascript:alert(1)"))
        assertTrue(result.contains("危险"))
        assertTrue(result.contains("Sources"))
    }

    @Test
    fun skipsBlankStreamingAndNonContentMessages() {
        val result = export("t", listOf(
            AgentMessageUi(id = "a", content = "", isStreaming = true),
            RunTraceMessageUi(id = "r", capabilities = emptyList()),
            SuggestionChipsMessageUi(id = "s", prompts = listOf("试试这个")),
        ))

        assertFalse(result.contains("<h2>Assistant</h2>"))
        assertFalse(result.contains("试试这个"))
    }

    @Test
    fun sanitizesMultilineTitle() {
        val result = export("第一行\n第二行", listOf(UserMessageUi(id = "u", content = "hi")))

        assertTrue(result.contains("<h1>第一行 第二行</h1>"))
    }

    @Test
    fun defaultFileNameMatchesTheMarkdownRuleWithHtmlExtension() {
        val html = ConversationHtmlExporter.defaultFileName(
            title = "a/b\\c:d*e?f\"g<h>i|j",
            fallback = "Conversation",
            nowMillis = 0L,
        )

        assertTrue(html.startsWith("Eta-abcdefghij-"))
        assertTrue(html.endsWith(".html"))
        assertFalse(html.contains("/"))
        assertEquals(
            ConversationMarkdownExporter.defaultFileName("a/b\\c:d*e?f\"g<h>i|j", "Conversation", 0L)
                .removeSuffix(".md") + ".html",
            html,
        )
    }
}
