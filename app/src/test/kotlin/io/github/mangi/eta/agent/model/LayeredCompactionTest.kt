package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LayeredCompactionTest {
    @Test
    fun oversizedToolResultsAreClippedButShortOnesAreUntouched() {
        val huge = "日志行\n".repeat(4_000)
        val messages = listOf(
            AgentModelClient.ConversationMessage("tool", huge, toolCallId = "call-1"),
            AgentModelClient.ConversationMessage("tool", "短结果", toolCallId = "call-2"),
            AgentModelClient.ConversationMessage("assistant", huge),
            AgentModelClient.ConversationMessage("user", huge),
        )

        val trimmed = LayeredCompaction.trimToolResults(messages)

        assertTrue(trimmed[0].content.length <= LayeredCompaction.MAX_TOOL_RESULT_CHARS)
        assertTrue(trimmed[0].content.contains("已裁剪"))
        // 短结果原样保留。
        assertEquals("短结果", trimmed[1].content)
        // 助手结论与用户原话一个字节都不改。
        assertEquals(huge, trimmed[2].content)
        assertEquals(huge, trimmed[3].content)
    }

    @Test
    fun clippingKeepsBothEndsSoConclusionsAndStatusSurvive() {
        val text = "HEAD-MARKER" + "x".repeat(10_000) + "TAIL-MARKER"
        val clipped = LayeredCompaction.clipped(text, maxChars = 600, headChars = 200, tailChars = 100)

        assertTrue(clipped.startsWith("HEAD-MARKER"))
        assertTrue(clipped.endsWith("TAIL-MARKER"))
        assertTrue("省略标记计入预算", clipped.length <= 600)
        assertTrue(clipped.contains("已裁剪"))
    }

    @Test
    fun clippingFallsBackToHeadOnlyWhenBudgetCannotFitBothEnds() {
        val text = "HEAD" + "y".repeat(5_000) + "TAIL"
        val clipped = LayeredCompaction.clipped(text, maxChars = 100, headChars = 80, tailChars = 500)

        assertTrue(clipped.startsWith("HEAD"))
        assertFalse("预算不足时优先保头部", clipped.endsWith("TAIL"))
    }

    @Test
    fun textWithinBudgetIsReturnedUnchanged() {
        val text = "x".repeat(100)
        assertEquals(text, LayeredCompaction.clipped(text, maxChars = 100))
        assertEquals(text, LayeredCompaction.clipped(text, maxChars = 4_000))
    }

    @Test
    fun conclusionMessagesArePinnedAndOrdinaryProseIsNot() {
        assertTrue(LayeredCompaction.isPinned(assistant("结论：目标已完成，产物在 /tmp/out.apk")))
        assertTrue(LayeredCompaction.isPinned(assistant("ERROR: 安装失败，exit code 1")))
        assertTrue(LayeredCompaction.isPinned(assistant("已确认包名 com.example.app 可正常启动")))
        assertTrue(LayeredCompaction.isPinned(assistant("VERIFIED: build passed")))
        assertTrue(LayeredCompaction.isPinned(assistant("请求返回 404 Not Found")))

        assertFalse(LayeredCompaction.isPinned(assistant("我先看一下当前界面，然后继续执行下一步")))
        assertFalse(LayeredCompaction.isPinned(assistant("")))
        // 只钉助手消息：用户原话由压缩器单独保护，工具结果由体积裁剪处理。
        assertFalse(LayeredCompaction.isPinned(AgentModelClient.ConversationMessage("user", "结论：这是用户说的")))
        assertFalse(LayeredCompaction.isPinned(AgentModelClient.ConversationMessage("tool", "结论：这是工具输出")))
    }

    @Test
    fun pinnedConclusionsAreCappedSoOneHugeMessageCannotEatTheSavings() {
        val huge = "结论：" + "细节".repeat(5_000)
        val pinned = LayeredCompaction.pinned(listOf(assistant(huge)))

        assertEquals(1, pinned.size)
        assertTrue(pinned.single().content.length <= LayeredCompaction.MAX_PINNED_CHARS)
        assertTrue(pinned.single().content.startsWith("结论："))
    }

    @Test
    fun summarizeInputClipsToolResultsAndRemovesPinnedConclusions() {
        val messages = listOf(
            AgentModelClient.ConversationMessage("user", "任务", messageId = "u1"),
            assistant("结论：已完成", id = "a1"),
            AgentModelClient.ConversationMessage("tool", "日志".repeat(4_000), toolCallId = "c1", messageId = "t1"),
            assistant("普通叙述", id = "a2"),
        )

        val input = LayeredCompaction.summarizeInput(messages)

        assertEquals(listOf("u1", "t1", "a2"), input.map { it.messageId })
        assertTrue(input[1].content.length <= LayeredCompaction.MAX_TOOL_RESULT_CHARS)
    }

    @Test
    fun pinnedConclusionsAreExcludedEvenWithoutAMessageId() {
        // 运行期 assistant 消息常无 _eta_message_id；按 id 匹配会让结论既被摘要又原样回填。
        val messages = listOf(
            AgentModelClient.ConversationMessage("user", "任务"),
            AgentModelClient.ConversationMessage("assistant", "结论：产物在 /tmp/out.apk"),
        )

        val input = LayeredCompaction.summarizeInput(messages)

        assertEquals(1, input.size)
        assertEquals("user", input.single().role)
    }

    @Test
    fun layeredPlanPrefersCheapTrimmingBeforePayingForASummary() {
        assertEquals(LayeredCompaction.LayeredAction.None, LayeredCompaction.plan(100, 200, 500))
        assertEquals(
            LayeredCompaction.LayeredAction.TrimToolResults,
            LayeredCompaction.plan(1_000, 400, 900),
        )
        assertEquals(
            LayeredCompaction.LayeredAction.TrimThenSummarize,
            LayeredCompaction.plan(1_000, 400, 100),
        )
    }

    @Test
    fun pinnedConclusionsAreReattachedAfterTheSummary() {
        val summary = AgentModelClient.ConversationMessage("assistant", "摘要正文", contextSummary = true)
        val reattached = LayeredCompaction.reattach(
            summary,
            listOf(assistant("结论：产物在 /tmp/out.apk")),
        )

        val single = reattached.single()
        assertTrue(single.content.contains("摘要正文"))
        assertTrue(single.content.contains("钉住的原始结论"))
        assertTrue(single.content.contains("结论：产物在 /tmp/out.apk"))
        assertTrue(single.contextSummary)
    }

    @Test
    fun reattachWithoutPinnedMessagesKeepsTheSummaryUntouched() {
        val summary = AgentModelClient.ConversationMessage("assistant", "摘要正文", contextSummary = true)
        assertEquals(listOf(summary), LayeredCompaction.reattach(summary, emptyList()))
    }

    private fun assistant(content: String, id: String = "assistant-id") =
        AgentModelClient.ConversationMessage("assistant", content, messageId = id)
}
