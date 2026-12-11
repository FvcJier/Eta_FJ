package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import java.time.OffsetDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SystemPromptTemplateTest {
    @Test
    fun resolvesKnownVariablesWithOneTimestampPerRun() {
        val source = config("Model {{model}} · {{time}} · {{ time }} · {{unknown}}")
        val time = OffsetDateTime.parse("2026-12-11T16:32:00+08:00")
        var calls = 0
        val resolved = SystemPromptTemplate.resolve(source) {
            calls++
            time
        }

        assertEquals(
            "Model qa-model · 2026-12-11T16:32:00+08:00 · 2026-12-11T16:32:00+08:00 · {{unknown}}",
            resolved.systemPrompt,
        )
        assertEquals(1, calls)
        assertEquals("Model {{model}} · {{time}} · {{ time }} · {{unknown}}", source.systemPrompt)
    }

    @Test
    fun plainPromptsDoNotReadTheClock() {
        val source = config("Use concise answers.")
        assertSame(source, SystemPromptTemplate.resolve(source) { error("Clock was not needed") })
    }

    private fun config(prompt: String) = AgentModelClient.ModelConfig(
        baseUrl = "https://example.test",
        apiKey = "",
        model = "qa-model",
        systemPrompt = prompt,
    )
}
