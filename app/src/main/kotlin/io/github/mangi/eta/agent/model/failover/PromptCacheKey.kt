package io.github.mangi.eta.agent.model.failover

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.model.ProviderTypes
import java.security.MessageDigest
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/**
 * OpenAI 侧稳定 prompt_cache_key。
 *
 * 缓存按 key 分桶：同一 key 的请求共享前缀缓存，一次 run 内 key 变化等于把缓存整体作废。
 * 因此 key 必须由**稳定的会话 id**（[ProviderRequest.sessionId]）派生，绝不能掺入轮次、
 * 时间戳或任何每次请求都会变的量。
 *
 * Codex 订阅通道不接受该字段，命中即跳过。
 */
internal object PromptCacheKey {

    const val FIELD = "prompt_cache_key"
    private const val PREFIX = "eta-"

    /**
     * 是否为该连接写入 prompt_cache_key。
     *
     * 只对 OpenAI 官方源生效：兼容网关要么忽略该字段，要么会因未知字段直接 400，
     * 拿缓存命中去赌兼容性不划算。
     */
    fun supports(
        config: AgentModelClient.ModelConfig,
        purpose: ProviderRequestPurpose,
    ): Boolean {
        if (!Prefs.isEnabled(Prefs.Keys.AGENT_PROMPT_CACHE_KEY_ENABLED)) return false
        if (purpose != ProviderRequestPurpose.CHAT) return false
        // 订阅通道是服务端托管会话，请求体字段集由 Codex 固定。
        if (config.authMode != ProviderAuthModes.API_KEY) return false
        if (config.providerType != ProviderTypes.OPENAI_COMPATIBLE) return false
        return isOfficialOpenAi(config)
    }

    /**
     * 官方 OpenAI 端点判定。
     *
     * 不能直接用 `ProviderSourceRegistry.resolve`：它会把 `builtin-openai` 这类 providerId
     * 映射成 `openai` 源，覆盖掉用户把内置服务商改指向自建网关的事实。
     * 这里只认两件事：显式声明的 sourceType 是 openai，且请求确实发往官方主机。
     */
    private fun isOfficialOpenAi(config: AgentModelClient.ModelConfig): Boolean {
        val declared = config.providerSourceType.trim().lowercase()
        if (declared != ProviderSourceTypes.OPENAI) return false
        val host = config.baseUrl.trim().toHttpUrlOrNull()?.host ?: return false
        return host == OFFICIAL_OPENAI_HOST
    }

    private const val OFFICIAL_OPENAI_HOST = "api.openai.com"

    /**
     * 由会话 id 派生缓存键。
     *
     * 不用原始 sessionId 是因为它会随请求头一起发给服务端；这里只发一个不可逆的短摘要，
     * 既保证同一 run 内恒定，又不把内部会话标识原样外泄。空白会话 id 返回 null。
     */
    fun derive(sessionId: String): String? {
        val trimmed = sessionId.trim()
        if (trimmed.isEmpty()) return null
        val digest = MessageDigest.getInstance("SHA-256").digest(trimmed.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(PREFIX.length + 32)
        hex.append(PREFIX)
        for (index in 0 until 16) {
            hex.append(HEX[(digest[index].toInt() shr 4) and 0x0F])
            hex.append(HEX[digest[index].toInt() and 0x0F])
        }
        return hex.toString()
    }

    /**
     * 把缓存键写进请求体。
     *
     * 不支持的连接一律显式移除该字段：用户自定义请求体里若带了 prompt_cache_key，
     * 留在请求里会变成一个随用户配置漂移的值，比不发更糟。
     */
    fun apply(
        request: JSONObject,
        config: AgentModelClient.ModelConfig,
        purpose: ProviderRequestPurpose,
        sessionId: String,
    ) {
        if (!supports(config, purpose)) {
            request.remove(FIELD)
            return
        }
        val key = derive(sessionId)
        if (key == null) {
            request.remove(FIELD)
            return
        }
        request.put(FIELD, key)
    }

    private val HEX = "0123456789abcdef".toCharArray()
}
