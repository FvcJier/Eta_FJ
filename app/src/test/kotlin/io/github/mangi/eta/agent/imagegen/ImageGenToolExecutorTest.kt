package io.github.mangi.eta.agent.imagegen

import android.app.Application
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.model.ImageGenAspectRatio
import io.github.mangi.eta.data.model.ImageGenBackend
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageGenToolExecutorTest {
    private val context = RuntimeEnvironment.getApplication()
    private val config = ImageGenRuntimeConfig(
        enabled = true,
        backend = ImageGenBackend.OPENAI_COMPATIBLE,
        model = "gpt-image-test",
        baseUrl = "https://example.test/v1",
        apiKey = "test",
        defaultAspectRatio = ImageGenAspectRatio.RATIO_16_9,
    )

    @Test
    fun editingThirdResultSendsOnlyThatImageAndKeepsItsSourceLink() {
        val sources = listOf(0xFF0000, 0x00FF00, 0x0000FF, 0xAAAAAA).map(::png)
        val calls = mutableListOf<ImageGenRequest>()
        val executor = executor { request ->
            calls += request
            sources.take(request.count).map { ImageGenOutputImage(it, "image/png") }
        }
        val original = executor.execute(
            AgentModelClient.ToolCall(
                "initial",
                ImageGenToolCatalog.TOOL_NAME,
                """{"prompt":"Make four images","count":4}""",
            ),
        )
        val originals = requireNotNull(GeneratedImageActivityPayload.decode(original.command))
        assertEquals(4, originals.images.size)
        val selected = originals.images[2]
        val edit = ImageGenAction(
            prompt = "Change the sky",
            aspectRatio = ImageGenAspectRatio.RATIO_3_2,
            referenceIds = listOf(selected.id),
            profile = requireNotNull(originals.repeatAction).profile,
        )
        val output = executor.execute(call(edit), edit)
        val edited = requireNotNull(GeneratedImageActivityPayload.decode(output.command))
        assertEquals(edited.errorMessage, 1, edited.images.size)
        assertEquals(listOf(selected.id), edited.sourceImageIds)
        assertArrayEquals(sources[2], calls.last().referenceImages.single().bytes)
        assertEquals(listOf(4, 1), calls.map { it.count })
        assertEquals("3:2", originals.aspectRatio)
        assertNotNull(GeneratedImageStore.findById(context, selected.id))
    }

    @Test
    fun unknownNetworkOutcomeCannotRepeatInSameRun() {
        var submissions = 0
        val executor = executor {
            submissions++
            throw ImageGenException("IMAGE_GEN_NETWORK_ERROR", "Connection ended")
        }
        val action = ImageGenAction("A test image")
        val first = executor.execute(call(action), action)
        val repeated = executor.execute(call(action), action)
        assertTrue(requireNotNull(GeneratedImageActivityPayload.decode(first.command)).outcomeUnknown)
        assertEquals("IMAGE_GEN_RESULT_UNKNOWN", JSONObject(repeated.content).getString("code"))
        assertEquals(1, submissions)
    }

    private fun executor(generate: (ImageGenRequest) -> List<ImageGenOutputImage>) = ImageGenToolExecutor(
        context = context,
        conversationId = null,
        sessionKey = "imagegen-test",
        currentTurnUserImages = { emptyList() },
        runController = AgentRunController(),
        resolveConfig = { config },
        generateImages = { _, request, _ -> generate(request) },
    )

    private fun call(action: ImageGenAction) =
        AgentModelClient.ToolCall("edit", ImageGenToolCatalog.TOOL_NAME, action.toolArguments())

    private fun png(color: Int): ByteArray {
        val image = BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB)
        image.setRGB(0, 0, color)
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }
}
