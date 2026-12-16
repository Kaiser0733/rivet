package com.kaiser.rivet.provider

import android.graphics.Bitmap
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.storage.AgentSessionCodec
import java.net.InetAddress
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserShotPayloadJiTTest {
    @get:Rule val files = TemporaryFolder()

    private fun shot(path: String, id: String = "shot") = AgentToolResult(
        id, "browser_shot", """{"path":"$path","width":1024,"height":900,"vision_attached":true}""",
        imagePath = path, imageMime = "image/jpeg",
    )

    @Test fun noisyViewportFitsEvenWhenAGatewayEchoesItsImageInOneEvent() = runBlocking<Unit> {
        val bitmap = Bitmap.createBitmap(1024, 900, Bitmap.Config.ARGB_8888)
        val file = files.newFile("viewport.png")
        try {
            val rng = java.util.Random(1024)
            val row = IntArray(bitmap.width)
            repeat(bitmap.height) { y ->
                for (x in row.indices) row[x] = rng.nextInt() or 0xff000000.toInt()
                bitmap.setPixels(row, 0, row.size, 0, y, row.size, 1)
            }
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
        val messages = listOf(AgentMessage.user("Inspect this"),
            AgentMessage.assistant("", listOf(AgentToolCall("shot", "browser_shot", "{}"))),
            AgentMessage.tools(listOf(shot(file.path))))
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val image = request.body.clone().readUtf8().substringAfter("data:image/jpeg;base64,", "")
                        .substringBefore('"')
                    return MockResponse().setHeader("Content-Type", "text/event-stream")
                        .setBody("data: {\"echo\":\"$image\",\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n")
                }
            }
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val url = server.url("/v1").newBuilder().host("127.0.0.1").build().toString()
            val config = ProviderConfig("test", ProviderType.OpenAiCompatible, "Fixture", url, "fixture")
                .withManualVision(true)
            val result = providerClient(config, "fixture").streamAgent(
                AgentRequest(config.model, messages, "", ReasoningLevel.Default, emptyList())) {}
            assertEquals("ok", result.text)
            assertEquals(1, server.requestCount)
            val raw = server.takeRequest().body.readUtf8()
            assertTrue("a usable viewport should arrive", "data:image/jpeg;base64," in raw)
            assertTrue("reserve 32 KiB for envelope", raw.substringAfter("base64,").substringBefore('"').length <= 96 * 1024)
            assertFalse("base64" in AgentSessionCodec.encode(messages).value)
        }
    }

    @Test fun onlyTheLatestViewportInABatchIsSentAndEarlierReceiptsKeepTheirIds() {
        val group = AgentMessage.tools((1..72).map { shot("/viewport-$it.webp", "id$it") })
        var calls = 0
        val (rows, images) = ProviderVisionAttachments.prepare(listOf(group), VisionSupport.Supported) {
            calls++
            EncodedImage("image/jpeg", "A".repeat(96 * 1024))
        }
        assertEquals(1, calls)
        assertEquals(setOf("id72"), images.keys)
        val results = rows.single().toolResults
        assertEquals(group.toolResults.map { it.callId }, results.map { it.callId })
        assertTrue(results.dropLast(1).all { "\"vision_attached\":false" in it.content })
        assertTrue("\"vision_attached\":true" in results.last().content)
        assertTrue(group.toolResults.all { it.imagePath != null })
    }

    @Test fun missingOversizeAndUnsupportedViewportFallBackToHonestText() {
        val group = AgentMessage.tools(listOf(shot("/missing.webp")))
        for (encoded in listOf(null, EncodedImage("image/jpeg", "x".repeat(96 * 1024 + 4)))) {
            val (rows, images) = ProviderVisionAttachments.prepare(listOf(group), VisionSupport.Unknown) { encoded }
            assertTrue(images.isEmpty())
            val result = rows.single().toolResults.single()
            assertTrue("\"vision_attached\":false" in result.content)
            assertTrue("browser_read" in result.content)
            assertEquals("shot", result.callId)
            assertNull(result.imagePath)
        }
        val unsupported = ProviderVisionAttachments.prepare(listOf(group), VisionSupport.Unsupported("text")) {
            error("shouldn't touch the file")
        }
        assertTrue("\"vision_attached\":false" in unsupported.first.single().toolResults.single().content)
        assertEquals("/missing.webp", group.toolResults.single().imagePath)
    }

    @Test fun oversizedStreamEventDoesNotPretendTheWholeResponseExceededSixteenMegabytes() = runBlocking<Unit> {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("data: ${"a".repeat(MAX_SSE_LINE_BYTES + 1)}\n\n"))
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val url = server.url("/v1").newBuilder().host("127.0.0.1").build()
            val failure = runCatching { http.sse(okhttp3.Request.Builder().url(url).build()) {} }.exceptionOrNull()
            assertTrue(failure is ProviderError.ResponseTooLarge)
            val text = (failure as ProviderError).text()
            assertFalse(text, "16 MB" in text)
            assertTrue(text, "128" in text)
        }
    }
}
