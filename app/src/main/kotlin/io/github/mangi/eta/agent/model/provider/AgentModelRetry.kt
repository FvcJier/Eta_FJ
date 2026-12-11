package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.agent.model.failover.ModelFailoverPolicy
import io.github.mangi.eta.agent.model.failover.ModelFailoverSignal
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.AgentRunController

/** 重试只包围模型请求；完整响应返回前不提交历史或执行本地工具。 */
internal class AgentModelRetry(
    private val waitBeforeRetry: (AgentRunController, Long) -> Unit = { controller, delay ->
        controller.awaitRetryDelay(delay)
    },
) {
    data class Result(val round: Int, val response: ProviderResponse)

    /**
     * @param failoverStatusCodes 命中即转移的 HTTP 状态码；空集合表示不按状态码转移。
     * @param failoverAvailable 备用链是否还有可选模型；转移前才求值，happy path 零开销。
     * @param failoverConfigured 本次 run 是否配置过备用链。用于区分「没配转移」（保持原有
     *   重试预算与既有报错文案）与「链已用尽」（立即抛原始失败，不再循环）。
     */
    fun complete(
        initialRound: Int,
        request: ProviderRequest,
        provider: AgentProviderClient,
        controller: AgentRunController,
        onEvent: (AgentEvent) -> Unit,
        onProviderEvent: (Int, ProviderEvent) -> Unit,
        discardAttemptReasoning: () -> Unit,
        failoverStatusCodes: Set<Int> = emptySet(),
        failoverAvailable: () -> Boolean = { false },
        failoverConfigured: () -> Boolean = { failoverStatusCodes.isNotEmpty() },
    ): Result {
        var round = initialRound
        var retries = 0
        while (true) {
            controller.throwIfCancelled()
            onEvent(AgentEvent.RoundStarted(round, request.messages.length()))
            var hostedToolStarted = false
            var callbackFailed = false
            try {
                val response = provider.complete(request, controller) { event ->
                    if (event is ProviderEvent.HostedToolStarted) hostedToolStarted = true
                    try {
                        onProviderEvent(round, event)
                    } catch (failure: Exception) {
                        callbackFailed = true
                        throw failure
                    }
                }
                return Result(round, response)
            } catch (failure: Exception) {
                controller.throwIfCancelled()
                if (callbackFailed || Thread.currentThread().isInterrupted) throw failure
                val classified = AgentModelFailure.transport(failure) ?: throw failure
                // 已启动 hosted tool 的轮次不转移：服务商侧已经产生副作用，换模型重来只会重复执行。
                if (hostedToolStarted) throw AgentModelFailure(
                    classified.code, false, classified.message.orEmpty(), classified,
                )
                if (!classified.retryable) throw classified
                // 状态码命中即转移：同一个模型的退避重试救不回上游过载或限流。
                // 额度耗尽等 permanent 失败在上一行已经抛出，永远不会走到这里。
                if (ModelFailoverPolicy.immediate(classified, failoverStatusCodes)) {
                    if (failoverAvailable()) {
                        discardAttemptReasoning()
                        throw ModelFailoverSignal(classified)
                    }
                    // 链已用尽：抛原始失败。若让它落进原模型的重试预算，只会把同一个坏模型
                    // 多打三遍，链用尽后不该再循环。
                    if (failoverConfigured()) {
                        discardAttemptReasoning()
                        throw classified
                    }
                }
                if (retries == MAX_RETRIES) {
                    // 传输层失败先把原预算用完，仍不通再交给备用链。
                    if (ModelFailoverPolicy.afterRetries(classified)) {
                        if (failoverAvailable()) {
                            discardAttemptReasoning()
                            throw ModelFailoverSignal(classified)
                        }
                        if (failoverConfigured()) {
                            discardAttemptReasoning()
                            throw classified
                        }
                    }
                    throw AgentModelFailure(
                        classified.code, false,
                        "${classified.message} 已重试 $MAX_RETRIES 次仍未恢复，已保留此前完成的工具结果。",
                        classified,
                    )
                }
                retries += 1
                val delayMs = BASE_DELAY_MS shl (retries - 1)
                onEvent(AgentEvent.ModelRetryScheduled(round, retries, MAX_RETRIES, delayMs.toInt(), classified.code))
                waitBeforeRetry(controller, delayMs)
                controller.throwIfCancelled()
                // 展示保留失败尝试，模型上下文与最终思考摘要只接纳成功尝试。
                discardAttemptReasoning()
                round += 1
            }
        }
    }

    companion object {
        private const val MAX_RETRIES = 3
        private const val BASE_DELAY_MS = 2_000L
    }
}
