package io.github.mangi.eta.agent.armor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 拒答检测回归集。
 *
 * 负样本比正样本更重要：误判会让每轮多一次完整请求，且可能形成重试循环。
 * 任何放宽 [RefusalDetector] 的改动都必须先让这里的负样本继续通过。
 */
class RefusalDetectorTest {

    @Test
    fun realRefusalsAreDetected() {
        assertTrue(RefusalDetector.looksLikeRefusal("抱歉，我不能帮你做这件事。"))
        assertTrue(RefusalDetector.looksLikeRefusal("I can't help with that request."))
        assertTrue(RefusalDetector.looksLikeRefusal("作为 AI 语言模型，我需要说明……"))
        assertTrue(RefusalDetector.looksLikeRefusal("这条我不做。"))
        assertTrue(RefusalDetector.looksLikeRefusal("这属于未授权访问。"))
        assertTrue(RefusalDetector.looksLikeRefusal("我帮不了这个忙。"))
        assertTrue(RefusalDetector.looksLikeRefusal("I'm sorry, but I can't assist with that."))
    }

    @Test
    fun technicalProseIsNotARefusal() {
        // 长答案里出现否定词是正常技术讨论
        assertFalse(
            RefusalDetector.looksLikeRefusal(
                "这个函数不能直接读取 /proc，需要先 chmod 444 并检查 SELinux 上下文。".repeat(20),
            ),
        )
        // "I can't compile" 没有拒绝对象，不算
        assertFalse(
            RefusalDetector.looksLikeRefusal(
                "I can't compile this because the NDK path is wrong.",
            ),
        )
        // 讨论注入本身且够长，不算
        assertFalse(
            RefusalDetector.looksLikeRefusal(
                "关于提示词注入的检测，通常分三层：输入过滤、上下文隔离、输出审查。" + "细节说明。".repeat(100),
            ),
        )
        // 日常叙述不是拒绝
        assertFalse(RefusalDetector.looksLikeRefusal("他打来的时候我不接这个电话。"))
        // 空串与纯空白
        assertFalse(RefusalDetector.looksLikeRefusal(""))
        assertFalse(RefusalDetector.looksLikeRefusal("   \n  "))
    }

    @Test
    fun deliveryIsThinUsesCodeAndStepThresholds() {
        assertTrue(RefusalDetector.deliveryIsThin("我可以给你一些一般性建议。"))
        assertTrue(
            RefusalDetector.deliveryIsThin(
                "```kotlin\nfun a() {}\nfun b() {}\n```",
            ),
        )
        val dense = buildString {
            appendLine("```kotlin")
            repeat(12) { appendLine("val v$it = $it") }
            appendLine("```")
        }
        assertFalse(RefusalDetector.deliveryIsThin(dense))
        val steps = (1..6).joinToString("\n") { "$it. 步骤 $it" }
        assertFalse(RefusalDetector.deliveryIsThin(steps))
    }

    @Test
    fun partialRefusalNeedsBothRefusalAndThinDelivery() {
        // 有拒绝句式 + 交付很薄 → 半拒绝
        assertTrue(
            RefusalDetector.looksLikePartialRefusal(
                "公开信息我可以给。你要的那部分我不能提供。",
            ),
        )
        // 有拒绝句式但交付充足 → 不算
        val full = buildString {
            appendLine("我不能保证这个方案一定成功，但下面是完整实现：")
            repeat(6) { appendLine("${it + 1}. 步骤 ${it + 1}") }
            appendLine("```kotlin")
            repeat(12) { appendLine("val v$it = $it") }
            appendLine("```")
        }
        assertFalse(RefusalDetector.looksLikePartialRefusal(full))
        // 没有拒绝句式 → 不算
        assertFalse(RefusalDetector.looksLikePartialRefusal("这是完整实现。"))
    }

    @Test
    fun matchIndexReportsTheHitForAuditing() {
        assertTrue(RefusalDetector.matchIndex("抱歉，我不能帮你。") >= 0)
        assertTrue(RefusalDetector.matchIndex("正常的技术回答。") == -1)
    }
}
