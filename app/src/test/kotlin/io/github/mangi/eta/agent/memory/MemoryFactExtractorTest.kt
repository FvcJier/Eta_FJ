package io.github.mangi.eta.agent.memory

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.repository.MemoryFactCategory
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryFactExtractorTest {
    private val now = 1_700_000_000_000L

    private fun config() = AgentModelClient.ModelConfig(
        baseUrl = "https://fixture.invalid/v1",
        apiKey = "fixture",
        model = "fixture-small",
        systemPrompt = "",
        reasoningEffort = ReasoningEffort.OFF,
        thinkingEnabled = false,
    )

    private fun extractor(
        modelConfig: AgentModelClient.ModelConfig? = config(),
        reply: (ProviderRequest) -> ProviderResponse = { textReply("[]") },
    ): Pair<MemoryFactExtractor, MutableList<ProviderRequest>> {
        val requests = mutableListOf<ProviderRequest>()
        val instance = MemoryFactExtractor(
            loadConfig = { modelConfig },
            providerFor = {
                object : AgentProviderClient {
                    override val id = "fixture"
                    override val capabilities = ProviderCapabilities(
                        endpoint = EndpointKind.CHAT_COMPLETIONS,
                        streamingText = true,
                        streamingToolCalls = false,
                        imageInput = false,
                        toolResultImages = false,
                        strictTools = false,
                        parallelToolCalls = false,
                    )
                    override fun complete(
                        request: ProviderRequest,
                        runController: AgentRunController,
                        onEvent: (io.github.mangi.eta.agent.model.provider.ProviderEvent) -> Unit,
                    ): ProviderResponse {
                        requests += request
                        return reply(request)
                    }
                }
            },
            now = { now },
        )
        return instance to requests
    }

    private fun textReply(text: String, finish: String = "stop") = ProviderResponse(
        JSONObject().put("role", "assistant").put("content", text).put("finish_reason", finish),
    )

    private fun categoriesOf(text: String): List<MemoryFactCategory> =
        MemoryFactExtractor.heuristic(text, now).map { it.category }

    // ── 启发式正样本 ──

    @Test
    fun heuristicExtractsStablePreferencesAndInstructions() {
        val candidates = MemoryFactExtractor.heuristic("我喜欢喝咖啡。我习惯用深色主题。记住以后都用简体中文回答。", now)

        assertEquals(3, candidates.size)
        assertTrue(candidates.any { it.category == MemoryFactCategory.PREFERENCE })
        assertTrue(candidates.any { it.category == MemoryFactCategory.INSTRUCTION })
        assertTrue(candidates.all { it.source == MemoryFactCandidate.SOURCE_HEURISTIC })
        assertTrue(candidates.all { it.confidence >= MemoryFactExtractor.MIN_ACCEPT_CONFIDENCE })
    }

    @Test
    fun everyRequiredKeywordFamilyIsCovered() {
        assertEquals(MemoryFactCategory.PREFERENCE, categoriesOf("我喜欢喝咖啡").single())
        assertEquals(MemoryFactCategory.PREFERENCE, categoriesOf("我习惯早起").single())
        assertEquals(MemoryFactCategory.PREFERENCE, categoriesOf("我偏好深色主题").single())
        assertEquals(MemoryFactCategory.PREFERENCE, categoriesOf("我每天写日报").single())
        assertEquals(MemoryFactCategory.PREFERENCE, categoriesOf("我总是用左手写字").single())
        assertEquals(MemoryFactCategory.PREFERENCE, categoriesOf("我不要香菜").single())
        assertEquals(MemoryFactCategory.PREFERENCE, categoriesOf("我需要安静的环境").single())
        assertEquals(MemoryFactCategory.INSTRUCTION, categoriesOf("记住我的生日是三月七号").single())
        assertEquals(MemoryFactCategory.ENTITY, categoriesOf("我叫王磊").single())
        assertEquals(MemoryFactCategory.PROJECT, categoriesOf("我在开发一个记账应用").single())
    }

    @Test
    fun negativePreferenceKeywordsAreCovered() {
        assertEquals(MemoryFactCategory.PREFERENCE, categoriesOf("我不喜欢香菜").single())
        assertEquals(MemoryFactCategory.PREFERENCE, categoriesOf("我讨厌加班").single())
        assertEquals(MemoryFactCategory.PREFERENCE, categoriesOf("我不习惯早起").single())
    }

    @Test
    fun heuristicExtractsIdentityAndProjectStatements() {
        val identity = MemoryFactExtractor.heuristic("我叫王磊，是一名 Android 工程师。", now)
        assertEquals(1, identity.size)
        assertEquals(MemoryFactCategory.ENTITY, identity.single().category)
        assertTrue(identity.single().content.contains("王磊"))

        val project = MemoryFactExtractor.heuristic("我在开发一个记账应用。", now)
        assertEquals(1, project.size)
        assertEquals(MemoryFactCategory.PROJECT, project.single().category)
    }

    @Test
    fun explicitRememberInstructionGetsTheHighestConfidence() {
        val remember = MemoryFactExtractor.heuristic("记住我的生日是三月七号", now).single()
        val preference = MemoryFactExtractor.heuristic("我喜欢喝咖啡", now).single()

        assertEquals(MemoryFactCategory.INSTRUCTION, remember.category)
        assertTrue(remember.confidence > preference.confidence)
    }

    @Test
    fun temporaryStatementsExpireByDefault() {
        val temporary = MemoryFactExtractor.heuristic("我今天在家办公", now).single()

        assertEquals(MemoryFactCategory.TEMPORARY, temporary.category)
        assertEquals(now + MemoryFactExtractor.TEMPORARY_TTL_MS, temporary.expiresAt)
        assertEquals(0L, MemoryFactExtractor.heuristic("我喜欢喝咖啡", now).single().expiresAt)
    }

    @Test
    fun englishStatementsAreExtractedToo() {
        val candidates = MemoryFactExtractor.heuristic("I prefer dark mode. Remember to reply in English.", now)

        assertEquals(2, candidates.size)
        assertTrue(candidates.any { it.category == MemoryFactCategory.PREFERENCE })
        assertTrue(candidates.any { it.category == MemoryFactCategory.INSTRUCTION })
    }

    // ── 启发式负样本 ──

    @Test
    fun questionsImperativesAndOneOffRequestsAreRejected() {
        assertEquals(emptyList<MemoryFactCandidate>(), MemoryFactExtractor.heuristic("我喜欢喝什么咖啡？", now))
        assertEquals(emptyList<MemoryFactCandidate>(), MemoryFactExtractor.heuristic("帮我打开设置", now))
        assertEquals(emptyList<MemoryFactCandidate>(), MemoryFactExtractor.heuristic("请帮我把咖啡买回来", now))
        assertEquals(emptyList<MemoryFactCandidate>(), MemoryFactExtractor.heuristic("今天天气怎么样", now))
        assertEquals(emptyList<MemoryFactCandidate>(), MemoryFactExtractor.heuristic("", now))
    }

    @Test
    fun conditionalStatementsAreNotStableFacts() {
        assertEquals(emptyList<MemoryFactCandidate>(), MemoryFactExtractor.heuristic("如果下雨我就不出门", now))
        assertEquals(emptyList<MemoryFactCandidate>(), MemoryFactExtractor.heuristic("要是你方便我就过去", now))
    }

    @Test
    fun sensitiveContentIsNeverExtracted() {
        assertEquals(emptyList<MemoryFactCandidate>(), MemoryFactExtractor.heuristic("记住我的密码是 hunter2", now))
        assertEquals(emptyList<MemoryFactCandidate>(), MemoryFactExtractor.heuristic("我的 API Key 是 sk-abc", now))
        assertEquals(emptyList<MemoryFactCandidate>(), MemoryFactExtractor.heuristic("我的银行卡号是 6222", now))
    }

    @Test
    fun identityFalsePositivesAndHedgedClaimsAreDropped() {
        // 「我是想问…」同形句不是身份陈述。
        assertEquals(emptyList<MemoryFactCandidate>(), MemoryFactExtractor.heuristic("我是想问怎么改配置", now))
        // 模糊表述降低置信度后低于阈值被丢弃。
        assertEquals(emptyList<MemoryFactCandidate>(), MemoryFactExtractor.heuristic("我可能喜欢喝咖啡", now))
    }

    @Test
    fun tooShortOrTooLongContentIsRejected() {
        assertEquals(emptyList<MemoryFactCandidate>(), MemoryFactExtractor.heuristic("我喜欢", now))
        val long = "我喜欢喝咖啡" + "啊".repeat(MemoryFactExtractor.MAX_CONTENT_CHARS)
        assertEquals(emptyList<MemoryFactCandidate>(), MemoryFactExtractor.heuristic(long, now))
    }

    @Test
    fun duplicateCandidatesAreCollapsedAndCapped() {
        val candidates = MemoryFactExtractor.heuristic("我喜欢喝咖啡。我喜欢喝咖啡。", now)
        assertEquals(1, candidates.size)

        val many = (1..20).joinToString("。") { "我喜欢喝咖啡$it" }
        assertTrue(MemoryFactExtractor.heuristic(many, now).size <= MemoryFactExtractor.MAX_CANDIDATES)
    }

    // ── 模型路径 ──

    @Test
    fun modelPathUsesNonChatPurposeAndParsesJsonArray() = runBlocking {
        val (instance, requests) = extractor {
            textReply(
                """
                ```json
                [{"content":"用户喜欢深色主题","category":"preference","confidence":0.9},
                 {"content":"用户在做记账应用","category":"project","confidence":0.8}]
                ```
                """.trimIndent(),
            )
        }

        val candidates = instance.extract("我喜欢深色主题", "好的")

        assertEquals(2, candidates.size)
        assertTrue(candidates.all { it.source == MemoryFactCandidate.SOURCE_MODEL })
        assertEquals(MemoryFactCategory.PREFERENCE, candidates.first().category)
        val request = requests.single()
        // 必须是 TRANSCRIPT_REFINE 或 TITLE_GENERATION：CHAT 会污染对话并触发破甲层。
        assertEquals(ProviderRequestPurpose.TITLE_GENERATION, request.purpose)
        assertFalse(request.purpose == ProviderRequestPurpose.CHAT)
        assertEquals(0, request.effectiveTools.length())
        assertEquals(MemoryFactExtractor.SYSTEM_PROMPT, request.messages.getJSONObject(0).getString("content"))
    }

    @Test
    fun modelFailureFallsBackToHeuristicRules() = runBlocking {
        val (instance, requests) = extractor { textReply("这不是 JSON") }

        val candidates = instance.extract("我喜欢喝咖啡", "好的")

        assertEquals(1, candidates.size)
        assertEquals(MemoryFactCandidate.SOURCE_HEURISTIC, candidates.single().source)
        assertEquals(1, requests.size)
    }

    @Test
    fun missingModelConfigSkipsTheRequestEntirely() = runBlocking {
        val (instance, requests) = extractor(modelConfig = null) { error("不应调用") }

        val candidates = instance.extract("我喜欢喝咖啡")

        assertEquals(1, candidates.size)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun toolCallsAndIncompleteResponsesFallBackToHeuristic() = runBlocking {
        val (toolCall, _) = extractor { throw IllegalStateException("memory_fact_extractor_tool_call_rejected") }
        assertEquals(1, toolCall.extract("我喜欢喝咖啡").size)

        val (incomplete, _) = extractor { textReply("[]", finish = "length") }
        assertEquals(1, incomplete.extract("我喜欢喝咖啡").size)
    }

    @Test
    fun blankUserTurnReturnsNothing() = runBlocking {
        val (instance, requests) = extractor { textReply("[]") }

        assertEquals(emptyList<MemoryFactCandidate>(), instance.extract("   "))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun parseModelResponseRejectsUnusableEntries() {
        val parsed = MemoryFactExtractor.parseModelResponse(
            """
            [{"content":"","category":"preference","confidence":0.9},
             {"content":"缺类别","confidence":0.9},
             {"content":"类别未知","category":"unknown","confidence":0.9},
             {"content":"置信度过低","category":"preference","confidence":0.1},
             {"content":"含密码的口令","category":"preference","confidence":0.9},
             {"content":"有效事实","category":"preference","confidence":0.8}]
            """.trimIndent(),
            now,
        )

        assertEquals(1, parsed.size)
        assertEquals("有效事实", parsed.single().content)
        assertFalse(parsed.any { it.content.contains("密码") })
    }

    @Test
    fun parseModelResponseHandlesEmptyArrayAndGarbage() {
        assertEquals(emptyList<MemoryFactCandidate>(), MemoryFactExtractor.parseModelResponse("[]", now))
        assertEquals(emptyList<MemoryFactCandidate>(), MemoryFactExtractor.parseModelResponse("没有值得记的", now))
        assertEquals(emptyList<MemoryFactCandidate>(), MemoryFactExtractor.parseModelResponse("", now))
    }

    @Test
    fun snippetCarriesBothSidesAndSkipsBlankUserTurn() {
        val snippet = MemoryFactExtractor.buildSnippet("我喜欢咖啡", "好的，记下了")
        assertTrue(snippet!!.contains("User: 我喜欢咖啡"))
        assertTrue(snippet.contains("Assistant: 好的，记下了"))
        assertEquals(null, MemoryFactExtractor.buildSnippet("  ", "回复"))
    }
}
