package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.MediaInput
import com.kaiser.rivet.agent.modelMessages
import com.kaiser.rivet.agent.VideoAttachment
import com.kaiser.rivet.agent.userDisplay
import com.kaiser.rivet.chat.ComposerAttachment
import com.kaiser.rivet.chat.composerMessage
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerMultiAttachmentTest {
    @Test fun videoMetadataSeparatesTheTileFromTheProviderMessage() {
        val frames = listOf("/frames/first.jpg", "/frames/second.jpg")
        val note = "Attached video (0:21). Frames in order: 0:00, 0:02\nVideo: inbox/clip.mp4"
        val video = VideoAttachment("clip.mp4", 21_000, note, frameCount = frames.size)
        val message = composerMessage("Compare with the photo", listOf(
            ComposerAttachment("photo.jpg", image = true),
            ComposerAttachment(video.name, image = false, fileContext = note, frames = frames, video = video),
        ), sharedImageName = null) { "/inbox/$it" }

        val display = message.userDisplay()
        assertEquals("Compare with the photo", display.text)
        assertEquals(listOf("/inbox/photo.jpg"), display.images)
        assertEquals("clip.mp4", display.videos.single().video.name)
        assertEquals(frames.first(), display.videos.single().thumbnail)
        assertEquals("Compare with the photo", message.text)
        assertTrue(modelMessages(listOf(message)).any { note in it.text })
        assertEquals(listOf("/inbox/photo.jpg") + frames, message.imagePaths)
    }

    @Test fun replayRetainsVideoFramesWithoutReattachingStillPhotos() {
        val frames = listOf("/cache/video-input/frame-first.jpg", "/cache/video-input/frame-second.jpg")
        val note = "Attached video (0:21). Frames in order: 0:00, 0:02\nVideo: inbox/clip.mp4"
        val sent = AgentMessage.user(note).copy(userImagePath = "/inbox/photo.jpg", userImagePaths = frames)
        val history = listOf(sent, AgentMessage.assistant("I watched it"), AgentMessage.user("What came next?"))
        val (messages, images) = ProviderVisionAttachments.prepare(history, VisionSupport.Supported) { path ->
            EncodedImage("image/jpeg", path)
        }
        assertEquals(note, messages.first().text)
        assertEquals(listOf("/inbox/photo.jpg") + frames,
            ProviderVisionAttachments.userImages(messages.first(), images).map { it.base64 })
    }

    @Test fun nativeVideoHasOneTileAndKeepsItsMediaInput() {
        val input = MediaInput(InputModality.Video, "/inbox/native.mp4", "video/mp4")
        val message = AgentMessage.user("Attached video (0:21).").copy(mediaInputs = listOf(input))
        val display = message.userDisplay()
        assertEquals("", display.text)
        assertTrue(display.images.isEmpty())
        assertEquals("native.mp4", display.videos.single().video.name)
        assertEquals(21_000L, display.videos.single().video.durationMs)
        assertEquals(input, message.mediaInputs.single())
    }

    @Test fun bothSystemPickersReturnBatchesToTheComposer() {
        val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        val picker = root.resolve("java/com/kaiser/rivet/ui/chat/ComposerPickers.kt").readText()
        assertTrue("PickMultipleVisualMedia()" in picker)
        assertTrue("OpenMultipleDocuments()" in picker)
    }

    @Test fun sendKeepsBothImagesAndAllFileContextInOneUserMessage() {
        val first = "/inbox/first.png"
        val second = "/inbox/second.jpg"
        val accepted = composerMessage("Compare these", listOf(
            ComposerAttachment("first.png", image = true),
            ComposerAttachment("notes.txt", image = false, fileContext = "First note"),
            ComposerAttachment("second.jpg", image = true),
            ComposerAttachment("details.txt", image = false, fileContext = "Second note"),
        ), sharedImageName = null) { "/inbox/$it" }
        assertEquals(listOf(first, second), accepted.imagePaths)
        assertEquals("Compare these", accepted.text)
        val projected = modelMessages(listOf(accepted))
        assertTrue(projected.any { it.text.contains("First note") && it.text.contains("Second note") })

        val (messages, images) = ProviderVisionAttachments.prepare(projected, VisionSupport.Supported) {
            EncodedImage("image/jpeg", if (it == first) "QUJD" else "REVG")
        }
        val sent = messages.first()
        for (wire in listOf(openAiMessages(sent, images).single(), anthropicMessage(sent, images),
            geminiMessage(sent, images), responsesInputItems(sent, images).single())) {
            val json = wire.toString()
            assertTrue(json.indexOf("QUJD") in 0 until json.indexOf("REVG"))
        }
    }
}
