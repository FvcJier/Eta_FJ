package io.github.mangi.eta.agent.imagegen

import io.github.mangi.eta.data.model.ImageGenAspectRatio
import io.github.mangi.eta.data.model.ImageGenBackend
import io.github.mangi.eta.data.model.ImageGenResolution
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageGenActionTest {
    @Test
    fun repeatPreservesPromptSettingsAndSelectedReferenceButRequestsOneImage() {
        val config = ImageGenRuntimeConfig(
            enabled = true,
            backend = ImageGenBackend.OPENAI_COMPATIBLE,
            model = "gpt-image-fixture",
            baseUrl = "https://example.test/v1",
            apiKey = "fixture-key",
            openAiQuality = "medium",
        )
        val selected = "img_1700000000000_89abcdef"
        val action = ImageGenAction(
            prompt = "Keep this subject and change the background to a night sky.",
            aspectRatio = ImageGenAspectRatio.RATIO_3_2,
            resolution = ImageGenResolution.R_2K,
            referenceIds = listOf(selected),
            profile = ImageGenAction.Profile.from(config),
        )
        val payload = GeneratedImageActivityPayload(repeatAction = action, sourceImageIds = listOf(selected))

        val reopened = GeneratedImageActivityPayload.decode(payload.encode())
        assertEquals(action, reopened?.repeatAction)
        assertEquals(listOf(selected), reopened?.sourceImageIds)
        assertEquals(action, ImageGenAction.decode(action.encode()))
        val args = JSONObject(action.toolArguments())
        assertEquals(1, args.getInt("count"))
        assertEquals("3:2", args.getString("aspect_ratio"))
        assertEquals(selected, args.getJSONArray("reference_images").getString(0))
        assertTrue(action.profile!!.matches(config))
        assertFalse(action.profile.matches(config.copy(baseUrl = "https://other.test/v1")))
        assertFalse(payload.encode().contains(config.apiKey))
    }

    @Test
    fun legacyPayloadStillDecodesAndReplayRejectsUnmanagedReferences() {
        val legacy = GeneratedImageActivityPayload.decode("""{"prompt":"Original","aspectRatio":"16:9"}""")
        assertEquals("Original", legacy?.prompt)
        assertNull(legacy?.repeatAction)
        val unmanaged = ImageGenAction(prompt = "Edit", referenceIds = listOf("/storage/emulated/0/photo.png"))
        assertNull(ImageGenAction.decode(unmanaged.encode()))
    }

    @Test
    fun gptRatioPickerUsesApiSizesAndLegacyAliasesMapWithoutChangingDimensions() {
        val backend = ImageGenBackend.OPENAI_COMPATIBLE
        val model = "gpt-image-fixture"
        assertEquals(
            listOf(
                ImageGenAspectRatio.AUTO,
                ImageGenAspectRatio.RATIO_1_1,
                ImageGenAspectRatio.RATIO_3_2,
                ImageGenAspectRatio.RATIO_2_3,
            ),
            ImageGenSizeMapper.supportedAspectRatios(backend, model),
        )
        for (original in ImageGenAspectRatio.entries) {
            val effective = ImageGenSizeMapper.canonicalAspectRatio(backend, model, original)
            assertEquals(ImageGenSizeMapper.openAiSize(original, model), ImageGenSizeMapper.openAiSize(effective, model))
        }
        assertEquals(
            ImageGenAspectRatio.entries,
            ImageGenSizeMapper.supportedAspectRatios(ImageGenBackend.GEMINI, "gemini-image"),
        )
    }
}
