package io.github.mangi.eta.agent.imagegen

import io.github.mangi.eta.data.model.ImageGenAspectRatio
import io.github.mangi.eta.data.model.ImageGenResolution
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject

@Serializable
internal data class ImageGenAction(
    val prompt: String,
    val aspectRatio: ImageGenAspectRatio? = null,
    val resolution: ImageGenResolution? = null,
    val referenceIds: List<String> = emptyList(),
    val profile: Profile? = null,
) {
    @Serializable
    data class Profile(
        val backend: String,
        val model: String,
        val endpointHash: String,
        val quality: String,
        val watermark: Boolean,
        val promptExtend: Boolean,
    ) {
        fun matches(config: ImageGenRuntimeConfig): Boolean =
            backend == config.backend.wireValue && model == config.model && endpointHash == endpointHash(config)

        companion object {
            fun from(config: ImageGenRuntimeConfig): Profile = Profile(
                backend = config.backend.wireValue,
                model = config.model,
                endpointHash = endpointHash(config),
                quality = config.openAiQuality,
                watermark = config.watermark,
                promptExtend = config.promptExtend,
            )

            private fun endpointHash(config: ImageGenRuntimeConfig): String {
                val endpoint = listOf(
                    config.baseUrl, config.geminiEndpointMode, config.vertexProject, config.vertexLocation,
                ).joinToString("\n")
                return MessageDigest.getInstance("SHA-256").digest(endpoint.toByteArray()).toHexString()
            }
        }
    }

    fun encode(): String = json.encodeToString(this)

    fun toolArguments(): String = JSONObject()
        .put("prompt", prompt)
        .put("aspect_ratio", aspectRatio?.wireValue)
        .put("resolution", resolution?.wireValue)
        .put("count", 1)
        .put("reference_images", JSONArray(referenceIds))
        .toString()

    companion object {
        const val MAX_PROMPT_CHARS = 4_000
        private const val MAX_ACTION_CHARS = 28_000
        private val json = Json { ignoreUnknownKeys = true }
        private val managedReference = Regex("img_[0-9]+_[a-f0-9]{8}")

        private fun isManagedReference(id: String): Boolean = managedReference.matches(id)

        fun decode(raw: String?): ImageGenAction? {
            if (raw.isNullOrBlank() || raw.length > MAX_ACTION_CHARS) return null
            return runCatching { json.decodeFromString<ImageGenAction>(raw) }.getOrNull()?.takeIf { action ->
                action.prompt.isNotBlank() && action.prompt.length <= MAX_PROMPT_CHARS &&
                    action.referenceIds.size <= 14 && action.referenceIds.all(::isManagedReference)
            }
        }
    }
}
