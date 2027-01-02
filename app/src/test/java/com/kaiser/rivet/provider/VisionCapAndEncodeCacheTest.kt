package com.kaiser.rivet.provider

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Base64
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.VideoAttachment
import java.io.File
import java.net.InetAddress
import java.util.Random
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class VisionCapAndEncodeCacheTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun learnedCapRefusesNewOverCapUserPhotoBeforeSendingInsteadOfSilentLoss() = runBlocking {
        MockWebServer().use { server ->
            val config = config(server)
            val capped = VisionCapability.learnImageCap(config, config.model, config.baseUrl, maxImages = 1)
            val first = solidPng("photo-1.png", 32, 32, Color.RED)
            val second = solidPng("photo-2.png", 32, 32, Color.BLUE)
            val request = AgentRequest(
                capped.model,
                listOf(
                    AgentMessage.user("First photo").copy(userImagePath = first.path),
                    AgentMessage.assistant("Seen"),
                    AgentMessage.user("Check this new photo").copy(userImagePath = second.path),
                ),
                "",
                ReasoningLevel.Default,
                emptyList(),
            )
            server.enqueue(reply())
            val client = OpenAiCompatibleClient(capped, "test")

            val failure = runCatching { withTimeout(5_000) { client.streamAgent(request) {} } }.exceptionOrNull()
            assertTrue("expected an explicit ProviderError instead of silently dropping the new photo", failure is ProviderError)
            assertEquals("must refuse before sending a request that omits the new photo", 0, server.requestCount)
            val userText = (failure as ProviderError).text().lowercase()
            assertTrue(
                "user-facing error must explain the image limit: $userText",
                "image" in userText && ("limit" in userText || "cap" in userText || "fit" in userText || "many" in userText),
            )
        }
    }

    @Test fun reactiveImageCountRejectionDoesNotSilentlyDropNewUserPhoto() = runBlocking {
        MockWebServer().use { server ->
            val config = config(server)
            val first = solidPng("photo-1.png", 32, 32, Color.RED)
            val second = solidPng("photo-2.png", 32, 32, Color.BLUE)
            val request = AgentRequest(
                config.model,
                listOf(
                    AgentMessage.user("First photo").copy(userImagePath = first.path),
                    AgentMessage.assistant("Seen"),
                    AgentMessage.user("Check this second photo").copy(userImagePath = second.path),
                ),
                "",
                ReasoningLevel.Default,
                emptyList(),
            )
            server.enqueue(MockResponse().setResponseCode(400)
                .setBody("""{"error":{"message":"The request has too many images"}}"""))
            server.enqueue(reply())
            val client = OpenAiCompatibleClient(config, "test")

            val failure = runCatching { withTimeout(5_000) { client.streamAgent(request) {} } }.exceptionOrNull()
            assertTrue("expected ProviderError instead of silently retrying without the new photo", failure is ProviderError)
            assertEquals("must not silently resend the turn with the user's new photo stripped", 1, server.requestCount)
        }
    }

    @Test fun learnedCapKeepsEarlierUserPhotoAndProjectsOverCapBrowserShotTextOnly() = runBlocking {
        MockWebServer().use { server ->
            val config = config(server)
            val capped = VisionCapability.learnImageCap(config, config.model, config.baseUrl, maxImages = 1)
            val photo = solidPng("photo-1.png", 32, 32, Color.RED)
            val shot = solidPng("shot-1.png", 48, 48, Color.GREEN)
            val turn1 = listOf(AgentMessage.user("First photo").copy(userImagePath = photo.path))
            val turn2 = turn1 + listOf(
                AgentMessage.assistant("", listOf(AgentToolCall("shot-1", "browser_shot", "{}"))),
                AgentMessage.tools(listOf(AgentToolResult(
                    callId = "shot-1",
                    name = "browser_shot",
                    content = """{"path":"${shot.path}","vision_attached":true}""",
                    imagePath = shot.path,
                    imageMime = "image/jpeg",
                ))),
            )
            server.enqueue(reply())
            server.enqueue(reply())
            val client = OpenAiCompatibleClient(capped, "test")

            withTimeout(5_000) { client.streamAgent(agentRequest(capped, turn1)) {} }
            val firstBody = server.body()
            withTimeout(5_000) { client.streamAgent(agentRequest(capped, turn2)) {} }
            val secondBody = server.body()

            val firstWire = wireMessagesJson(firstBody)
            val secondWire = wireMessagesJson(secondBody)
            assertEquals(
                "Turn 1 user photo must remain byte-identical when a later browser_shot exceeds cap 1",
                firstWire[0],
                secondWire[0],
            )
            assertEquals(1, imageCount(secondBody))
            val toolWire = secondWire.first { it["role"]?.jsonPrimitive?.content == "tool" }
            val toolContent = toolWire["content"]!!.jsonPrimitive.content
            assertTrue("\"vision_attached\":false" in toolContent)
            assertTrue("\"vision_note\"" in toolContent)
        }
    }

    @Test fun learnedCapKeepsEarlierVideoStableWhenSecondVideoFitsRemainingSlots() = runBlocking {
        MockWebServer().use { server ->
            val config = config(server)
            val capped = VisionCapability.learnImageCap(config, config.model, config.baseUrl, maxImages = 3)
            val framesA = listOf(
                solidPng("frame-a1.png", 24, 24, Color.RED),
                solidPng("frame-a2.png", 24, 24, Color.GREEN),
            )
            val framesB = listOf(
                solidPng("frame-b1.png", 24, 24, Color.BLUE),
                solidPng("frame-b2.png", 24, 24, Color.YELLOW),
                solidPng("frame-b3.png", 24, 24, Color.CYAN),
            )
            val videoA = AgentMessage.user("Watch A").copy(
                userImagePath = framesA.first().path,
                userImagePaths = framesA.drop(1).map { it.path },
                videoAttachments = listOf(VideoAttachment("a.mp4", 4_000, "Attached video A", frameCount = framesA.size)),
            )
            val videoB = AgentMessage.user("Watch B").copy(
                userImagePath = framesB.first().path,
                userImagePaths = framesB.drop(1).map { it.path },
                videoAttachments = listOf(VideoAttachment("b.mp4", 6_000, "Attached video B", frameCount = framesB.size)),
            )
            val turn1 = listOf(videoA)
            val turn2 = listOf(videoA, AgentMessage.assistant("Watched A"), videoB)
            server.enqueue(reply())
            server.enqueue(reply())
            val client = OpenAiCompatibleClient(capped, "test")

            withTimeout(5_000) { client.streamAgent(agentRequest(capped, turn1)) {} }
            val firstBody = server.body()
            withTimeout(5_000) { client.streamAgent(agentRequest(capped, turn2)) {} }
            val secondBody = server.body()

            assertEquals(2, imageCount(firstBody))
            assertEquals(3, imageCount(secondBody))
            assertEquals(
                "earlier video turn must remain byte-identical when a later video uses remaining slots",
                wireMessagesJson(firstBody)[0],
                wireMessagesJson(secondBody)[0],
            )
        }
    }

    @Test fun unchangedFileReusesEncodedImageAcrossCallsAndTurns() {
        val file = solidPng("reused.png", 64, 64, Color.rgb(40, 120, 200))
        val first = ImageAttachmentEncoder.encodeForWire(file.absolutePath)!!
        val second = ImageAttachmentEncoder.encodeForWire(file.absolutePath)!!
        assertSame("unchanged image should reuse cached EncodedImage instance", first, second)
        assertEquals(first, second)

        val turn1 = listOf(AgentMessage.user("First").copy(userImagePath = file.absolutePath))
        val turn2 = turn1 + AgentMessage.assistant("Seen") + AgentMessage.user("Follow-up")
        val (_, images1) = ProviderVisionAttachments.prepare(turn1, VisionSupport.Supported)
        val (_, images2) = ProviderVisionAttachments.prepare(turn2, VisionSupport.Supported)
        assertSame(
            "later turns should reuse the cached EncodedImage for unchanged history",
            images1.values.single(),
            images2.values.single(),
        )
    }

    @Test fun wireAndBrowserShotEncoderSettingsDoNotShareIncompatibleCacheEntries() {
        val file = noisyPng("viewport.png", width = 1024, height = 900, seed = 1024L)
        val wire = ImageAttachmentEncoder.encodeForWire(file.absolutePath)!!
        val shot = ImageAttachmentEncoder.encodeBrowserShot(file.absolutePath)!!

        assertTrue(shot.base64.length <= ImageAttachmentEncoder.SHOT_BASE64_LIMIT)
        assertNotSame("different encoder byte limits must use distinct cache entries", wire, shot)
        assertSame(wire, ImageAttachmentEncoder.encodeForWire(file.absolutePath))
        assertSame(shot, ImageAttachmentEncoder.encodeBrowserShot(file.absolutePath))
    }

    @Test fun modifiedOrDeletedFileNeverReturnsStaleCachedEncoding() {
        val file = solidPng("mutable.png", 64, 64, Color.RED)
        val originalMtime = file.lastModified()
        val first = ImageAttachmentEncoder.encodeForWire(file.absolutePath)!!
        assertSame(first, ImageAttachmentEncoder.encodeForWire(file.absolutePath))

        writeSolidPng(file, 96, 96, Color.BLUE)
        assertTrue(file.setLastModified(originalMtime + 5_000L))
        val updated = ImageAttachmentEncoder.encodeForWire(file.absolutePath)!!
        assertNotSame("modified file must not return stale cached EncodedImage", first, updated)
        assertNotEquals(first, updated)

        val bytes = Base64.decode(updated.base64, Base64.NO_WRAP)
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)!!
        try {
            assertEquals(96, decoded.width)
            assertEquals(96, decoded.height)
            val center = decoded.getPixel(48, 48)
            assertTrue("decoded bitmap should reflect updated blue pixels", Color.blue(center) > Color.red(center))
        } finally {
            decoded.recycle()
        }

        assertTrue(file.delete())
        assertNull("deleted file must return null instead of a stale cached encoding",
            ImageAttachmentEncoder.encodeForWire(file.absolutePath))
    }

    @Test fun encodeCacheIsByteBoundedAndEvictsOldestEntries() {
        val width = 768
        val height = 576
        val pixels = IntArray(width * height)
        val rng = Random(42L)
        for (i in pixels.indices) pixels[i] = rng.nextInt() or 0xff000000.toInt()

        val firstFile = writePixelsJpeg("noise-0.jpg", width, height, pixels)
        val first = ImageAttachmentEncoder.encodeForWire(firstFile.absolutePath)!!
        assertSame("entry should be cached before cache pressure", first, ImageAttachmentEncoder.encodeForWire(firstFile.absolutePath))

        // Exceed an 8 MiB encoded-cache budget with distinct images so the oldest entry must evict.
        var accumulatedChars = first.base64.length.toLong()
        val pressureTargetChars = 12L * 1024 * 1024
        var index = 1
        while (accumulatedChars <= pressureTargetChars && index <= 128) {
            pixels[index] = pixels[index] xor 0x00ffffff
            val file = writePixelsJpeg("noise-$index.jpg", width, height, pixels)
            val encoded = ImageAttachmentEncoder.encodeForWire(file.absolutePath)!!
            accumulatedChars += encoded.base64.length.toLong()
            index++
        }
        assertTrue("test fixture should accumulate more than 12 MiB of encoded base64", accumulatedChars > pressureTargetChars)

        val reencoded = ImageAttachmentEncoder.encodeForWire(firstFile.absolutePath)!!
        assertNotSame("oldest entry must be evicted once cache byte budget is exceeded", first, reencoded)
        assertEquals("evicted entry must still re-encode deterministically", first, reencoded)
    }

    private fun config(server: MockWebServer): ProviderConfig {
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        return ProviderConfig(
            "gateway",
            ProviderType.OpenAiCompatible,
            "Gateway",
            server.url("/v1").newBuilder().host("127.0.0.1").build().toString(),
            "unlisted-orchid",
        )
    }

    private fun agentRequest(config: ProviderConfig, messages: List<AgentMessage>) =
        AgentRequest(config.model, messages, "", ReasoningLevel.Default, emptyList())

    private fun reply() = MockResponse().setHeader("Content-Type", "text/event-stream")
        .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Answer\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n")

    private fun MockWebServer.body() = requireNotNull(takeRequest(2, TimeUnit.SECONDS)).body.readUtf8()

    private fun wireMessagesJson(body: String) =
        Json.parseToJsonElement(body).jsonObject["messages"]!!.jsonArray.map { it.jsonObject }

    private fun imageCount(body: String) = Regex("\"type\":\"image_url\"").findAll(body).count()

    private fun solidPng(name: String, width: Int, height: Int, color: Int): File =
        files.newFile(name).also { writeSolidPng(it, width, height, color) }

    private fun writeSolidPng(file: File, width: Int, height: Int, color: Int) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun noisyPng(name: String, width: Int, height: Int, seed: Long): File =
        files.newFile(name).also { file ->
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                val rng = Random(seed)
                val row = IntArray(width)
                repeat(height) { y ->
                    for (x in row.indices) row[x] = rng.nextInt() or 0xff000000.toInt()
                    bitmap.setPixels(row, 0, width, 0, y, width, 1)
                }
                file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
        }

    private fun writePixelsJpeg(name: String, width: Int, height: Int, pixels: IntArray): File =
        files.newFile(name).also { file ->
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
                file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it)) }
            } finally {
                bitmap.recycle()
            }
        }
}
