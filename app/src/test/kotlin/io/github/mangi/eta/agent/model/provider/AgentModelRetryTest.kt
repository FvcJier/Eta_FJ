package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.agent.model.failover.ModelFailoverSignal
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentRunController
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AgentModelRetryTest {
    @Test
    fun retriesAreBoundedAndBackoffIsPerModelRound() {
        val delays = mutableListOf<Long>()
        val retry = AgentModelRetry { _, delay -> delays += delay }
        var calls = 0
        val failure = assertThrows(AgentModelFailure::class.java) {
            complete(retry, provider { _, _ -> calls++; throw SocketTimeoutException("timeout") })
        }
        assertEquals(4, calls)
        assertEquals(listOf(2_000L, 4_000L, 8_000L), delays)
        assertTrue(failure.message.orEmpty().contains("已重试 3 次"))
        delays.clear()
        calls = 0
        val result = complete(retry, provider { _, _ ->
            if (calls++ == 0) throw IOException("connection reset")
            response()
        })
        assertEquals(2, result.round)
        assertEquals(listOf(2_000L), delays)
    }

    @Test
    fun cancellationDuringBackoffStopsBeforeAnotherRequest() {
        val controller = AgentRunController()
        var calls = 0
        assertThrows(AgentRunCancelledException::class.java) {
            complete(
                AgentModelRetry { control, _ -> control.cancel() },
                provider { _, _ -> calls++; throw SocketTimeoutException() },
                controller,
            )
        }
        assertEquals(1, calls)
    }

    @Test
    fun callbackFailuresAndHostedToolFailuresDoNotReplayProvider() {
        val noRetry = AgentModelRetry { _, _ -> fail("不应重试") }
        val callbackFailure = IOException("checkpoint write failed")
        val thrown = assertThrows(IOException::class.java) {
            complete(noRetry, provider { _, emit ->
                emit(ProviderEvent.RequestStarted)
                response()
            }, onProviderEvent = { _, _ -> throw callbackFailure })
        }
        assertSame(callbackFailure, thrown)
        assertThrows(AgentModelFailure::class.java) {
            complete(noRetry, provider { _, emit ->
                emit(ProviderEvent.HostedToolStarted("search-1", "web_search"))
                throw SocketTimeoutException()
            })
        }
    }

    @Test
    fun classifiesTransientFailuresWithoutRetryingPermanentFailures() {
        for (status in listOf(408, 429, 500, 502, 503, 504, 529)) {
            assertTrue(AgentModelFailure.http(status, "").retryable)
        }
        for (status in listOf(400, 401, 403, 404)) {
            assertFalse(AgentModelFailure.http(status, "").retryable)
        }
        assertFalse(AgentModelFailure.http(429, """{"error":{"code":"insufficient_quota"}}""").retryable)
        assertNull(AgentModelFailure.transport(SSLHandshakeException("certificate")))
        assertNull(AgentModelFailure.transport(org.json.JSONException("invalid JSON")))
        assertTrue(AgentModelFailure.stream(JSONObject().put("type", "overloaded_error"), "过载").retryable)
        assertFalse(AgentModelFailure.stream(JSONObject().put("type", "authentication_error"), "认证失败").retryable)
        assertFalse(AgentModelFailure.http(503, "secret request text").message.orEmpty().contains("secret"))
    }

    @Test
    fun statusCodeHitFailsOverImmediatelyWithoutSpendingRetryBudget() {
        val delays = mutableListOf<Long>()
        val retry = AgentModelRetry { _, delay -> delays += delay }
        var calls = 0
        val signal = assertThrows(ModelFailoverSignal::class.java) {
            complete(
                retry,
                provider { _, _ ->
                    calls++
                    throw AgentModelFailure.http(503, "")
                },
                failoverStatusCodes = setOf(503),
                failoverAvailable = { true },
            )
        }
        assertEquals("命中状态码立即转移，不等退避", 1, calls)
        assertTrue(delays.isEmpty())
        assertEquals("HTTP_503", signal.failure.code)
    }

    @Test
    fun statusCodeOutsideConfiguredSetStillUsesRetryBudget() {
        val delays = mutableListOf<Long>()
        val retry = AgentModelRetry { _, delay -> delays += delay }
        var calls = 0
        val failure = assertThrows(AgentModelFailure::class.java) {
            complete(
                retry,
                provider { _, _ ->
                    calls++
                    throw AgentModelFailure.http(408, "")
                },
                failoverStatusCodes = setOf(503),
                failoverAvailable = { true },
            )
        }
        assertEquals(4, calls)
        assertEquals(listOf(2_000L, 4_000L, 8_000L), delays)
        assertFalse(failure.retryable)
    }

    @Test
    fun transportFailureFailsOverOnlyAfterRetryBudgetIsSpent() {
        val delays = mutableListOf<Long>()
        val retry = AgentModelRetry { _, delay -> delays += delay }
        var calls = 0
        val signal = assertThrows(ModelFailoverSignal::class.java) {
            complete(
                retry,
                provider { _, _ ->
                    calls++
                    throw SocketTimeoutException("timeout")
                },
                failoverStatusCodes = setOf(503),
                failoverAvailable = { true },
            )
        }
        assertEquals("传输层先用完原预算", 4, calls)
        assertEquals(listOf(2_000L, 4_000L, 8_000L), delays)
        assertEquals("MODEL_TIMEOUT", signal.failure.code)
    }

    @Test
    fun exhaustedBackupChainKeepsTheOriginalRetryFailure() {
        val retry = AgentModelRetry { _, _ -> }
        var calls = 0
        val failure = assertThrows(AgentModelFailure::class.java) {
            complete(
                retry,
                provider { _, _ ->
                    calls++
                    throw AgentModelFailure.http(503, "")
                },
                failoverStatusCodes = setOf(503),
                failoverAvailable = { false },
            )
        }
        assertEquals(1, calls)
        assertEquals("HTTP_503", failure.code)
    }

    @Test
    fun permanentFailuresNeverFailOverEvenWhenTheStatusCodeMatches() {
        val retry = AgentModelRetry { _, _ -> fail("不应重试") }
        var calls = 0
        val failure = assertThrows(AgentModelFailure::class.java) {
            complete(
                retry,
                provider { _, _ ->
                    calls++
                    throw AgentModelFailure.http(429, """{"error":{"code":"insufficient_quota"}}""")
                },
                failoverStatusCodes = setOf(429),
                failoverAvailable = { true },
            )
        }
        assertEquals("额度耗尽不转移，转移也救不了", 1, calls)
        assertFalse(failure.retryable)
    }

    @Test
    fun hostedToolRoundsNeverFailOver() {
        val retry = AgentModelRetry { _, _ -> fail("不应重试") }
        var calls = 0
        assertThrows(AgentModelFailure::class.java) {
            complete(
                retry,
                provider { _, emit ->
                    calls++
                    emit(ProviderEvent.HostedToolStarted("search-1", "web_search"))
                    throw AgentModelFailure.http(503, "")
                },
                failoverStatusCodes = setOf(503),
                failoverAvailable = { true },
            )
        }
        assertEquals(1, calls)
    }

    private fun complete(
        retry: AgentModelRetry,
        provider: AgentProviderClient,
        controller: AgentRunController = AgentRunController(),
        onProviderEvent: (Int, ProviderEvent) -> Unit = { _, _ -> },
        failoverStatusCodes: Set<Int> = emptySet(),
        failoverAvailable: () -> Boolean = { false },
    ) = retry.complete(
        initialRound = 1,
        request = ProviderRequest(
            AgentModelClient.ModelConfig(
                baseUrl = "https://example.invalid",
                apiKey = "test-key",
                model = "test-model",
                systemPrompt = "",
            ),
            emptyList(),
        ),
        provider = provider,
        controller = controller,
        onEvent = {},
        onProviderEvent = onProviderEvent,
        discardAttemptReasoning = {},
        failoverStatusCodes = failoverStatusCodes,
        failoverAvailable = failoverAvailable,
    )

    private fun response() = ProviderResponse(AgentMessage.assistant(content = "完成", rawStopReason = "stop"))

    private fun provider(action: (ProviderRequest, (ProviderEvent) -> Unit) -> ProviderResponse) =
        object : AgentProviderClient {
            override val id = "test"
            override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, toolResultImages = false)
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ) = action(request, onEvent)
        }
}
