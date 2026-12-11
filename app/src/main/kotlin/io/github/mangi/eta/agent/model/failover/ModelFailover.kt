package io.github.mangi.eta.agent.model.failover

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.enabledModel
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import kotlinx.coroutines.CancellationException

/**
 * 故障转移的判定与链解析。
 *
 * 全部判定都是纯函数，不依赖 Android，可以直接单测；只有 [ModelFailoverChain.resolve]
 * 走数据库解析本地 Model.id。
 *
 * 触发条件严格按两条来：
 * - HTTP 状态码命中用户配置的 [ModelFailoverPolicy.immediate]：立即转移，同模型再重试只是白等退避；
 * - 传输层 MODEL_TIMEOUT / MODEL_CONNECTION_FAILED：先按原预算重试，预算耗尽后才转移。
 *
 * 额度耗尽（`insufficient_quota` 等 permanent 失败）永远不转移——换模型救不了没钱的账户。
 */
internal object ModelFailoverPolicy {

    /** 传输层失败：先按原预算重试，预算耗尽后才转移。 */
    private val TRANSPORT_CODES = setOf("MODEL_TIMEOUT", "MODEL_CONNECTION_FAILED")

    private const val HTTP_PREFIX = "HTTP_"

    /** `HTTP_429` → 429；非 HTTP 分类返回 null。 */
    fun httpStatus(code: String): Int? =
        if (code.startsWith(HTTP_PREFIX)) code.removePrefix(HTTP_PREFIX).toIntOrNull() else null

    /** 状态码命中即转移。只对 retryable 失败生效，permanent 失败一律不转移。 */
    fun immediate(failure: AgentModelFailure, statusCodes: Set<Int>): Boolean {
        if (!failure.retryable) return false
        val status = httpStatus(failure.code) ?: return false
        return status in statusCodes
    }

    /** 传输层失败在重试预算耗尽后转移。 */
    fun afterRetries(failure: AgentModelFailure): Boolean =
        failure.retryable && failure.code in TRANSPORT_CODES

    /** 该失败是否属于「换模型有机会救回来」的类别。 */
    fun eligible(failure: AgentModelFailure, statusCodes: Set<Int>): Boolean =
        immediate(failure, statusCodes) || afterRetries(failure)
}

/**
 * AgentModelRetry 向 AgentLoop 抛出的转移信号。
 *
 * 转移必须在新轮次开始前完成，且不得改已写入历史的 assistant 消息，所以切换动作由持有轮次与
 * 消息的 AgentLoop 执行，AgentModelRetry 只负责「这次失败该换模型」这一个判断。
 */
internal class ModelFailoverSignal(
    val failure: AgentModelFailure,
) : RuntimeException(failure.message, failure)

/**
 * 把备用模型的连接信息投影成一次 run 实际可用的配置。
 *
 * 系统提示、工具开关与压缩开关沿用主模型——系统消息已经在首轮写进 messages，
 * 中途换 systemPrompt 会让请求前缀整体错位；工具目录同理。
 * 思考档位按备用模型自身能力重新归一，避免把主模型的高档位发给不支持的模型。
 */
internal object ModelFailoverProjector {

    fun project(
        primary: AgentModelClient.ModelConfig,
        fallback: AgentModelClient.ModelConfig,
    ): AgentModelClient.ModelConfig {
        val capabilities = fallback.reasoningCapabilities
        val requested = primary.effectiveReasoningEffort
        val effort = when {
            capabilities != null -> capabilities.normalize(requested)
            requested == ReasoningEffort.OFF -> ReasoningEffort.OFF
            else -> fallback.effectiveReasoningEffort
        }
        return fallback.copy(
            systemPrompt = primary.systemPrompt,
            terminalTools = primary.terminalTools,
            browserTools = primary.browserTools,
            deviceDirectTools = primary.deviceDirectTools,
            deviceSensitiveReadTools = primary.deviceSensitiveReadTools,
            deviceSensitiveActionTools = primary.deviceSensitiveActionTools,
            subagentTools = primary.subagentTools,
            hostedWebSearchEnabled = primary.hostedWebSearchEnabled,
            autoCompactionEnabled = primary.autoCompactionEnabled,
            thinkingEnabled = effort.enablesReasoning,
            reasoningEffort = effort,
        )
    }
}

/** 备用链解析：元素是本地 Model.id，必须服务商与模型都启用才算可用。 */
internal object ModelFailoverChain {

    data class Resolved(
        val modelId: String,
        val config: AgentModelClient.ModelConfig,
    )

    /** 清洗链：去空白、去空串、去重，并剔除已排除的本地 id。顺序即尝试顺序。 */
    fun candidateIds(chain: List<String>, excluded: Set<String> = emptySet()): List<String> =
        chain.asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
            .filterNot { it in excluded }
            .toList()

    /**
     * 解析本地 Model.id 到 ModelConfig。
     *
     * 任何解析失败（数据库未初始化、模型已删除、服务商已停用）都只丢该项，
     * 绝不让一次转移把整条 run 带崩。
     */
    suspend fun resolve(modelIds: List<String>): List<Resolved> {
        if (modelIds.isEmpty()) return emptyList()
        return runCatching {
            ProviderRepository.ensureBuiltInsMerged()
            val providers = ProviderRepository.allProviders()
            modelIds.mapNotNull { id ->
                providers.enabledModel(id)?.let { (provider, model) ->
                    Resolved(id, RuntimeConfigRepository.buildRuntimeConfig(provider, model))
                }
            }
        }.getOrElse { failure ->
            if (failure is CancellationException) throw failure
            emptyList()
        }
    }
}

/**
 * 一次 run 内的转移游标。
 *
 * 链是单向的：已经失败过的模型不会回退重试，避免在同一个坏模型上无限打转。
 */
internal class ModelFailover(
    private val candidates: List<ModelFailoverChain.Resolved>,
) {
    private var cursor = 0

    /** 本次 run 实际转移过几次。 */
    val attempted: Int get() = cursor

    /** 链上可尝试的备用模型总数。 */
    val total: Int get() = candidates.size

    val exhausted: Boolean get() = cursor >= candidates.size

    /** 取下一个与当前模型不同的备用配置；链用尽返回 null。 */
    fun next(current: AgentModelClient.ModelConfig): AgentModelClient.ModelConfig? {
        while (cursor < candidates.size) {
            val candidate = candidates[cursor]
            cursor += 1
            // 同名模型一律跳过：它就是刚刚失败的那个模型，换服务商也只是换个入口再撞同一堵墙，
            // 继续把它当候选只会让游标在坏模型上打转。
            if (candidate.config.model == current.model) continue
            return ModelFailoverProjector.project(current, candidate.config)
        }
        return null
    }
}
