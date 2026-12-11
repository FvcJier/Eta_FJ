package io.github.mangi.eta.agent.model.failover

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ReasoningEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class ModelFailoverTest {
    private val statusCodes = setOf(429, 500, 502, 503, 504)

    @Test
    fun httpStatusIsParsedOnlyFromHttpClassifiedCodes() {
        assertEquals(429, ModelFailoverPolicy.httpStatus("HTTP_429"))
        assertEquals(503, ModelFailoverPolicy.httpStatus("HTTP_503"))
        assertNull(ModelFailoverPolicy.httpStatus("MODEL_TIMEOUT"))
        assertNull(ModelFailoverPolicy.httpStatus("HTTP_abc"))
        assertNull(ModelFailoverPolicy.httpStatus("PROVIDER_STREAM_ERROR"))
    }

    @Test
    fun configuredStatusCodesTriggerImmediateFailover() {
        for (status in statusCodes) {
            val failure = AgentModelFailure.http(status, "")
            assertTrue("$status 应立即转移", ModelFailoverPolicy.immediate(failure, statusCodes))
        }
        // 不在用户配置内的瞬时状态码仍走普通重试。
        assertFalse(ModelFailoverPolicy.immediate(AgentModelFailure.http(408, ""), statusCodes))
        assertFalse(ModelFailoverPolicy.immediate(AgentModelFailure.http(529, ""), statusCodes))
    }

    @Test
    fun quotaExhaustionIsPermanentAndNeverFailsOver() {
        val quota = AgentModelFailure.http(429, """{"error":{"code":"insufficient_quota"}}""")
        assertFalse("额度耗尽不可重试", quota.retryable)
        assertFalse(ModelFailoverPolicy.immediate(quota, statusCodes))
        assertFalse(ModelFailoverPolicy.afterRetries(quota))
        assertFalse(ModelFailoverPolicy.eligible(quota, statusCodes))

        val usageLimit = AgentModelFailure.http(503, """{"error":{"type":"usage_limit_reached"}}""")
        assertFalse(ModelFailoverPolicy.eligible(usageLimit, statusCodes))
    }

    @Test
    fun nonRetryableFailuresNeverFailOver() {
        for (status in listOf(400, 401, 403, 404)) {
            val failure = AgentModelFailure.http(status, "")
            assertFalse("$status 不应转移", ModelFailoverPolicy.eligible(failure, setOf(status)))
        }
        val auth = AgentModelFailure("PROVIDER_AUTH_FAILED", false, "认证失败")
        assertFalse(ModelFailoverPolicy.eligible(auth, setOf(401)))
        val overflow = AgentModelFailure("CONTEXT_OVERFLOW", false, "上下文溢出")
        assertFalse(ModelFailoverPolicy.eligible(overflow, statusCodes))
    }

    @Test
    fun transportFailuresWaitForRetryBudgetBeforeFailingOver() {
        val timeout = requireNotNull(AgentModelFailure.transport(SocketTimeoutException("timeout")))
        val connection = requireNotNull(AgentModelFailure.transport(IOException("reset")))
        for (failure in listOf(timeout, connection)) {
            assertTrue(failure.retryable)
            assertFalse("传输层失败不立即转移", ModelFailoverPolicy.immediate(failure, statusCodes))
            assertTrue("预算耗尽后转移", ModelFailoverPolicy.afterRetries(failure))
            assertTrue(ModelFailoverPolicy.eligible(failure, statusCodes))
        }
        // SSL 与协议错误不分类，AgentModelRetry 直接抛出，不进入转移判定。
        assertNull(AgentModelFailure.transport(javax.net.ssl.SSLHandshakeException("cert")))
        assertFalse(ModelFailoverPolicy.afterRetries(AgentModelFailure.incompleteStream("流中断")))
    }

    @Test
    fun emptyStatusCodesDisableImmediateFailover() {
        assertFalse(ModelFailoverPolicy.immediate(AgentModelFailure.http(429, ""), emptySet()))
    }

    @Test
    fun chainCandidatesAreTrimmedDedupedAndFiltered() {
        assertEquals(
            listOf("model-b", "model-c"),
            ModelFailoverChain.candidateIds(listOf(" model-b ", "", "model-c", "model-b", "  ")),
        )
        assertEquals(
            listOf("model-c"),
            ModelFailoverChain.candidateIds(listOf("model-b", "model-c"), excluded = setOf("model-b")),
        )
        assertTrue(ModelFailoverChain.candidateIds(emptyList()).isEmpty())
    }

    @Test
    fun failoverCursorWalksTheChainOnceWithoutGoingBack() {
        val failover = ModelFailover(
            listOf(
                resolved("primary-id", "primary-model", "https://a.invalid"),
                resolved("backup-1", "backup-model-1", "https://b.invalid"),
                resolved("backup-2", "backup-model-2", "https://c.invalid"),
            ),
        )
        assertEquals(3, failover.total)
        assertEquals(0, failover.attempted)
        assertFalse(failover.exhausted)

        val primary = config("primary-model", "https://a.invalid")
        val first = requireNotNull(failover.next(primary))
        assertEquals("backup-model-1", first.model)
        assertEquals(2, failover.attempted)

        val second = requireNotNull(failover.next(first))
        assertEquals("backup-model-2", second.model)
        assertEquals(3, failover.attempted)

        assertTrue(failover.exhausted)
        assertNull("链用尽后不再回退重试", failover.next(second))
    }

    @Test
    fun cursorSkipsCandidatesAlreadyRunningOnTheCurrentModel() {
        val failover = ModelFailover(
            listOf(
                resolved("primary-id", "primary-model", "https://a.invalid"),
                resolved("backup-1", "backup-model-1", "https://b.invalid"),
            ),
        )
        val primary = config("primary-model", "https://a.invalid")
        val switched = requireNotNull(failover.next(primary))
        assertEquals("backup-model-1", switched.model)
        assertEquals(2, failover.attempted)
    }

    @Test
    fun projectionKeepsPrimaryPromptAndToolSwitchesButTakesBackupEndpoint() {
        val primary = config("primary-model", "https://a.invalid").copy(
            systemPrompt = "主模型系统提示",
            terminalTools = true,
            browserTools = false,
            deviceDirectTools = false,
            deviceSensitiveReadTools = true,
            deviceSensitiveActionTools = true,
            subagentTools = true,
            autoCompactionEnabled = true,
            reasoningEffort = ReasoningEffort.HIGH,
            thinkingEnabled = true,
        )
        val backup = config("backup-model", "https://b.invalid").copy(
            systemPrompt = "备用模型自己的提示",
            terminalTools = false,
            browserTools = true,
            autoCompactionEnabled = false,
            apiKey = "backup-key",
            providerId = "backup-provider",
            reasoningCapabilities = ModelReasoningCapabilities(
                supportedEfforts = listOf(ReasoningEffort.LOW),
                canDisable = true,
            ),
        )

        val projected = ModelFailoverProjector.project(primary, backup)

        // 连接与模型换掉。
        assertEquals("backup-model", projected.model)
        assertEquals("https://b.invalid", projected.baseUrl)
        assertEquals("backup-key", projected.apiKey)
        assertEquals("backup-provider", projected.providerId)
        // 请求前缀不能变：系统提示与工具开关跟随主模型。
        assertEquals("主模型系统提示", projected.systemPrompt)
        assertTrue(projected.terminalTools)
        assertFalse(projected.browserTools)
        assertFalse(projected.deviceDirectTools)
        assertTrue(projected.deviceSensitiveReadTools)
        assertTrue(projected.deviceSensitiveActionTools)
        assertTrue(projected.subagentTools)
        assertTrue(projected.autoCompactionEnabled)
        // 思考档位按备用模型能力归一：HIGH 不被支持时落到最接近的低档。
        assertEquals(ReasoningEffort.LOW, projected.reasoningEffort)
        assertTrue(projected.thinkingEnabled)
    }

    @Test
    fun projectionNeverSendsAnUnsupportedEffortToTheBackupModel() {
        val primary = config("primary-model", "https://a.invalid").copy(
            reasoningEffort = ReasoningEffort.OFF,
            thinkingEnabled = false,
        )
        val mandatoryBackup = config("backup-model", "https://b.invalid").copy(
            reasoningCapabilities = ModelReasoningCapabilities(
                supportedEfforts = listOf(ReasoningEffort.HIGH),
                mandatory = true,
                canDisable = false,
            ),
        )
        val projected = ModelFailoverProjector.project(primary, mandatoryBackup)
        // 强制思考的备用模型不能收到 OFF。
        assertTrue(projected.thinkingEnabled)
        assertNotNull(projected.reasoningEffort)
        assertTrue(projected.reasoningEffort != ReasoningEffort.OFF)
    }

    @Test
    fun projectionWithoutCapabilitiesFollowsPrimaryOffSwitch() {
        val primary = config("primary-model", "https://a.invalid").copy(
            reasoningEffort = ReasoningEffort.OFF,
            thinkingEnabled = false,
        )
        val backup = config("backup-model", "https://b.invalid")
        val projected = ModelFailoverProjector.project(primary, backup)
        assertEquals(ReasoningEffort.OFF, projected.reasoningEffort)
        assertFalse(projected.thinkingEnabled)
    }

    @Test
    fun signalCarriesTheOriginalFailureForTheCaller() {
        val failure = AgentModelFailure.http(503, "")
        val signal = ModelFailoverSignal(failure)
        assertEquals(failure, signal.failure)
        assertEquals(failure.message, signal.message)
    }

    private fun resolved(localId: String, model: String, baseUrl: String) = ModelFailoverChain.Resolved(
        modelId = localId,
        config = config(model, baseUrl).copy(providerId = "$localId-provider"),
    )

    private fun config(model: String, baseUrl: String) = AgentModelClient.ModelConfig(
        providerId = "primary-provider",
        baseUrl = baseUrl,
        apiKey = "primary-key",
        model = model,
        modelDisplayName = model.uppercase(),
        systemPrompt = "系统提示",
    )
}
