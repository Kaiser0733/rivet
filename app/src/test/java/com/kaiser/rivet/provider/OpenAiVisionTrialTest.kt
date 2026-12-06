package com.kaiser.rivet.provider

import android.graphics.Bitmap
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.VideoAttachment
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.chat.observeVision
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class OpenAiVisionTrialTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun imageRejectionRetriesAsTextAndPersistsTheResult() = runBlocking {
        MockWebServer().use { server ->
            val config = config(server)
            val request = request(config, image())
            server.enqueue(MockResponse().setResponseCode(400)
                .setBody("""{"error":{"message":"This model does not support image input"}}"""))
            server.enqueue(reply())
            server.enqueue(reply())
            val store = Runtime(config)
            val client = OpenAiCompatibleClient(config, "test")
            store.observeVision(client, config)
            val result = withTimeout(5_000) { client.streamAgent(request) {} }
            assertTrue(result.text.startsWith("This model cannot view images."))
            assertTrue(server.body().contains("image_url"))
            assertFalse(server.body().contains("image_url"))
            assertEquals(false, store.config.visionLearning[config.model]?.supportsVision)
            assertTrue(client.visionSupport(config.model) is VisionSupport.Unsupported)

            val reopened = OpenAiCompatibleClient(store.config, "test")
            assertTrue(reopened.visionSupport(config.model) is VisionSupport.Unsupported)
            withTimeout(5_000) { reopened.streamAgent(request) {} }
            assertFalse(server.body().contains("image_url"))
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun aSuccessfulImageRequestPersistsSupport() = runBlocking {
        MockWebServer().use { server ->
            val config = config(server)
            val store = Runtime(config)
            val client = OpenAiCompatibleClient(config, "test")
            store.observeVision(client, config)
            server.enqueue(reply())
            val result = withTimeout(5_000) { client.streamAgent(request(config, image())) {} }
            assertEquals("Answer", result.text)
            assertTrue(server.body().contains("image_url"))
            assertEquals(true, store.config.visionLearning[config.model]?.supportsVision)
            assertEquals(VisionSupport.Supported, VisionCapability.assess(store.config))
        }
    }

    @Test fun anImageCountScreeningRejectionThinsVideoFramesAndKeepsTheCap() = runBlocking {
        MockWebServer().use { server ->
            val config = config(server)
            val frames = (0 until 20).map { index -> image("frame-$index.png") }
            val message = AgentMessage.user("Watch the clip").copy(
                userImagePath = frames.first().path,
                userImagePaths = frames.drop(1).map { it.path },
                videoAttachments = listOf(VideoAttachment("clip.mp4", 20_000, "Attached video", frameCount = 20)),
            )
            val request = AgentRequest(
                config.model, listOf(message), "", ReasoningLevel.Default, emptyList(),
            )
            server.enqueue(MockResponse().setResponseCode(400)
                .setBody("""{"error":{"message":"input rejected by content safety screening"}}"""))
            server.enqueue(reply())
            server.enqueue(reply())
            val store = Runtime(config)
            val first = OpenAiCompatibleClient(config, "test")
            store.observeVision(first, config)

            val result = withTimeout(10_000) { first.streamAgent(request) {} }
            assertEquals("Answer", result.text)
            assertEquals(20, imageCount(server.body()))
            assertEquals(8, imageCount(server.body()))

            // A later request from a fresh client must sample under the learned cap from the start.
            val reopened = OpenAiCompatibleClient(store.config, "test")
            val again = withTimeout(10_000) { reopened.streamAgent(request) {} }
            assertEquals("Answer", again.text)
            assertEquals(8, imageCount(server.body()))
        }
    }

    private fun image(name: String = "image.png"): File = files.newFile(name).also { file ->
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        try {
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun config(server: MockWebServer): ProviderConfig {
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        return ProviderConfig("gateway", ProviderType.OpenAiCompatible, "Gateway",
            server.url("/v1").newBuilder().host("127.0.0.1").build().toString(), "unlisted-orchid")
    }

    private fun request(config: ProviderConfig, image: File) = AgentRequest(
        config.model, listOf(AgentMessage.user("Describe the image").copy(userImagePath = image.path)), "",
        ReasoningLevel.Default, emptyList(),
    )

    private fun reply() = MockResponse().setHeader("Content-Type", "text/event-stream")
        .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Answer\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n")

    private fun MockWebServer.body() = requireNotNull(takeRequest(2, TimeUnit.SECONDS)).body.readUtf8()

    private fun imageCount(body: String) = Regex("\"type\":\"image_url\"").findAll(body).count()

    private class Runtime(var config: ProviderConfig) : ProviderRuntimeSource {
        override suspend fun load() = ProviderRuntimeResult.Ready(config, "test")
        override suspend fun updateLimits(providerId: String, transform: (ProviderConfig) -> ProviderConfig) {
            assertEquals(config.id, providerId)
            config = transform(config)
        }
    }
}
