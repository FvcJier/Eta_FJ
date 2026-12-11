package io.github.mangi.eta.config

import android.content.SharedPreferences
import io.github.mangi.eta.data.model.ReasoningEffort
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrefsDefaultsTest {
    /**
     * 已有开关的默认值必须逐项稳定；新增开关只断言「存在且默认值符合设计」，
     * 这样以后再加键不用改这个测试，同时仍能拦住默认值被误改。
     */
    @Test
    fun defaultsMatchRecommendedInitialSettings() {
        val expected = mapOf(
            Prefs.Keys.POWER_KEY_TAKEOVER to false,
            Prefs.Keys.ASSISTANT_AUTO_CONFIG to false,
            Prefs.Keys.GESTURE_BAR_CIRCLE_TO_SEARCH to true,
            Prefs.Keys.DOUBLE_FINGER_CIRCLE_TO_SEARCH to false,
            Prefs.Keys.AGENT_TERMINAL_TOOLS to true,
            Prefs.Keys.AGENT_BROWSER_TOOLS to true,
            Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS to true,
            Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS to true,
            Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS to true,
            Prefs.Keys.AGENT_THINKING_ENABLED to true,
            Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED to true,
            Prefs.Keys.AGENT_SUBAGENT_ENABLED to true,
            Prefs.Keys.AGENT_VIRTUAL_DISPLAY_ENABLED to true,
            Prefs.Keys.AGENT_KEEP_SCREEN_ON_ENABLED to true,
            Prefs.Keys.AGENT_ARMOR_ENABLED to true,
            Prefs.Keys.AGENT_ARMOR_RETRY_ENABLED to true,
        )
        expected.forEach { (key, value) ->
            assertEquals("默认值被改动：$key", value, Prefs.Keys.BOOLEAN_DEFAULTS[key])
        }
        // v4.1 新增开关：默认行为必须是「不改变现有体验」的那一档。
        assertEquals(true, Prefs.Keys.BOOLEAN_DEFAULTS[Prefs.Keys.AGENT_FAILOVER_ENABLED])
        assertEquals(true, Prefs.Keys.BOOLEAN_DEFAULTS[Prefs.Keys.AGENT_PROMPT_CACHE_KEY_ENABLED])
        assertEquals(false, Prefs.Keys.BOOLEAN_DEFAULTS[Prefs.Keys.AGENT_MEMORY_EXTRACT_ENABLED])
        assertEquals(true, Prefs.Keys.BOOLEAN_DEFAULTS[Prefs.Keys.AGENT_MEMORY_REQUIRE_CONFIRM])
        assertEquals(false, Prefs.Keys.BOOLEAN_DEFAULTS[Prefs.Keys.APP_LOCK_ENABLED])
        assertEquals(true, Prefs.Keys.BOOLEAN_DEFAULTS[Prefs.Keys.EGRESS_CONFIRM_ENABLED])
        assertEquals(true, Prefs.Keys.BOOLEAN_DEFAULTS[Prefs.Keys.AGENT_VIDEO_INPUT_ENABLED])
        assertEquals(true, Prefs.Keys.BOOLEAN_DEFAULTS[Prefs.Keys.AGENT_ATTACHMENT_PARSER_ENABLED])
        assertEquals(false, Prefs.Keys.BOOLEAN_DEFAULTS[Prefs.Keys.WAKE_WORD_ENABLED])
        assertFalse(
            Prefs.Keys.BOOLEAN_DEFAULTS.containsKey(Prefs.Keys.POWER_KEY_ASSISTANT_TARGET),
        )
    }

    /**
     * LOCAL_AGENT_KEYS 必须是 BOOLEAN_DEFAULTS 的子集：进了 defaults 却没进 localAgent，
     * 开关会落到 remote preferences，在没有 Xposed 的设备上读不到。
     */
    @Test
    fun localAgentKeysMatchRuntimeOwnedSettings() {
        val expected = setOf(
            Prefs.Keys.AGENT_TERMINAL_TOOLS,
            Prefs.Keys.AGENT_BROWSER_TOOLS,
            Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS,
            Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS,
            Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS,
            Prefs.Keys.AGENT_THINKING_ENABLED,
            Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED,
            Prefs.Keys.AGENT_SUBAGENT_ENABLED,
            Prefs.Keys.AGENT_VIRTUAL_DISPLAY_ENABLED,
            Prefs.Keys.AGENT_KEEP_SCREEN_ON_ENABLED,
            Prefs.Keys.AGENT_ARMOR_ENABLED,
            Prefs.Keys.AGENT_ARMOR_RETRY_ENABLED,
        )
        expected.forEach { key ->
            assertTrue("开关必须属于 localAgent：$key", key in Prefs.Keys.LOCAL_AGENT_KEYS)
        }
        // v4.1 新增的运行时开关同样必须走 localAgent。
        listOf(
            Prefs.Keys.AGENT_FAILOVER_ENABLED,
            Prefs.Keys.AGENT_PROMPT_CACHE_KEY_ENABLED,
            Prefs.Keys.AGENT_MEMORY_EXTRACT_ENABLED,
            Prefs.Keys.AGENT_MEMORY_REQUIRE_CONFIRM,
            Prefs.Keys.APP_LOCK_ENABLED,
            Prefs.Keys.EGRESS_CONFIRM_ENABLED,
            Prefs.Keys.AGENT_VIDEO_INPUT_ENABLED,
            Prefs.Keys.AGENT_ATTACHMENT_PARSER_ENABLED,
            Prefs.Keys.WAKE_WORD_ENABLED,
        ).forEach { key ->
            assertTrue("v4.1 开关必须属于 localAgent：$key", key in Prefs.Keys.LOCAL_AGENT_KEYS)
        }
        // 反向约束：localAgent 里的**布尔开关**必须在 defaults 里有默认值，否则 isEnabled 的 fallback 不可控。
        // 非布尔键（JSON 列表、整数、长整型）有自己的读取器，不走 BOOLEAN_DEFAULTS。
        val booleanLocalKeys = Prefs.Keys.LOCAL_AGENT_KEYS - NON_BOOLEAN_LOCAL_KEYS
        booleanLocalKeys.forEach { key ->
            assertTrue("localAgent 布尔键必须有默认值：$key", Prefs.Keys.BOOLEAN_DEFAULTS.containsKey(key))
        }
        NON_BOOLEAN_LOCAL_KEYS.forEach { key ->
            assertFalse("非布尔键不应出现在 BOOLEAN_DEFAULTS：$key", Prefs.Keys.BOOLEAN_DEFAULTS.containsKey(key))
        }
    }

    private companion object {
        /** 走 String / Int / Long 读取器的 localAgent 键，不参与布尔默认值表。 */
        val NON_BOOLEAN_LOCAL_KEYS = setOf(
            Prefs.Keys.AGENT_FAILOVER_CHAIN_JSON,
            Prefs.Keys.AGENT_FAILOVER_STATUS_JSON,
            Prefs.Keys.AGENT_BUDGET_MICROS,
            Prefs.Keys.AGENT_BUDGET_PERIOD,
            Prefs.Keys.AGENT_BUDGET_ACTION,
            Prefs.Keys.AGENT_MEMORY_MAX_INJECT,
            Prefs.Keys.APP_LOCK_GRACE_SECONDS,
            Prefs.Keys.EGRESS_ALLOWLIST_JSON,
        )
    }

    @Test
    fun defaultReasoningEffortFallsBackFromMissingOffOrUnknownValues() {
        assertEquals(ReasoningEffort.DEFAULT, Prefs.defaultReasoningEffort(null))
        assertEquals(ReasoningEffort.DEFAULT, Prefs.defaultReasoningEffort(stringPreferences(null)))
        assertEquals(ReasoningEffort.DEFAULT, Prefs.defaultReasoningEffort(stringPreferences("off")))
        assertEquals(ReasoningEffort.DEFAULT, Prefs.defaultReasoningEffort(stringPreferences("none")))
        assertEquals(ReasoningEffort.DEFAULT, Prefs.defaultReasoningEffort(stringPreferences("unknown")))
        assertEquals(ReasoningEffort.LOW, Prefs.defaultReasoningEffort(stringPreferences("low")))
        assertEquals(ReasoningEffort.HIGH, Prefs.defaultReasoningEffort(stringPreferences("HIGH")))
        assertEquals(ReasoningEffort.MAX, Prefs.defaultReasoningEffort(stringPreferences("max")))
    }

    private fun stringPreferences(value: String?): SharedPreferences =
        Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { proxy, method, arguments ->
            when (method.name) {
                "getString" -> {
                    val key = arguments?.get(0) as String
                    if (key == Prefs.Keys.AGENT_DEFAULT_REASONING_EFFORT) value else arguments[1]
                }
                "equals" -> proxy === arguments?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "StringSharedPreferences"
                else -> error("Unexpected SharedPreferences method: ${method.name}")
            }
        } as SharedPreferences
}
