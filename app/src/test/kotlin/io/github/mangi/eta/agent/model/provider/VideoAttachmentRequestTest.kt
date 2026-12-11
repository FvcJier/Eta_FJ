package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.provider.gemini.GeminiInteractionsRequest
import io.github.mangi.eta.agent.model.provider.gemini.VertexGenerateContentRequest
import io.github.mangi.eta.agent.model.provider.openai.OpenAiChatCompletionsProvider
import io.github.mangi.eta.agent.model.provider.openai.OpenAiRequestMessages
import io.github.mangi.eta.agent.model.provider.openai.ResponsesRequestBuilder
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderTypes
import io.github.mangi.eta.data.model.ReasoningEffort
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 原生视频上传的请求构造：只验证视频块的投影与既有消息前缀不被改动。
 * 不发网络请求；Anthropic 的拒绝分支只断言错误码与不可重试。
 */
class VideoAttachmentRequestTest {

    private val video = AgentModelClient.VideoAttachment(
        reference = "data:video/mp4;base64,QUJD",
        mimeType = "video/mp4",
        bytes = 3,
        durationMillis = 12_000L,
        width = 1_920,
        height = 1_080,
    )

    private fun config(
        providerType: String = ProviderTypes.OPENAI_COMPATIBLE,
        endpointMode: String = OpenAiEndpointMode.RESPONSES,
        authMode: String = ProviderAuthModes.API_KEY,
    ) = AgentModelClient.ModelConfig(
        providerId = "test",
        providerName = "Test",
        providerType = providerType,
        providerSourceType = "",
        baseUrl = "https://example.test/v1",
        apiKey = "k",
        model = "test-model",
        modelDisplayName = "Test",
        systemPrompt = "",
        openAiEndpointMode = endpointMode,
        authMode = authMode,
        // Gemini / Vertex 的请求构造会校验思考档位：默认 OFF 会被判为「不支持关闭思考」而抛异常。
        // 这些用例只关心视频块的投影，思考档位取 DEFAULT 以绕开该校验。
        thinkingEnabled = true,
        reasoningEffort = ReasoningEffort.DEFAULT,
    )

    private fun userMessage(text: String, videos: List<AgentModelClient.VideoAttachment>) =
        AgentConversationCodec.userMessage(text, emptyList(), videos)

    @Test
    fun videoAttachment_requiresMaterializedReference() {
        assertTrue(video.isProviderReference())
        assertFalse(
            AgentModelClient.VideoAttachment(
                reference = "/data/local/tmp/a.mp4",
                mimeType = "video/mp4",
                bytes = 1,
            ).isProviderReference()
        )
    }

    @Test
    fun userMessage_appendsVideoAfterTextAndKeepsTextFirst() {
        val message = userMessage("描述这个视频", listOf(video))
        val content = message.getJSONArray("content")

        assertEquals("user", message.optString("role"))
        assertEquals(2, content.length())
        assertEquals("text", content.getJSONObject(0).optString("type"))
        assertEquals("描述这个视频", content.getJSONObject(0).optString("text"))
        assertEquals("video_url", content.getJSONObject(1).optString("type"))
        assertEquals(video.reference, content.getJSONObject(1).getJSONObject("video_url").optString("url"))
        assertEquals("video/mp4", content.getJSONObject(1).optString("mime_type"))
        assertEquals(12_000L, content.getJSONObject(1).optLong("duration_ms"))
    }

    @Test
    fun userMessage_withoutVideosStaysPlainText() {
        val message = AgentConversationCodec.userMessage("普通消息", emptyList())
        assertEquals("普通消息", message.optString("content"))
    }

    @Test
    fun responses_convertsInlineVideoToInputFile() {
        val body = ResponsesRequestBuilder.build(
            config(),
            JSONArray().put(userMessage("看视频", listOf(video))),
            JSONArray(),
        )
        val content = body.getJSONArray("input")
            .getJSONObject(0)
            .getJSONArray("content")
        val part = content.getJSONObject(1)

        assertEquals("input_file", part.optString("type"))
        assertEquals("video/mp4;base64,QUJD", part.optString("file_data"))
        assertEquals("video.mp4", part.optString("filename"))
    }

    @Test
    fun responses_convertsRemoteVideoToInputVideo() {
        val remote = video.copy(reference = "https://example.test/a.mp4")
        val body = ResponsesRequestBuilder.build(
            config(),
            JSONArray().put(userMessage("看视频", listOf(remote))),
            JSONArray(),
        )
        val part = body.getJSONArray("input")
            .getJSONObject(0)
            .getJSONArray("content")
            .getJSONObject(1)

        assertEquals("input_video", part.optString("type"))
        assertEquals("https://example.test/a.mp4", part.optString("video_url"))
    }

    @Test
    fun chatCompletions_projectsVideoUrlBlock() {
        val messages = OpenAiRequestMessages.forChatCompletions(
            JSONArray().put(userMessage("看视频", listOf(video)))
        )
        val content = messages.getJSONObject(0).getJSONArray("content")
        val part = content.getJSONObject(1)

        assertEquals("video_url", part.optString("type"))
        assertEquals(video.reference, part.getJSONObject("video_url").optString("url"))
        // 内部字段不应泄漏到协议层。
        assertFalse(part.has("mime_type"))
        assertFalse(part.has("duration_ms"))
    }

