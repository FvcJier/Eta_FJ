package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

internal object SystemPromptTemplate {
    // Android 的 ICU 正则实现不接受未转义的右花括号；两端都转义才能跨 JVM/Android 使用。
    private val placeholders = Regex("""\{\{\s*(model|time)\s*\}\}""")

    fun resolve(
        config: AgentModelClient.ModelConfig,
        now: () -> OffsetDateTime = OffsetDateTime::now,
    ): AgentModelClient.ModelConfig {
        val prompt = config.systemPrompt
        if (!placeholders.containsMatchIn(prompt)) return config
        val timestamp by lazy { now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME) }
        return config.copy(
            systemPrompt = placeholders.replace(prompt) { match ->
                if (match.groupValues[1] == "model") config.model else timestamp
            },
        )
    }
}
