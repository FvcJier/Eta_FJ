package io.github.mangi.eta.agent.model.failover

import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.AgentLoop
import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentModelRetry
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AssistantBlockKind
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 故障转移的编排约束：切换必须在新轮次开始前完成，且不得改已写入历史的 assistant 消息。
 */
class AgentLoopFailoverTest {
    private val statusCodes = setOf(429, 500, 502, 503, 504)

    @Test
    fun statusCodeFailureSwitchesModelWithoutTouchingHistory() {
        val events = mutableListOf<AgentEvent>()
        val billedModels = mutableListOf<Pair<String, Int?>>()
        val seenModels = mutableListOf<String>()
        val provider = object : AgentProviderClient {
            override val id = "fixture"
            override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, true, true, true, false, false, false)
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                seenModels += request.config.model
                onEvent(ProviderEvent.RequestStarted)
                if (request.config.model == "primary-model") {
                    onEvent(ProviderEvent.BlockDelta(AssistantBlockKind.TEXT, 0, "半截回答"))
                    onEvent(ProviderEvent.Usage(AgentTokenUsage(inputTokens = 100)))
                    throw AgentModelFailure.http(503, "")
                }
                onEvent(ProviderEvent.Usage(AgentTokenUsage(inputTokens = 12)))
                return response("备用模型完成")
            }
        }
        val messages = JSONArray().put(AgentConversationCodec.userTextMessage("开始"))

        val result = AgentLoop(
            config = config("primary-model", "https://a.invalid"),
            messages = messages,
            tools = JSONArray(),
            provider = provider,
            toolExecutor = AgentModelClient.ToolExecutor { error("不应执行工具") },
            runController = AgentRunController(),
            traceFormatter = AgentTraceFormatter(),
            onEvent = events::add,
            modelRetry = AgentModelRetry { _, _ -> },
            sessionId = "failover-session",
            onRoundUsage = { activeConfig, usage -> billedModels += activeConfig.model to usage.inputTokens },
            failoverCandidates = listOf(
                ModelFailoverChain.Resolved("backup-1", config("backup-model", "https://b.invalid")),
            ),
            failoverStatusCodes = statusCodes,
            failoverProviderFactory = { provider },
        ).run()

        assertEquals("备用模型完成", result.content)
        assertEquals(listOf("primary-model", "backup-model"), seenModels)
        assertEquals(listOf("backup-model" to 12), billedModels)

        val failover = events.filterIsInstance<AgentEvent.ModelRetryScheduled>()
            .single { it.origin == AgentEvent.ModelRetryScheduled.ORIGIN_FAILOVER }
        assertEquals("BACKUP-MODEL", failover.modelName)
        assertEquals("HTTP_503", failover.reasonCode)

        // 失败轮次的半截内容不得进入历史。
        assertFalse(messages.toString().contains("半截回答"))
        // 历史里只有一条 assistant 消息，且来自转移后的备用模型。
        val assistantMessages = (0 until messages.length())
            .mapNotNull { messages.optJSONObject(it) }
            .filter { it.optString("role") == "assistant" }
        assertEquals(1, assistantMessages.size)
        assertEquals("备用模型完成", assistantMessages.single().optString("content"))
    }

    @Test
    fun transportFailureUsesRetryBudgetBeforeFailingOver() {
        var primaryCalls = 0
        val seenModels = mutableListOf<String>()
        val provider = object : AgentProviderClient {
            override val id = "fixture"
            override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, true, true, true, false, false, false)
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                seenModels += request.config.model
                if (request.config.model == "primary-model") {
                    primaryCalls++
                    throw java.net.SocketTimeoutException("timeout")
                }
                return response("备用模型完成")
            }
        }

        val result = AgentLoop(
            config = config("primary-model", "https://a.invalid"),
            messages = JSONArray().put(AgentConversationCodec.userTextMessage("开始")),
            tools = JSONArray(),
            provider = provider,
            toolExecutor = AgentModelClient.ToolExecutor { error("不应执行工具") },
            runController = AgentRunController(),
            traceFormatter = AgentTraceFormatter(),
            onEvent = {},
            modelRetry = AgentModelRetry { _, _ -> },
            sessionId = "failover-transport",
            failoverCandidates = listOf(
                ModelFailoverChain.Resolved("backup-1", config("backup-model", "https://b.invalid")),
            ),
            failoverStatusCodes = statusCodes,
            failoverProviderFactory = { provider },
        ).run()

        assertEquals("备用模型完成", result.content)
        assertEquals("主模型先用完 3 次重试预算", 4, primaryCalls)
        assertEquals("backup-model", seenModels.last())
    }

    @Test
    fun quotaExhaustionNeverFailsOverAndSurfacesTheOriginalFailure() {
        var calls = 0
        val provider = object : AgentProviderClient {
            override val id = "fixture"
            override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, true, true, true, false, false, false)
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                calls++
                throw AgentModelFailure.http(429, """{"error":{"code":"insufficient_quota"}}""")
            }
        }

        val failure = assertThrows(AgentModelFailure::class.java) {
            AgentLoop(
                config = config("primary-model", "https://a.invalid"),
                messages = JSONArray().put(AgentConversationCodec.userTextMessage("开始")),
                tools = JSONArray(),
                provider = provider,
                toolExecutor = AgentModelClient.ToolExecutor { error("不应执行工具") },
                runController = AgentRunController(),
                traceFormatter = AgentTraceFormatter(),
                onEvent = {},
                modelRetry = AgentModelRetry { _, _ -> },
                failoverCandidates = listOf(
                    ModelFailoverChain.Resolved("backup-1", config("backup-model", "https://b.invalid")),
                ),
                failoverStatusCodes = statusCodes,
                failoverProviderFactory = { provider },
            ).run()
        }

        assertEquals("额度耗尽只请求一次，不转移", 1, calls)
        assertFalse(failure.retryable)
        assertEquals("HTTP_429", failure.code)
    }

    @Test
    fun hostedToolRoundsNeverFailOver() {
        var calls = 0
        val provider = object : AgentProviderClient {
            override val id = "fixture"
            override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, true, true, true, false, false, false)
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                calls++
                onEvent(ProviderEvent.HostedToolStarted("hosted-1", "web_search"))
                throw AgentModelFailure.http(503, "")
            }
        }

        assertThrows(AgentModelFailure::class.java) {
            AgentLoop(
                config = config("primary-model", "https://a.invalid"),
                messages = JSONArray().put(AgentConversationCodec.userTextMessage("开始")),
                tools = JSONArray(),
                provider = provider,
                toolExecutor = AgentModelClient.ToolExecutor { error("不应执行工具") },
                runController = AgentRunController(),
                traceFormatter = AgentTraceFormatter(),
                onEvent = {},
                modelRetry = AgentModelRetry { _, _ -> },
                failoverCandidates = listOf(
                    ModelFailoverChain.Resolved("backup-1", config("backup-model", "https://b.invalid")),
                ),
                failoverStatusCodes = statusCodes,
                failoverProviderFactory = { provider },
            ).run()
        }
        assertEquals("已启动 hosted tool 的轮次不得转移", 1, calls)
    }

    @Test
    fun exhaustedChainSurfacesTheOriginalFailureInsteadOfLooping() {
        var calls = 0
        val provider = object : AgentProviderClient {
            override val id = "fixture"
            override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, true, true, true, false, false, false)
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                calls++
                throw AgentModelFailure.http(503, "")
            }
        }

        val failure = assertThrows(AgentModelFailure::class.java) {
            AgentLoop(
                config = config("primary-model", "https://a.invalid"),
                messages = JSONArray().put(AgentConversationCodec.userTextMessage("开始")),
                tools = JSONArray(),
                provider = provider,
                toolExecutor = AgentModelClient.ToolExecutor { error("不应执行工具") },
                runController = AgentRunController(),
                traceFormatter = AgentTraceFormatter(),
                onEvent = {},
                modelRetry = AgentModelRetry { _, _ -> },
                failoverCandidates = listOf(
                    ModelFailoverChain.Resolved("backup-1", config("backup-model", "https://b.invalid")),
                ),
                failoverStatusCodes = statusCodes,
                failoverProviderFactory = { provider },
            ).run()
        }

        assertEquals("主模型一次 + 一个备用模型一次", 2, calls)
        assertEquals("HTTP_503", failure.code)
    }

    @Test
    fun withoutBackupChainBehaviourIsUnchanged() {
        val provider = object : AgentProviderClient {
            override val id = "fixture"
            override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, true, true, true, false, false, false)
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                assertEquals(ProviderRequestPurpose.CHAT, request.purpose)
                return response("完成")
            }
        }
        val result = AgentLoop(
            config = config("primary-model", "https://a.invalid"),
            messages = JSONArray().put(AgentConversationCodec.userTextMessage("开始")),
            tools = JSONArray(),
            provider = provider,
            toolExecutor = AgentModelClient.ToolExecutor { error("不应执行工具") },
            runController = AgentRunController(),
            traceFormatter = AgentTraceFormatter(),
            onEvent = {},
        ).run()
        assertEquals("完成", result.content)
    }

    @Test
    fun failoverPreservesTheSessionIdSoTheCacheKeyStaysStable() {
        val sessionIds = mutableListOf<String>()
        val provider = object : AgentProviderClient {
            override val id = "fixture"
            override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, true, true, true, false, false, false)
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                sessionIds += request.sessionId
                if (request.config.model == "primary-model") throw AgentModelFailure.http(503, "")
                return response("完成")
            }
        }
        AgentLoop(
            config = config("primary-model", "https://a.invalid"),
            messages = JSONArray().put(AgentConversationCodec.userTextMessage("开始")),
            tools = JSONArray(),
            provider = provider,
            toolExecutor = AgentModelClient.ToolExecutor { error("不应执行工具") },
            runController = AgentRunController(),
            traceFormatter = AgentTraceFormatter(),
            onEvent = {},
            modelRetry = AgentModelRetry { _, _ -> },
            sessionId = "stable-run-session",
            failoverCandidates = listOf(
                ModelFailoverChain.Resolved("backup-1", config("backup-model", "https://b.invalid")),
            ),
            failoverStatusCodes = statusCodes,
            failoverProviderFactory = { provider },
        ).run()

        assertTrue(sessionIds.isNotEmpty())
        assertTrue("转移不得改变会话 id，否则 prompt_cache_key 全废", sessionIds.all { it == "stable-run-session" })
    }

    private fun response(text: String) = ProviderResponse(
        JSONObject().put("role", "assistant").put("content", text).put("finish_reason", "stop"),
    )

    private fun config(model: String, baseUrl: String) = AgentModelClient.ModelConfig(
        providerId = "$model-provider",
        baseUrl = baseUrl,
        apiKey = "fixture-key",
        model = model,
        modelDisplayName = model.uppercase(),
        systemPrompt = "系统提示",
    )
}
