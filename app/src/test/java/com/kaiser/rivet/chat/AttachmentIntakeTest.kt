package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.MAX_VIDEO_BYTES
import com.kaiser.rivet.agent.MAX_VIDEO_DURATION_MS
import com.kaiser.rivet.agent.attachmentType
import com.kaiser.rivet.agent.videoRefusal
import com.kaiser.rivet.agent.videoSamplingPlan
import com.kaiser.rivet.provider.InputModality
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ResolvedInputs
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AttachmentIntakeTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun samplingStaysWithinTheIntervalAndFrameBudget() {
        assertTrue(videoSamplingPlan(0).isEmpty())
        assertEquals(listOf(0L, 2000L, 4000L), videoSamplingPlan(5000))
        assertEquals((0 until 20).map { it * 4500L }, videoSamplingPlan(90_000))
        assertEquals((0 until 20).map { it * 30_000L }, videoSamplingPlan(MAX_VIDEO_DURATION_MS))
        assertTrue(videoSamplingPlan(MAX_VIDEO_DURATION_MS + 1).isEmpty())
    }

    @Test fun knownCapabilitiesAndWireFormatChooseAWatchableVideoRoute() {
        fun inputs(vararg supported: InputModality) = ResolvedInputs(supported.associateWith { true })
        val images = inputs(InputModality.Image)
        val native = inputs(InputModality.Video)
        assertEquals(AttachmentRoute.Frames, attachmentDecision(InputModality.Video, images, false, 100).route)
        assertEquals(AttachmentRoute.Inline, attachmentDecision(InputModality.Video, native, true, 100).route)
        assertEquals(AttachmentRoute.Frames,
            attachmentDecision(InputModality.Video, inputs(InputModality.Image, InputModality.Video), true, 100).route)
        assertNull(attachmentDecision(InputModality.Video, native, false, 100).route)
        assertNull(attachmentDecision(InputModality.Video, inputs(), true, 100).route)

        for (type in listOf(InputModality.Audio, InputModality.Pdf)) {
            assertEquals(AttachmentRoute.Inline, attachmentDecision(type, inputs(type), true, 100).route)
            assertNull(attachmentDecision(type, inputs(type), false, 100).route)
            assertNull(attachmentDecision(type, inputs(), true, 100).route)
        }
    }

    @Test fun sizeAndDurationRefusalsNameTheirCause() {
        val images = ResolvedInputs(mapOf(InputModality.Image to true))
        val refusal = attachmentDecision(InputModality.Video, images, false, MAX_VIDEO_BYTES + 1)
        assertNull(refusal.route)
        assertEquals("Videos must be 50 MB or smaller.", refusal.refusal)
        assertEquals("Videos must be 10 minutes or shorter.", videoRefusal(MAX_VIDEO_BYTES, MAX_VIDEO_DURATION_MS + 1))
        assertNull(videoRefusal(MAX_VIDEO_BYTES, MAX_VIDEO_DURATION_MS))
    }

    @Test fun aSharedTextFileEntersTheRequestAsAChipNotInlineContent() = runTest {
        val content = "This text must wait until the model reads the file."
        val saved = files.newFile("notes.txt").apply { writeText(content) }
        val config = ProviderConfig("route", ProviderType.OpenAiCompatible, "Route", "https://example.invalid", "custom")
        val (attachment, refusal) = prepareAttachment(saved, files.root, config)
        assertNull(refusal)
        assertTrue(attachment != null)
        val message = composerMessage("", listOf(attachment!!), null) { it }
        assertFalse(message.text.contains(content))
        val observations = message.attachmentObservations.joinToString("\n")
        assertTrue(observations.contains("notes.txt"))
        assertTrue(observations.contains("${saved.length()} B"))
    }

    @Test fun anOldInlineSharedFileMessageStillLoadsUnchanged() = runTest {
        val old = "Shared file `inbox/old.txt`\n\n```\nold contents\n```"
        val message = com.kaiser.rivet.agent.AgentMessage.user(old)
        assertEquals(old, message.text)
    }

    @Test fun byteSignaturesDisambiguateTheNameAndARefusedFileStaysInTheInbox() = runTest {
        val saved = files.newFile("image.jpg").apply { writeText("%PDF-1.7\n") }
        assertEquals(InputModality.Pdf, attachmentType(saved)?.input)
        val config = ProviderConfig("route", ProviderType.OpenAiCompatible, "Route", "https://example.invalid", "custom")
        val (attachment, refusal) = prepareAttachment(saved, files.root, config)
        assertNull(attachment)
        assertEquals("This model can't take PDFs.", refusal)
        assertTrue(saved.isFile)
        val videoName = files.newFile("movie.mp4").apply { writeText("This is a plain UTF-8 file.") }
        assertEquals(InputModality.Text, attachmentType(videoName)?.input)
    }
}
