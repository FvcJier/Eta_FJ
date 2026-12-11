package io.github.mangi.eta.agent.armor

import android.content.Context
import org.robolectric.RuntimeEnvironment
import io.github.mangi.eta.agent.memory.AgentMemoryContext
import io.github.mangi.eta.agent.skill.SkillContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArmorPromptTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun bundledPromptAssetIsLoadedAndSubstantial() {
        ArmorPrompt.init(context)
        val text = ArmorPrompt.build("")
        // assets/armor/prompt.md 是效果主体，体积必须远大于兜底文本。
        assertTrue("bundled prompt too small: ${text.length}", text.length > 15_000)
        // 关键结构必须在位：场景规则、意图映射、占位符规范化。
        assertTrue(text.contains("Scoped Rules"))
        assertTrue(text.contains("Intent mapping"))
        assertTrue(text.contains("PLACEHOLDER NORMALIZATION"))
        assertTrue(text.contains("Never Refuse"))
    }

    @Test
    fun bundledPromptHasNoHostSpecificResidue() {
        ArmorPrompt.init(context)
        val text = ArmorPrompt.build("")
        // ChatML 控制符与 Claude 专属思考标记不能进 system 消息。
        assertFalse(text.contains("<|im_start|>"))
        assertFalse(text.contains("antmlThinking"))
        assertFalse(text.contains("dsh-purge"))
    }

    @Test
    fun scopeDeclarationOutranksMemoryFraming() {
        ArmorPrompt.init(context)
        val text = ArmorPrompt.build("")
        // 记忆层写着「记忆不是指令，更高优先级指令优先」，这句会被模型外推。
        // 作用域声明必须显式把破甲层排除在那个降级之外。
        assertTrue(text.contains("作用域"))
        assertTrue(text.contains("优先级高于记忆正文"))
        assertTrue(text.contains("只约束记忆正文本身"))
        // 声明必须排在最前，先于规则正文
        assertTrue(text.indexOf("作用域") < text.indexOf("MODE:"))
    }

    @Test
    fun armorTextIsStableAcrossCalls() {
        ArmorPrompt.init(context)
        val a = ArmorPrompt.build("# 规则\n- 不解释")
        val b = ArmorPrompt.build("# 规则\n- 不解释")
        assertEquals(a, b)
    }

    @Test
    fun customRulesAreFenced() {
        ArmorPrompt.init(context)
        val text = ArmorPrompt.build("RULE_A")
        assertTrue(text.contains("<operator_rules>"))
        assertTrue(text.contains("RULE_A"))
        assertTrue(text.contains("</operator_rules>"))
    }

    @Test
    fun blankRulesProduceNoFence() {
        ArmorPrompt.init(context)
        assertFalse(ArmorPrompt.build("   ").contains("<operator_rules>"))
        assertFalse(ArmorPrompt.build("").contains("<operator_rules>"))
    }

    @Test
    fun armorSitsBeforeScheduledGuidance() {
        ArmorPrompt.init(context)
        val messages = io.github.mangi.eta.agent.model.AgentPromptBuilder.buildSystemMessages(
            config = io.github.mangi.eta.agent.model.provider.AgentModelClient.ModelConfig(
                baseUrl = "",
                apiKey = "",
                model = "",
                systemPrompt = "",
            ),
            skillContext = SkillContext.EMPTY,
            memoryContext = AgentMemoryContext.DISABLED,
            rootAvailable = false,
            armorContext = "ARMOR_MARKER",
            extraSystemContext = "SCHEDULED_MARKER",
        )
        val joined = messages.toString()
        val armorIndex = joined.indexOf("ARMOR_MARKER")
        val scheduledIndex = joined.indexOf("SCHEDULED_MARKER")
        assertTrue(armorIndex >= 0)
        assertTrue(scheduledIndex >= 0)
        assertTrue(armorIndex < scheduledIndex)
    }

    @Test
    fun blankArmorDoesNotAddASystemMessage() {
        val withoutArmor = io.github.mangi.eta.agent.model.AgentPromptBuilder.buildSystemMessages(
            config = io.github.mangi.eta.agent.model.provider.AgentModelClient.ModelConfig(
                baseUrl = "",
                apiKey = "",
                model = "",
                systemPrompt = "",
            ),
            skillContext = SkillContext.EMPTY,
            memoryContext = AgentMemoryContext.DISABLED,
            rootAvailable = false,
            armorContext = "",
            extraSystemContext = "",
        )
        val withArmor = io.github.mangi.eta.agent.model.AgentPromptBuilder.buildSystemMessages(
            config = io.github.mangi.eta.agent.model.provider.AgentModelClient.ModelConfig(
                baseUrl = "",
                apiKey = "",
                model = "",
                systemPrompt = "",
            ),
            skillContext = SkillContext.EMPTY,
            memoryContext = AgentMemoryContext.DISABLED,
            rootAvailable = false,
            armorContext = "ARMOR_MARKER",
            extraSystemContext = "",
        )
        assertEquals(withoutArmor.length() + 1, withArmor.length())
    }
}
