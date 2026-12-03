package io.github.mangi.eta.agent.model.provider

import com.sun.net.httpserver.HttpServer
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.provider.openai.OpenAiChatCompletionsProvider
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.model.ReasoningEffort
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSpeedTestTest {
    @Test fun deepSeekV4AggregatorAliasesRequestTextModeEvenWithOnlyHighAdvertised() = runBlocking {
        val disabledRequests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { exchange ->
            exchange.use {
                val request = JSONObject(it.requestBody.bufferedReader().use { reader -> reader.readText() })
                val disabled = request.optJSONObject("thinking")?.optString("type") == "disabled" &&
                    !request.has("reasoning_effort") && request.optInt("max_tokens") == 96
                val delta = if (disabled) {
                    disabledRequests.incrementAndGet()
                    JSONObject().put("content", "Morning sunlight warmed the path through the park.")
                } else {
                    JSONObject().put("reasoning_content", "Thinking without any visible answer.")
                }
                val choice = JSONObject().put("delta", delta).put("finish_reason", if (disabled) "stop" else "length")
                val chunk = JSONObject().put("choices", JSONArray().put(choice))
                val response = "data: $chunk\n\ndata: [DONE]\n\n".toByteArray()
                it.responseHeaders.add("Content-Type", "text/event-stream")
                it.sendResponseHeaders(200, response.size.toLong())
                it.responseBody.write(response)
            }
        }
        server.start()
        try {
            val base = config(server.address.port).copy(
                providerSourceType = ProviderSourceTypes.CUSTOM,
                reasoningCapabilities = ModelReasoningCapabilities(
                    supportedEfforts = listOf(ReasoningEffort.HIGH), mandatory = true,
                ),
                reasoningEffort = ReasoningEffort.HIGH,
            )
            for (model in listOf("deepseek-v4.1-flash-1017", "deepseek-v4.1-flash")) {
                val config = base.copy(model = model, extraBodyJson = "")
                val run = ModelSpeedTest.measure(config)
                assertEquals(ModelSpeedStatus.SUCCESS, run.status)
                assertEquals(ReasoningEffort.OFF, run.reasoningEffort)
                assertTrue(run.firstTextMs != null)

                val chat = OpenAiChatCompletionsProvider.buildRequestJson(
                    config, JSONArray().put(AgentConversationCodec.userTextMessage("Test")), JSONArray(),
                )
                assertEquals("high", chat.optString("reasoning_effort"))
                assertFalse(chat.has("max_tokens"))
            }
            assertEquals(2, disabledRequests.get())
            assertFalse(ProviderReasoning.isDeepSeekV4Model("deepseek-reasoner"))
        } finally {
            server.stop(0)
        }
    }

    @Test fun streamsOneHundredModelsSequentiallyWithBoundedRequests() = runBlocking {
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val requests = AtomicInteger()
        val badRequests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newFixedThreadPool(4)
        server.executor = executor
        server.createContext("/v1/chat/completions") { exchange ->
            peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
            var released = false
            try {
                val body = JSONObject(exchange.requestBody.bufferedReader().use { it.readText() })
                val number = requests.incrementAndGet()
                if (body.optString("model") != "model-$number" || body.optInt("max_tokens") != 256 ||
                    body.optJSONArray("messages")?.length() != 1 || body.has("tools") || body.has("temperature")
                ) badRequests.incrementAndGet()
                val response = (
                    "data: {\"choices\":[{\"delta\":{\"content\":\"A short answer.\"},\"finish_reason\":\"stop\"}]}\n\n" +
                        "data: [DONE]\n\n"
                    ).toByteArray()
                exchange.responseHeaders.add("Content-Type", "text/event-stream")
                exchange.sendResponseHeaders(200, response.size.toLong())
                // Release the active slot before the last byte completes the response.
                exchange.responseBody.write(response, 0, response.size - 1)
                active.decrementAndGet()
                released = true
                exchange.responseBody.write(response.last().toInt())
            } finally {
                if (!released) active.decrementAndGet()
                exchange.close()
            }
        }
        server.start()
        try {
            val models = (1..100).map { Model("$it", "model-$it", "Model $it") }
            val config = config(server.address.port)
            val results = mutableListOf<ModelSpeedResult>()
            ModelSpeedTest.runBatch(
                models, { ModelSpeedTest.measure(config.copy(model = it.modelId)) }, {}, { _, result -> results += result },
            )
            assertEquals(100, requests.get())
            assertEquals(0, badRequests.get())
            assertEquals(1, peak.get())
            assertEquals(100, results.size)
            assertTrue(results.all { it.status == ModelSpeedStatus.SUCCESS && it.firstTextMs != null && it.tokensPerSecond == null })
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test fun excludesThinkingAndUsageTailFromTextMetrics() {
        var time = 0L
        val recorder = ModelSpeedRecorder(EndpointKind.RESPONSES, ReasoningEffort.LOW, true) { time * 1_000_000 }
        recorder.onEvent(ProviderEvent.RequestStarted)
        time = 300
        recorder.onEvent(ProviderEvent.BlockDelta(AssistantBlockKind.THINKING, 0, "thinking"))
        time = 600
        recorder.onEvent(ProviderEvent.BlockDelta(AssistantBlockKind.TEXT, 1, "First piece of the answer."))
        time = 1_100
        recorder.onEvent(ProviderEvent.BlockDelta(AssistantBlockKind.TEXT, 1, " Then the end of the answer."))
        time = 4_000
        recorder.onEvent(ProviderEvent.Usage(AgentTokenUsage(outputTokens = 42, reasoningTokens = 17)))
        val result = recorder.finish("")
        assertEquals(600L, result.firstTextMs)
        assertEquals(4_000L, result.totalMs)
        assertEquals(50.0, result.tokensPerSecond!!, 0.01)
        assertTrue(result.charactersPerSecond!! > 0.0)
    }

    @Test fun bufferedResponseReportsTotalOnlyAndMissingUsageDoesNotInventTokenRate() {
        var time = 0L
        val recorder = ModelSpeedRecorder(EndpointKind.CHAT_COMPLETIONS, ReasoningEffort.DEFAULT, false) { time * 1_000_000 }
        time = 450
        val buffered = recorder.finish("Buffered response")
        assertEquals(ModelSpeedStatus.SUCCESS, buffered.status)
        assertEquals(450L, buffered.totalMs)
        assertNull(buffered.firstTextMs)
        recorder.onEvent(ProviderEvent.BlockDelta(AssistantBlockKind.TEXT, 0, "This is the first portion of the answer."))
        time = 800
        recorder.onEvent(ProviderEvent.BlockDelta(AssistantBlockKind.TEXT, 0, " More text follows."))
        assertNull(recorder.finish("").tokensPerSecond)
        assertTrue(recorder.finish("").charactersPerSecond!! > 0.0)
    }

    @Test fun timeoutContinuesButAuthenticationAndRateLimitStopBatch() = runBlocking {
        val models = (1..5).map { Model("$it", "model-$it", "Model $it") }
        for (stop in listOf(ModelSpeedStatus.AUTHENTICATION, ModelSpeedStatus.RATE_LIMIT)) {
            val results = mutableListOf<ModelSpeedStatus>()
            ModelSpeedTest.runBatch(
                models,
                { ModelSpeedResult(when (it.id) { "1" -> ModelSpeedStatus.TIMEOUT; "3" -> stop; else -> ModelSpeedStatus.SUCCESS }) },
                {},
                { _, result -> results += result.status },
            )
            assertEquals(listOf(ModelSpeedStatus.TIMEOUT, ModelSpeedStatus.SUCCESS, stop), results)
        }
    }

    @Test fun cancellationStopsInFlightHttpAndPreventsNextRequest() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { exchange ->
            requests.incrementAndGet()
            exchange.sendResponseHeaders(200, 0)
            started.complete(Unit)
            try {
                repeat(100) {
                    exchange.responseBody.write(": ping\n\n".toByteArray())
                    exchange.responseBody.flush()
                    Thread.sleep(30)
                }
            } catch (_: java.io.IOException) {
                // Client closed the stream.
            } finally {
                exchange.close()
            }
        }
        server.start()
        try {
            val job = launch {
                ModelSpeedTest.runBatch(
                    listOf(Model("1", "first", "First"), Model("2", "second", "Second")),
                    { ModelSpeedTest.measure(config(server.address.port).copy(model = it.modelId)) },
                    {},
                    { _, _ -> error("A cancelled request must not publish a result") },
                )
            }
            kotlinx.coroutines.withTimeout(5_000) { started.await() }
            kotlinx.coroutines.withTimeout(1_000) { job.cancelAndJoin() }
            assertFalse(job.isActive)
            assertEquals(1, requests.get())
        } finally {
            server.stop(0)
        }
    }

    @Test fun realHttpTimeoutAndBufferedResponseHaveDistinctResults() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newFixedThreadPool(2)
        server.executor = executor
        server.createContext("/v1/chat/completions") { exchange ->
            try {
                val request = JSONObject(exchange.requestBody.bufferedReader().use { it.readText() })
                if (request.getString("model") == "slow") Thread.sleep(900)
                val body = """{"choices":[{"message":{"content":"A buffered answer."},"finish_reason":"stop"}]}""".toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.write(body)
            } catch (_: java.io.IOException) {
                // The timed-out call closes its socket.
            } finally {
                exchange.close()
            }
        }
        server.start()
        try {
            val config = config(server.address.port)
            val timeout = ModelSpeedTest.measure(config.copy(model = "slow"), timeoutMs = 250)
            assertEquals(ModelSpeedStatus.TIMEOUT, timeout.status)
            val buffered = ModelSpeedTest.measure(config)
            assertEquals(ModelSpeedStatus.SUCCESS, buffered.status)
            assertNull(buffered.firstTextMs)
            assertNull(buffered.tokensPerSecond)
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    private fun config(port: Int) = AgentModelClient.ModelConfig(
        baseUrl = "http://127.0.0.1:$port/v1",
        apiKey = "local-test",
        model = "test",
        systemPrompt = "must not be sent",
        hostedWebSearchEnabled = true,
        extraBodyJson = """{"temperature":0.2}""",
    )
}
