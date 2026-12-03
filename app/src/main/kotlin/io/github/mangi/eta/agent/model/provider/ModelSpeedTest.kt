package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.agent.auth.ProviderAuthException
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import java.io.InterruptedIOException
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray

internal enum class ModelSpeedStatus {
    SUCCESS, TIMEOUT, AUTHENTICATION, RATE_LIMIT, NO_TEXT, FAILURE;

    val stopsBatch: Boolean get() = this == AUTHENTICATION || this == RATE_LIMIT
}

internal data class ModelSpeedResult(
    val status: ModelSpeedStatus,
    val firstTextMs: Long? = null,
    val totalMs: Long? = null,
    val tokensPerSecond: Double? = null,
    val charactersPerSecond: Double? = null,
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val reasoningEffort: ReasoningEffort = ReasoningEffort.DEFAULT,
    val httpCode: Int? = null,
)

internal object ModelSpeedTest {
    private const val TIMEOUT_MS = 20_000L
    private const val PROMPT = "Describe a walk through a park in about 55 English words. Start with the description and use plain text."

    fun supportsProvider(provider: ProviderSetting): Boolean =
        provider.authMode != ProviderAuthModes.OPENAI_CHATGPT

    fun eligible(model: Model): Boolean = model.modelId.isNotBlank() &&
        model.inputModalities.any { it.equals(Model.TEXT_MODALITY, ignoreCase = true) } &&
        model.outputModalities.any { it.equals(Model.TEXT_MODALITY, ignoreCase = true) }

    suspend fun runBatch(
        models: List<Model>,
        measure: suspend (Model) -> ModelSpeedResult,
        onStarted: (Model) -> Unit,
        onResult: (Model, ModelSpeedResult) -> Unit,
    ) {
        for (model in models.distinctBy(Model::id)) {
            currentCoroutineContext().ensureActive()
            onStarted(model)
            val result = measure(model)
            currentCoroutineContext().ensureActive()
            onResult(model, result)
            if (result.status.stopsBatch) return
        }
    }

    suspend fun measure(provider: ProviderSetting, model: Model): ModelSpeedResult = measure(
        RuntimeConfigRepository.buildRuntimeConfig(provider, model),
    )

    internal suspend fun measure(
        config: AgentModelClient.ModelConfig,
        timeoutMs: Long = TIMEOUT_MS,
        client: AgentProviderClient = ProviderClientFactory.getClient(config),
    ): ModelSpeedResult {
        check(config.authMode != ProviderAuthModes.OPENAI_CHATGPT)
        val effort = speedTestEffort(config, client.capabilities.endpoint)
        val request = ProviderRequest(
            config = config.copy(reasoningEffort = effort),
            messages = JSONArray().put(AgentConversationCodec.userTextMessage(PROMPT)),
            tools = JSONArray(),
            purpose = ProviderRequestPurpose.MODEL_SPEED_TEST,
        )
        return withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.IO) {
                suspendCancellableCoroutine { continuation ->
                    val controller = AgentRunController()
                    continuation.invokeOnCancellation { controller.cancel() }
                    val recorder = ModelSpeedRecorder(client.capabilities.endpoint, effort, config.reasoningCapabilities != null)
                    try {
                        controller.throwIfCancelled()
                        val result = client.complete(request, controller, recorder::onEvent)
                        continuation.resume(recorder.finish(result.assistantMessage.optString("content")))
                    } catch (cancelled: CancellationException) {
                        continuation.cancel(cancelled)
                    } catch (failure: Exception) {
                        if (continuation.isActive) continuation.resume(recorder.failure(failure))
                    }
                }
            }
        } ?: ModelSpeedResult(ModelSpeedStatus.TIMEOUT, reasoningEffort = effort)
    }

    private fun speedTestEffort(config: AgentModelClient.ModelConfig, endpoint: EndpointKind): ReasoningEffort {
        if (endpoint == EndpointKind.CHAT_COMPLETIONS && ProviderReasoning.isDeepSeekV4Model(config.model)) {
            return ReasoningEffort.OFF
        }
        val capabilities = config.reasoningCapabilities ?: return ReasoningEffort.DEFAULT
        if (capabilities.canDisable && !capabilities.mandatory) return ReasoningEffort.OFF
        return capabilities.selectableEfforts.firstOrNull { it != ReasoningEffort.DEFAULT }
            ?: ReasoningEffort.DEFAULT
    }
}

