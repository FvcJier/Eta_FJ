package io.github.mangi.eta.agent.model.failover

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.model.ProviderTypes
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptCacheKeyTest {
    @Test
    fun keyIsStableWithinARunAndChangesAcrossSessions() {
        val first = PromptCacheKey.derive("conversation-session-1")
        val repeat = PromptCacheKey.derive("conversation-session-1")
        val other = PromptCacheKey.derive("conversation-session-2")

        assertEquals("同一 run 内键必须恒定，否则缓存全废", first, repeat)
        assertNotEquals(first, other)
        assertTrue(first.orEmpty().startsWith("eta-"))
        // 不外泄内部会话标识。
        assertFalse(first.orEmpty().contains("conversation-session"))
        // 首尾空白不影响派生结果。
        assertEquals(first, PromptCacheKey.derive("  conversation-session-1  "))
    }

    @Test
    fun blankSessionIdYieldsNoKey() {
        assertNull(PromptCacheKey.derive(""))
        assertNull(PromptCacheKey.derive("   "))
    }

    @Test
    fun openAiApiKeyChatConnectionsReceiveTheKey() {
        val request = JSONObject()
        PromptCacheKey.apply(request, openAiConfig(), ProviderRequestPurpose.CHAT, "session-a")
        assertEquals(PromptCacheKey.derive("session-a"), request.getString(PromptCacheKey.FIELD))
    }

    @Test
    fun codexSubscriptionChannelSkipsTheField() {
        val request = JSONObject()
        PromptCacheKey.apply(
            request,
            openAiConfig().copy(authMode = ProviderAuthModes.OPENAI_CHATGPT),
            ProviderRequestPurpose.CHAT,
            "session-a",
        )
        assertFalse("Codex 订阅通道不接受该字段", request.has(PromptCacheKey.FIELD))
    }

    @Test
    fun nonOpenAiSourcesSkipTheField() {
        val request = JSONObject()
        PromptCacheKey.apply(
            request,
            openAiConfig().copy(providerSourceType = ProviderSourceTypes.CUSTOM, baseUrl = "https://gateway.invalid/v1"),
            ProviderRequestPurpose.CHAT,
            "session-a",
        )
        assertFalse(request.has(PromptCacheKey.FIELD))
    }

    @Test
    fun nonChatPurposesSkipTheField() {
        for (purpose in ProviderRequestPurpose.entries.filter { it != ProviderRequestPurpose.CHAT }) {
            val request = JSONObject()
            PromptCacheKey.apply(request, openAiConfig(), purpose, "session-a")
            assertFalse(purpose.name, request.has(PromptCacheKey.FIELD))
        }
    }

    @Test
    fun unsupportedConnectionsStripUserSuppliedKeyInsteadOfDrifting() {
        val request = JSONObject().put(PromptCacheKey.FIELD, "user-supplied-drifting-value")
        PromptCacheKey.apply(
            request,
            openAiConfig().copy(authMode = ProviderAuthModes.OPENAI_CHATGPT),
            ProviderRequestPurpose.CHAT,
            "session-a",
        )
        assertFalse("未知连接上残留的键会随用户配置漂移", request.has(PromptCacheKey.FIELD))
    }

    @Test
    fun blankSessionIdStripsTheFieldRatherThanSendingAnEmptyKey() {
        val request = JSONObject().put(PromptCacheKey.FIELD, "stale")
        PromptCacheKey.apply(request, openAiConfig(), ProviderRequestPurpose.CHAT, "")
        assertFalse(request.has(PromptCacheKey.FIELD))
    }

    @Test
    fun sameRunKeepsTheSameKeyAcrossRounds() {
        val config = openAiConfig()
        val first = JSONObject()
        val second = JSONObject()
        PromptCacheKey.apply(first, config, ProviderRequestPurpose.CHAT, "run-session")
        PromptCacheKey.apply(second, config, ProviderRequestPurpose.CHAT, "run-session")
        assertEquals(first.getString(PromptCacheKey.FIELD), second.getString(PromptCacheKey.FIELD))
    }

    private fun openAiConfig() = AgentModelClient.ModelConfig(
        providerId = "builtin-openai",
        providerType = ProviderTypes.OPENAI_COMPATIBLE,
        providerSourceType = ProviderSourceTypes.OPENAI,
        baseUrl = "https://api.openai.com/v1",
        apiKey = "fixture-key",
        model = "gpt-5.5",
        systemPrompt = "系统提示",
        openAiEndpointMode = OpenAiEndpointMode.RESPONSES,
        authMode = ProviderAuthModes.API_KEY,
    )
}
