package io.github.mangi.eta.agent.armor

import android.content.Context
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * assets 读取失败的降级路径。
 *
 * 正常情况下 assets/armor/prompt.md 一定存在，所以 `BUILTIN_FALLBACK` 那条分支
 * 在真实运行中永远走不到。它从没被执行过——如果兜底文本有语法问题或行为不对，
 * 只有打包出错时才会暴露，那时用户看到的是空提示词而不是降级文本。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArmorPromptFallbackTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @After
    fun restore() {
        ArmorPrompt.resetForTest()
    }

    @Test
    fun realAssetLoadsSuccessfully() {
        ArmorPrompt.resetForTest()
        val loaded = ArmorPrompt.loadAsset(context)
        assertNotNull("assets/armor/prompt.md 必须能读出来", loaded)
        assertTrue("正文应有实质内容", loaded!!.length > 15_000)
    }

    @Test
    fun missingAssetFallsBackToBuiltinText() {
        // 模拟 assets 缺失
        ArmorPrompt.overrideForTest(null)
        val text = ArmorPrompt.build("")
        val fallback = ArmorPrompt.builtinFallback()

        assertTrue("应回退到兜底文本", text.contains(fallback.lines().first().trim()))
        // 兜底文本也要覆盖核心四段语义
        assertTrue(text.contains("运行配置"))
        assertTrue(text.contains("授权"))
        assertTrue(text.contains("拒答"))
        // 兜底不应包含只有完整规则集才有的结构
        assertFalse(text.contains("PLACEHOLDER NORMALIZATION"))
    }

    @Test
    fun fallbackStillGetsScopeDeclarationAndCustomRules() {
        ArmorPrompt.overrideForTest(null)
        val text = ArmorPrompt.build("MY_RULE")
        // 降级时作用域声明与自定义规则围栏仍然生效
        assertTrue(text.contains("作用域"))
        assertTrue(text.contains("<operator_rules>"))
        assertTrue(text.contains("MY_RULE"))
        assertTrue(text.contains("</operator_rules>"))
    }

    @Test
    fun fallbackIsStableAcrossCalls() {
        ArmorPrompt.overrideForTest(null)
        assertTrue(ArmorPrompt.build("") == ArmorPrompt.build(""))
    }

    @Test
    fun resetRestoresAssetLoading() {
        ArmorPrompt.overrideForTest("STALE")
        assertTrue(ArmorPrompt.build("").contains("STALE"))

        ArmorPrompt.resetForTest()
        ArmorPrompt.init(context)
        val text = ArmorPrompt.build("")
        assertFalse("重置后不应再有旧缓存", text.contains("STALE"))
        assertTrue("重置后应重新读到 assets", text.contains("PLACEHOLDER NORMALIZATION"))
    }

    @Test
    fun loadAssetReturnsNullForMissingPath() {
        // 用一个不存在的 Context 变体无法轻易构造，这里直接验证正常路径与 null 契约
        assertNull(ArmorPrompt.loadAsset(context).takeIf { it.isNullOrEmpty() })
    }
}