internal class ModelSpeedRecorder(
    private val endpoint: EndpointKind,
    private val effort: ReasoningEffort,
    private val reasoningCapable: Boolean,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private val createdAt = nanoTime()
    private var startedAt = createdAt
    private var firstTextAt: Long? = null
    private var lastTextAt: Long? = null
    private var characters = 0
    private var sawThinking = false
    private var httpCode: Int? = null
    private var inputTokens: Int? = null
    private var outputTokens: Int? = null
    private var reasoningTokens: Int? = null

    fun onEvent(event: ProviderEvent) {
        when (event) {
            ProviderEvent.RequestStarted -> startedAt = nanoTime()
            is ProviderEvent.ResponseHeaders -> httpCode = event.httpCode
            is ProviderEvent.BlockDelta -> when (event.kind) {
                AssistantBlockKind.THINKING -> sawThinking = sawThinking || event.delta.isNotBlank()
                AssistantBlockKind.TEXT -> {
                    if (event.delta.isNotBlank() || (firstTextAt != null && event.delta.isNotEmpty())) {
                        val now = nanoTime()
                        if (firstTextAt == null) firstTextAt = now
                        lastTextAt = now
                        characters += event.delta.codePointCount(0, event.delta.length)
                    }
                }
                AssistantBlockKind.TOOL_CALL -> Unit
            }
            is ProviderEvent.Usage -> recordUsage(event.usage)
            else -> Unit
        }
    }

    private fun recordUsage(usage: AgentTokenUsage) {
        usage.inputTokens?.let { inputTokens = it }
        usage.outputTokens?.let { outputTokens = it }
        usage.reasoningTokens?.let { reasoningTokens = it }
    }

    fun finish(text: String): ModelSpeedResult {
        val first = firstTextAt
        val last = lastTextAt
        val seconds = if (first != null && last != null) (last - first) / 1_000_000_000.0 else 0.0
        val speedAvailable = seconds >= 0.1 && characters >= 32
        return ModelSpeedResult(
            status = if (first != null || text.isNotBlank()) ModelSpeedStatus.SUCCESS else ModelSpeedStatus.NO_TEXT,
            firstTextMs = first?.let { (it - startedAt).coerceAtLeast(0) / 1_000_000L },
            totalMs = elapsedMs(),
            tokensPerSecond = if (speedAvailable) visibleTokens()?.let { it / seconds } else null,
            charactersPerSecond = if (speedAvailable) characters / seconds else null,
            inputTokens = inputTokens,
            outputTokens = outputTokens,
            reasoningEffort = effort,
        )
    }

    private fun visibleTokens(): Int? {
        val output = outputTokens ?: return null
        val thinking = reasoningTokens
        val textTokens = when (endpoint) {
            EndpointKind.GEMINI_INTERACTIONS -> output
            EndpointKind.VERTEX_GENERATE_CONTENT -> output - (thinking ?: 0)
            else -> when {
                thinking != null -> output - thinking
                sawThinking || (reasoningCapable && effort != ReasoningEffort.OFF) -> return null
                else -> output
            }
        }
        return textTokens.takeIf { it > 0 }
    }

    fun failure(failure: Exception): ModelSpeedResult {
        val code = (failure as? AgentModelFailure)?.code
        val status = when {
            httpCode == 401 || code in setOf("HTTP_401", "OAUTH_UNAUTHORIZED", "PROVIDER_AUTH_FAILED") ||
                failure is ProviderAuthException -> ModelSpeedStatus.AUTHENTICATION
            httpCode == 429 || code == "HTTP_429" -> ModelSpeedStatus.RATE_LIMIT
            failure is InterruptedIOException || code == "MODEL_TIMEOUT" -> ModelSpeedStatus.TIMEOUT
            else -> ModelSpeedStatus.FAILURE
        }
        return ModelSpeedResult(status, totalMs = elapsedMs(), reasoningEffort = effort, httpCode = httpCode?.takeIf { it >= 400 })
    }

    private fun elapsedMs(): Long = (nanoTime() - startedAt).coerceAtLeast(0) / 1_000_000L
}
