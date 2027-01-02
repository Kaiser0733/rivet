package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.MessageProvenance
import com.kaiser.rivet.agent.ProjectImageInput
import com.kaiser.rivet.agent.VideoAttachment
import com.kaiser.rivet.storage.AgentSessionCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionCapSelectionTest {
    private val encodeByPath: (String) -> EncodedImage = { path -> EncodedImage("image/jpeg", path) }

    private fun browserShot(callId: String, path: String) = listOf(
        AgentMessage.assistant("", listOf(AgentToolCall(callId, "browser_shot", "{}"))),
        AgentMessage.tools(listOf(AgentToolResult(
            callId = callId,
            name = "browser_shot",
            content = """{"path":"$path","vision_attached":true}""",
            imagePath = path,
            imageMime = "image/jpeg",
        ))),
    )

    private fun projectImage(callId: String, path: String, cachePath: String) = listOf(
        AgentMessage.assistant("", listOf(AgentToolCall(callId, "read_image", """{"path":"$path"}"""))),
        AgentMessage.tools(listOf(AgentToolResult(
            callId = callId,
            name = "read_image",
            content = """{"path":"$path","image_input":"Attached for vision."}""",
            projectImages = listOf(ProjectImageInput(path, cachePath)),
        ))),
    )

    private fun projectVideo(callId: String, name: String, frameCachePaths: List<String>) = listOf(
        AgentMessage.assistant("", listOf(AgentToolCall(callId, "read_video", """{"path":"$name"}"""))),
        AgentMessage.tools(listOf(AgentToolResult(
            callId = callId,
            name = "read_video",
            content = """{"path":"$name","image_input":"Attached for vision."}""",
            videoFrames = frameCachePaths.mapIndexed { index, cachePath ->
                ProjectImageInput("$name (0:0${index * 2})", cachePath)
            },
        ))),
    )

    private fun userVideo(text: String, name: String, frames: List<String>) = AgentMessage.user(text).copy(
        userImagePath = frames.first(),
        userImagePaths = frames.drop(1),
        videoAttachments = listOf(VideoAttachment(name, frames.size * 2_000L, "Attached video ($name)", frameCount = frames.size)),
    )

    private fun allWireViews(message: AgentMessage, images: Map<String, EncodedImage>): List<String> = listOf(
        openAiMessages(message, images).toString(),
        anthropicMessage(message, images).toString(),
        geminiMessage(message, images).toString(),
        responsesInputItems(message, images).toString(),
    )

    @Test fun userPhotoBeforeBrowserShotKeepsPhotoAndProjectsShotTextOnlyUnderCap() {
        val photo = "/inbox/first-photo.jpg"
        val turn1 = listOf(AgentMessage.user("Check my photo").copy(userImagePath = photo))
        val turn2 = turn1 + browserShot("shot-1", "/tmp/shot-1.png")

        val (prep1, img1) = ProviderVisionAttachments.prepare(
            turn1, VisionSupport.Supported, videoFrameLimit = 1, encode = encodeByPath,
        )
        val (prep2, img2) = ProviderVisionAttachments.prepare(
            turn2, VisionSupport.Supported, videoFrameLimit = 1, encode = encodeByPath,
        )

        assertEquals(1, img2.size)
        assertEquals(listOf(photo), ProviderVisionAttachments.userImages(prep2[0], img2).map { it.base64 })
        assertEquals(
            "a later browser_shot must not displace an earlier user photo across any wire format",
            allWireViews(prep1[0], img1),
            allWireViews(prep2[0], img2),
        )
        val shotResult = prep2.last { it.role == AgentRole.Tool }.toolResults.single()
        assertTrue(ProviderVisionAttachments.toolImages(shotResult, img2).isEmpty())
        assertNull(shotResult.imagePath)
        assertTrue("over-cap screenshot must explicitly mark vision_attached=false", "\"vision_attached\":false" in shotResult.content)
        assertTrue("over-cap screenshot must explain the omission in vision_note", "\"vision_note\"" in shotResult.content)
    }

    @Test fun userPhotoBeforeProjectImageKeepsPhotoAndMarksProjectImageOmittedUnderCap() {
        val photo = "/inbox/first-photo.jpg"
        val turn1 = listOf(AgentMessage.user("Compare with repo image").copy(userImagePath = photo))
        val turn2 = turn1 + projectImage("read-1", "shots/screen.png", "/cache/screen.png")

        val (prep1, img1) = ProviderVisionAttachments.prepare(
            turn1, VisionSupport.Supported, videoFrameLimit = 1, encode = encodeByPath,
        )
        val (prep2, img2) = ProviderVisionAttachments.prepare(
            turn2, VisionSupport.Supported, videoFrameLimit = 1, encode = encodeByPath,
        )

        assertEquals(1, img2.size)
        assertEquals(listOf(photo), ProviderVisionAttachments.userImages(prep2[0], img2).map { it.base64 })
        assertEquals(allWireViews(prep1[0], img1), allWireViews(prep2[0], img2))
        val toolResult = prep2.last { it.role == AgentRole.Tool }.toolResults.single()
        assertTrue(ProviderVisionAttachments.toolImages(toolResult, img2).isEmpty())
        assertFalse("over-cap project image must not still claim Attached for vision.", "Attached for vision." in toolResult.content)
        assertTrue("\"vision_note\"" in toolResult.content)
        assertTrue("shots/screen.png" in toolResult.content)
    }

    @Test fun projectImageBeforeBrowserShotKeepsProjectImageUnderCap() {
        val turn1 = listOf(AgentMessage.user("Inspect")) +
            projectImage("read-1", "shots/first.png", "/cache/first.png")
        val turn2 = turn1 + browserShot("shot-1", "/tmp/shot-1.png")

        val (prep1, img1) = ProviderVisionAttachments.prepare(
            turn1, VisionSupport.Supported, videoFrameLimit = 1, encode = encodeByPath,
        )
        val (prep2, img2) = ProviderVisionAttachments.prepare(
            turn2, VisionSupport.Supported, videoFrameLimit = 1, encode = encodeByPath,
        )

        assertEquals(1, img2.size)
        val firstTool = prep2[2].toolResults.single()
        assertEquals(listOf("/cache/first.png"), ProviderVisionAttachments.toolImages(firstTool, img2).map { it.image.base64 })
        assertEquals(allWireViews(prep1[2], img1), allWireViews(prep2[2], img2))
        val shotResult = prep2.last { it.role == AgentRole.Tool }.toolResults.single()
        assertTrue(ProviderVisionAttachments.toolImages(shotResult, img2).isEmpty())
        assertNull(shotResult.imagePath)
        assertTrue("\"vision_attached\":false" in shotResult.content)
    }

    @Test fun mixedHistoryCapAllocatesStrictlyInMessageOrderAcrossTurns() {
        val step1 = listOf(AgentMessage.user("Photo 1").copy(userImagePath = "/inbox/photo-1.jpg"))
        val step2 = step1 + projectImage("read-1", "shots/proj-1.png", "/cache/proj-1.png")
        val step3 = step2 + browserShot("shot-1", "/tmp/shot-1.png")
        val step4 = step3 + AgentMessage.assistant("Done") +
            AgentMessage.user("Photo 2").copy(userImagePath = "/inbox/photo-2.jpg")

        val (p1, i1) = ProviderVisionAttachments.prepare(step1, VisionSupport.Supported, videoFrameLimit = 2, encode = encodeByPath)
        val (p2, i2) = ProviderVisionAttachments.prepare(step2, VisionSupport.Supported, videoFrameLimit = 2, encode = encodeByPath)
        val (p3, i3) = ProviderVisionAttachments.prepare(step3, VisionSupport.Supported, videoFrameLimit = 2, encode = encodeByPath)
        val (p4, i4) = ProviderVisionAttachments.prepare(step4, VisionSupport.Supported, videoFrameLimit = 2, encode = encodeByPath)

        assertEquals(1, i1.size)
        assertEquals(2, i2.size)
        assertEquals(2, i3.size)
        assertEquals(2, i4.size)

        // Turn 1 photo and Turn 2 project image occupy the cap; later turns must not rewrite them.
        assertEquals(allWireViews(p1[0], i1), allWireViews(p2[0], i2))
        for (idx in p2.indices) {
            assertEquals("step 3 rewrote prefix item $idx", allWireViews(p2[idx], i2), allWireViews(p3[idx], i3))
            assertEquals("step 4 rewrote prefix item $idx", allWireViews(p2[idx], i2), allWireViews(p4[idx], i4))
        }
        assertEquals(listOf("/inbox/photo-1.jpg"), ProviderVisionAttachments.userImages(p4[0], i4).map { it.base64 })
        assertEquals(
            listOf("/cache/proj-1.png"),
            ProviderVisionAttachments.toolImages(p4[2].toolResults.single(), i4).map { it.image.base64 },
        )
    }

    @Test fun overCapUserPhotoEmitsExplicitObservationInsteadOfSilentLoss() {
        val history = listOf(
            AgentMessage.user("First photo").copy(userImagePath = "/inbox/first.jpg"),
            AgentMessage.assistant("Seen"),
            AgentMessage.user("Second photo").copy(userImagePath = "/inbox/second.jpg"),
        )

        val (prepared, images) = ProviderVisionAttachments.prepare(
            history, VisionSupport.Supported, videoFrameLimit = 1, encode = encodeByPath,
        )

        assertEquals(1, images.size)
        assertEquals(listOf("/inbox/first.jpg"), ProviderVisionAttachments.userImages(prepared[0], images).map { it.base64 })
        val secondUser = prepared.single { it.role == AgentRole.User && it.text == "Second photo" }
        assertTrue("dropped photo must not remain listed as attached on the wire message", secondUser.imagePaths.isEmpty())
        assertTrue(ProviderVisionAttachments.userImages(secondUser, images).isEmpty())
        val observations = prepared.filter { it.provenance == MessageProvenance.Observation }
        assertTrue(
            "over-cap user photo must emit an explicit observation naming the omitted image",
            observations.any { "second.jpg" in it.text },
        )
        assertFalse(
            "over-cap user photo must not be misreported as missing on disk",
            observations.any { "no longer available" in it.text.lowercase() },
        )
    }

    @Test fun overCapProjectImageUpdatesToolResultInsteadOfClaimingAttached() {
        val history = listOf(AgentMessage.user("Inspect both")) +
            projectImage("read-1", "shots/first.png", "/cache/first.png") +
            projectImage("read-2", "shots/second.png", "/cache/second.png")

        val (prepared, images) = ProviderVisionAttachments.prepare(
            history, VisionSupport.Supported, videoFrameLimit = 1, encode = encodeByPath,
        )

        assertEquals(1, images.size)
        val toolRows = prepared.filter { it.role == AgentRole.Tool }
        val firstResult = toolRows[0].toolResults.single()
        val secondResult = toolRows[1].toolResults.single()
        assertEquals(listOf("/cache/first.png"), ProviderVisionAttachments.toolImages(firstResult, images).map { it.image.base64 })
        assertTrue(ProviderVisionAttachments.toolImages(secondResult, images).isEmpty())
        assertFalse("over-cap project image must not claim to be attached", "Attached for vision." in secondResult.content)
        assertTrue("\"vision_note\"" in secondResult.content)
        assertTrue("shots/second.png" in secondResult.content)
    }

    @Test fun secondUserVideoNeverRewritesEarlierVideoFramesUnderCap() {
        val framesA = listOf("/cache/video-input/frame-a1.jpg", "/cache/video-input/frame-a2.jpg")
        val framesB = listOf(
            "/cache/video-input/frame-b1.jpg",
            "/cache/video-input/frame-b2.jpg",
            "/cache/video-input/frame-b3.jpg",
        )
        val turn1 = listOf(userVideo("Watch clip A", "a.mp4", framesA))
        val turn2 = turn1 + AgentMessage.assistant("Watched A") + userVideo("Watch clip B", "b.mp4", framesB)

        // Cap 2: clip A fills the budget; appending clip B must keep [A1, A2] untouched rather than [A1, B3].
        val (p1Cap2, i1Cap2) = ProviderVisionAttachments.prepare(turn1, VisionSupport.Supported, videoFrameLimit = 2, encode = encodeByPath)
        val (p2Cap2, i2Cap2) = ProviderVisionAttachments.prepare(turn2, VisionSupport.Supported, videoFrameLimit = 2, encode = encodeByPath)
        assertEquals(framesA, ProviderVisionAttachments.userImages(p1Cap2[0], i1Cap2).map { it.base64 })
        assertEquals(framesA, ProviderVisionAttachments.userImages(p2Cap2[0], i2Cap2).map { it.base64 })
        assertEquals(allWireViews(p1Cap2[0], i1Cap2), allWireViews(p2Cap2[0], i2Cap2))
        val videoBCap2 = p2Cap2.single { it.role == AgentRole.User && it.text == "Watch clip B" }
        assertTrue(ProviderVisionAttachments.userImages(videoBCap2, i2Cap2).isEmpty())
        assertTrue(p2Cap2.any { it.provenance == MessageProvenance.Observation })

        // Cap 3: clip A keeps [A1, A2] byte-identical; clip B samples only within the 1 remaining slot.
        val (p1Cap3, i1Cap3) = ProviderVisionAttachments.prepare(turn1, VisionSupport.Supported, videoFrameLimit = 3, encode = encodeByPath)
        val (p2Cap3, i2Cap3) = ProviderVisionAttachments.prepare(turn2, VisionSupport.Supported, videoFrameLimit = 3, encode = encodeByPath)
        assertEquals(framesA, ProviderVisionAttachments.userImages(p2Cap3[0], i2Cap3).map { it.base64 })
        assertEquals(allWireViews(p1Cap3[0], i1Cap3), allWireViews(p2Cap3[0], i2Cap3))
        val videoBCap3 = p2Cap3.single { it.role == AgentRole.User && it.text == "Watch clip B" }
        assertEquals(listOf(framesB.first()), ProviderVisionAttachments.userImages(videoBCap3, i2Cap3).map { it.base64 })
    }

    @Test fun secondProjectVideoNeverRewritesEarlierProjectVideoFramesUnderCap() {
        val framesA = listOf("/cache/proj-a1.jpg", "/cache/proj-a2.jpg")
        val framesB = listOf("/cache/proj-b1.jpg", "/cache/proj-b2.jpg", "/cache/proj-b3.jpg")
        val turn1 = listOf(AgentMessage.user("Watch project clip A")) + projectVideo("vid-1", "a.mp4", framesA)
        val turn2 = turn1 + projectVideo("vid-2", "b.mp4", framesB)

        val (p1Cap2, i1Cap2) = ProviderVisionAttachments.prepare(turn1, VisionSupport.Supported, videoFrameLimit = 2, encode = encodeByPath)
        val (p2Cap2, i2Cap2) = ProviderVisionAttachments.prepare(turn2, VisionSupport.Supported, videoFrameLimit = 2, encode = encodeByPath)
        assertEquals(framesA, ProviderVisionAttachments.toolImages(p2Cap2[2].toolResults.single(), i2Cap2).map { it.image.base64 })
        assertEquals(allWireViews(p1Cap2[2], i1Cap2), allWireViews(p2Cap2[2], i2Cap2))
        val vid2Cap2 = p2Cap2.last { it.role == AgentRole.Tool }.toolResults.single()
        assertTrue(ProviderVisionAttachments.toolImages(vid2Cap2, i2Cap2).isEmpty())
        assertTrue("\"vision_note\"" in vid2Cap2.content)

        val (p1Cap3, i1Cap3) = ProviderVisionAttachments.prepare(turn1, VisionSupport.Supported, videoFrameLimit = 3, encode = encodeByPath)
        val (p2Cap3, i2Cap3) = ProviderVisionAttachments.prepare(turn2, VisionSupport.Supported, videoFrameLimit = 3, encode = encodeByPath)
        assertEquals(framesA, ProviderVisionAttachments.toolImages(p2Cap3[2].toolResults.single(), i2Cap3).map { it.image.base64 })
        assertEquals(allWireViews(p1Cap3[2], i1Cap3), allWireViews(p2Cap3[2], i2Cap3))
        val vid2Cap3 = p2Cap3.last { it.role == AgentRole.Tool }.toolResults.single()
        assertEquals(listOf(framesB.first()), ProviderVisionAttachments.toolImages(vid2Cap3, i2Cap3).map { it.image.base64 })
    }

    @Test fun newVideoAfterEarlierPhotoSamplesWithinRemainingCapacity() {
        val photo = "/inbox/photo.jpg"
        val framesB = (0 until 6).map { "/cache/video-input/frame-b$it.jpg" }
        val turn1 = listOf(AgentMessage.user("Photo first").copy(userImagePath = photo))
        val turn2 = turn1 + AgentMessage.assistant("Noted") + userVideo("Now watch clip", "b.mp4", framesB)

        val (p1, i1) = ProviderVisionAttachments.prepare(turn1, VisionSupport.Supported, videoFrameLimit = 3, encode = encodeByPath)
        val (p2, i2) = ProviderVisionAttachments.prepare(turn2, VisionSupport.Supported, videoFrameLimit = 3, encode = encodeByPath)

        assertEquals(listOf(photo), ProviderVisionAttachments.userImages(p2[0], i2).map { it.base64 })
        assertEquals(allWireViews(p1[0], i1), allWireViews(p2[0], i2))
        val videoMsg = p2.single { it.role == AgentRole.User && it.text == "Now watch clip" }
        // Remaining capacity after photo is 2: evenlySpaced(6, 2) keeps the first and last frame.
        assertEquals(
            listOf(framesB.first(), framesB.last()),
            ProviderVisionAttachments.userImages(videoMsg, i2).map { it.base64 },
        )
    }

    @Test fun videoSelectionAndWirePrefixStayIdenticalAfterSessionReopen() {
        val framesA = listOf("/cache/video-input/frame-a1.jpg", "/cache/video-input/frame-a2.jpg")
        val framesB = listOf("/cache/video-input/frame-b1.jpg", "/cache/video-input/frame-b2.jpg", "/cache/video-input/frame-b3.jpg")
        val history = listOf(
            userVideo("Clip A", "a.mp4", framesA),
            AgentMessage.assistant("Watched A"),
            userVideo("Clip B", "b.mp4", framesB),
        )
        val reopened = AgentSessionCodec.decode(AgentSessionCodec.encode(history).value)

        val (liveMessages, liveImages) = ProviderVisionAttachments.prepare(
            history, VisionSupport.Supported, videoFrameLimit = 3, encode = encodeByPath,
        )
        val (reopenedMessages, reopenedImages) = ProviderVisionAttachments.prepare(
            reopened, VisionSupport.Supported, videoFrameLimit = 3, encode = encodeByPath,
        )

        assertEquals(framesA, ProviderVisionAttachments.userImages(reopenedMessages[0], reopenedImages).map { it.base64 })
        assertEquals(liveImages, reopenedImages)
        assertEquals(liveMessages, reopenedMessages)
        assertEquals(allWireViews(liveMessages[0], liveImages), allWireViews(reopenedMessages[0], reopenedImages))
    }

    @Test fun prepareSelectsBeforeEncodingAndSkipsOverCapHistory() {
        val shotHistory = (1..10).flatMap { index -> browserShot("shot-$index", "/tmp/shot-$index.png") }
        val encodedShots = mutableListOf<String>()
        val (_, shotImages) = ProviderVisionAttachments.prepare(
            shotHistory, VisionSupport.Supported, videoFrameLimit = 2,
        ) { path ->
            encodedShots += path
            EncodedImage("image/jpeg", path)
        }
        assertEquals(2, shotImages.size)
        assertEquals(
            "over-cap screenshots must never be decoded or encoded",
            listOf("/tmp/shot-1.png", "/tmp/shot-2.png"),
            encodedShots,
        )

        val framesB = (0 until 6).map { "/cache/video-input/frame-b$it.jpg" }
        val mixed = listOf(
            AgentMessage.user("Photo 1").copy(userImagePath = "/inbox/p1.jpg"),
            AgentMessage.assistant("Seen"),
            AgentMessage.user("Photo 2").copy(userImagePath = "/inbox/p2.jpg"),
            AgentMessage.assistant("Seen"),
            userVideo("Clip B", "b.mp4", framesB),
        ) + browserShot("shot-late", "/tmp/late.png")
        val encodedMixed = mutableListOf<String>()
        val (_, mixedImages) = ProviderVisionAttachments.prepare(
            mixed, VisionSupport.Supported, videoFrameLimit = 2,
        ) { path ->
            encodedMixed += path
            EncodedImage("image/jpeg", path)
        }
        assertEquals(2, mixedImages.size)
        assertEquals(
            "only selected attachments within capacity should reach the encoder",
            listOf("/inbox/p1.jpg", "/inbox/p2.jpg"),
            encodedMixed,
        )
    }
}
