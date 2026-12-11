package io.github.mangi.eta.agent.model.provider.openai

import org.json.JSONArray
import org.json.JSONObject
import io.github.mangi.eta.agent.model.ChatToolCallHistory
import io.github.mangi.eta.agent.model.provider.providerMessageText

/** 将 Eta 会话消息投影为 OpenAI-compatible 请求所需的系统指令结构。 */
internal object OpenAiRequestMessages {
    fun forChatCompletions(source: JSONArray): JSONArray {
        val system = collectInstructions(source, SYSTEM_ROLES)
        val copied = JSONArray().also { messages ->
            for (index in 0 until source.length()) {
                val item = source.opt(index)
                messages.put(if (item is JSONObject) JSONObject(item.toString()) else item)
            }
        }
        // system 合并前保留原始边界，不能把跨消息的工具结果误配为完整批次。
        ChatToolCallHistory.repairCompleteBatches(copied)
        return JSONArray().also { messages ->
            if (system.isNotBlank()) {
                messages.put(JSONObject().put("role", "system").put("content", system))
            }
            for (index in 0 until copied.length()) {
                val message = copied.optJSONObject(index) ?: continue
                if (message.optString("role") !in SYSTEM_ROLES) messages.put(message.apply {
                    remove("_eta_context_summary")
                    remove("_eta_compacted_users")
                    remove("_eta_summary_through_user")
                    remove("_eta_compaction_archive_id")
                    remove("_eta_compaction_prompt")
                    remove("_eta_observation")
                    remove("_eta_steering")
                    remove("_eta_message_id")
                    remove("_eta_character_profile")
                    remove("_eta_assistant_screen_context")
                    convertVideoParts()
                })
            }
        }
    }

    /**
     * Chat Completions 的视频内容块用 `video_url`，与 Eta 内部块同名不同形；
     * 只改写视频块自身，文本与图片块的键值与顺序保持原样，不影响提示缓存前缀。
     */
    private fun JSONObject.convertVideoParts() {
        val content = opt("content") as? JSONArray ?: return
        for (index in 0 until content.length()) {
            val part = content.optJSONObject(index) ?: continue
            if (part.optString("type") != "video_url") continue
            val url = part.optJSONObject("video_url")?.optString("url").orEmpty()
            if (url.isBlank()) continue
            content.put(
                index,
                JSONObject()
                    .put("type", "video_url")
                    .put("video_url", JSONObject().put("url", url)),
            )
        }
    }

    fun responsesInstructions(source: JSONArray): String =
        collectInstructions(source, RESPONSES_INSTRUCTION_ROLES)

    private fun collectInstructions(source: JSONArray, roles: Set<String>): String =
        buildList {
            for (index in 0 until source.length()) {
                val message = source.optJSONObject(index) ?: continue
                if (message.optString("role") !in roles) continue
                providerMessageText(message.opt("content"))
                    .trim()
                    .takeIf(String::isNotEmpty)
                    ?.let(::add)
            }
        }.joinToString("\n\n")

    private val SYSTEM_ROLES = setOf("system")
    private val RESPONSES_INSTRUCTION_ROLES = setOf("system", "developer")
}