    @Test
    fun chatCompletions_keepsTextBlockUntouched() {
        val messages = OpenAiRequestMessages.forChatCompletions(
            JSONArray().put(userMessage("看视频", listOf(video)))
        )
        val content = messages.getJSONObject(0).getJSONArray("content")
        assertEquals("看视频", content.getJSONObject(0).optString("text"))
    }

    @Test
    fun chatCompletions_bodyCarriesVideo() {
        val body = OpenAiChatCompletionsProvider.buildRequestJson(
            config(endpointMode = OpenAiEndpointMode.CHAT_COMPLETIONS),
            JSONArray().put(userMessage("看视频", listOf(video))),
            JSONArray(),
        )
        val part = body.getJSONArray("messages")
            .getJSONObject(0)
            .getJSONArray("content")
            .getJSONObject(1)
        assertEquals("video_url", part.optString("type"))
    }

    @Test
    fun geminiInteractions_convertsVideoToVideoBlock() {
        val body = GeminiInteractionsRequest.build(
            config(providerType = ProviderTypes.GEMINI),
            JSONArray().put(userMessage("看视频", listOf(video))),
            JSONArray(),
        )
        val input = body.getJSONArray("input")
        val lastUser = (0 until input.length())
            .map { input.getJSONObject(it) }
            .last { it.optString("type") == "user_input" }
        val part = lastUser.getJSONArray("content").getJSONObject(1)

        assertEquals("video", part.optString("type"))
        assertEquals("video/mp4", part.optString("mime_type"))
        assertEquals("QUJD", part.optString("data"))
    }

    @Test
    fun vertex_convertsInlineVideoToInlineData() {
        val body = VertexGenerateContentRequest.build(
            config(providerType = ProviderTypes.GEMINI),
            JSONArray().put(userMessage("看视频", listOf(video))),
            JSONArray(),
        )
        val contents = body.getJSONArray("contents")
        val parts = contents.getJSONObject(contents.length() - 1).getJSONArray("parts")
        val part = parts.getJSONObject(parts.length() - 1)
        val inlineData = part.getJSONObject("inlineData")

        assertEquals("video/mp4", inlineData.optString("mimeType"))
        assertEquals("QUJD", inlineData.optString("data"))
    }

    @Test
    fun vertex_convertsRemoteVideoToFileData() {
        val remote = video.copy(reference = "gs://bucket/a.mp4")
        val body = VertexGenerateContentRequest.build(
            config(providerType = ProviderTypes.GEMINI),
            JSONArray().put(userMessage("看视频", listOf(remote))),
            JSONArray(),
        )
        val contents = body.getJSONArray("contents")
        val parts = contents.getJSONObject(contents.length() - 1).getJSONArray("parts")
        val fileData = parts.getJSONObject(parts.length() - 1).getJSONObject("fileData")

        assertEquals("gs://bucket/a.mp4", fileData.optString("fileUri"))
        assertEquals("video/mp4", fileData.optString("mimeType"))
    }

    @Test
    fun anthropic_rejectsVideoWithReadableNonRetryableFailure() {
        val failure = runCatching {
            AnthropicMessagesProvider.complete(
                ProviderRequest(
                    config = config(providerType = ProviderTypes.ANTHROPIC),
                    messages = JSONArray().put(userMessage("看视频", listOf(video))),
                    tools = JSONArray(),
                    videos = listOf(video),
                ),
                runController = io.github.mangi.eta.agent.runtime.AgentRunController(),
            )
        }.exceptionOrNull()

        assertTrue(failure is AgentModelFailure)
        failure as AgentModelFailure
        assertEquals("VIDEO_INPUT_UNSUPPORTED", failure.code)
        assertFalse(failure.retryable)
        // Throwable.message 是 String?：这里用 orEmpty() 而不是 !!，
        // 让「消息为 null」以断言失败的形式暴露，而不是变成一条无关的 NPE 堆栈。
        assertTrue(failure.message.orEmpty().contains("视频"))
    }

    @Test
    fun transcript_sanitizerDropsVideoBlocks() {
        val message = AgentConversationCodec.durableMessage(userMessage("看视频", listOf(video)))

        assertFalse(message.contentJson.contains("video_url"))
        assertFalse(message.contentJson.contains("QUJD"))
        assertTrue(message.contentJson.contains("视频"))
    }

    @Test
    fun diagnostics_recognizeVideoFields() {
        val described = ProviderParameterDiagnostics.describe(
            JSONObject()
                .put("code", "invalid_request")
                .put("param", "input[0].content[1].video_url"),
        )
        assertTrue(described != null)
        assertTrue(described!!.contains("video_url"))
    }

    @Test
    fun providerRequest_videosDefaultsToEmpty() {
        val request = ProviderRequest(config(), JSONArray(), JSONArray())
        assertTrue(request.videos.isEmpty())
        assertNull(request.toolResultImages["missing"])
    }
}
