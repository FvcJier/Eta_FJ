package io.github.mangi.eta.agent.model.provider.openai

import io.github.mangi.eta.data.provider.ProviderConnectionProfile
import org.json.JSONArray
import org.json.JSONObject
import io.github.mangi.eta.agent.model.failover.PromptCacheKey
import io.github.mangi.eta.agent.model.provider.AgentModelClient

/** 订阅连接在无服务端存储的 Responses 中显式携带推理状态。 */
internal object SubscriptionResponsesRequest {
    fun configure(request: JSONObject, config: AgentModelClient.ModelConfig) {
        val profile = ProviderConnectionProfile.forAuthMode(config.authMode) ?: return
        if (profile == ProviderConnectionProfile.OPENAI_CODEX) {
            // Codex 走服务端托管会话，请求体字段集是固定的：未知字段会被拒绝，
            // 因此订阅通道一律不发 prompt_cache_key（包括用户自定义请求体里带来的）。
            request.remove(PromptCacheKey.FIELD)
            val unsupported = CODEX_UNSUPPORTED_FIELDS.filter(request::has)
            require(unsupported.isEmpty()) { "Codex 不支持请求参数：${unsupported.joinToString()}" }
            if (!request.has("parallel_tool_calls")) request.put("parallel_tool_calls", true)
            // Codex 订阅通道不接受 input_video / input_file 视频块：整体跳过，
            // 视频内容仍由 Eta 的抽帧兜底以图片形式发送，不静默丢弃。
            stripVideoParts(request)
        }
        if (profile == ProviderConnectionProfile.XAI_GROK) {
            request.optJSONArray("tools")?.let { tools ->
                for (index in 0 until tools.length()) {
                    val tool = tools.optJSONObject(index) ?: continue
                    if (tool.optString("type") != "function") continue
                    val parameters = tool.optJSONObject("parameters") ?: continue
                    tool.put("parameters", GrokToolSchema.project(parameters))
                }
            }
        }
        val include = request.optJSONArray("include") ?: JSONArray()
        if ((0 until include.length()).none { include.optString(it) == "reasoning.encrypted_content" }) {
            include.put("reasoning.encrypted_content")
        }
        request.put("include", include)
    }

    private fun stripVideoParts(request: JSONObject) {
        val input = request.optJSONArray("input") ?: return
        for (index in 0 until input.length()) {
            val content = input.optJSONObject(index)?.opt("content") as? JSONArray ?: continue
            for (part in content.length() - 1 downTo 0) {
                val block = content.optJSONObject(part) ?: continue
                val type = block.optString("type")
                if (type == "input_video" || type == "video_url" ||
                    (type == "input_file" && block.optString("file_data").startsWith("data:video/", ignoreCase = true))
                ) {
                    content.remove(part)
                }
            }
        }
    }

    private val CODEX_UNSUPPORTED_FIELDS = setOf("max_output_tokens", "max_tokens", "temperature", "top_p", "background", "conversation")
}
