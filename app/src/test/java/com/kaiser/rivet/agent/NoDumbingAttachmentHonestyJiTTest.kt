package com.kaiser.rivet.agent

import com.kaiser.rivet.chat.ComposerAttachment
import com.kaiser.rivet.chat.composerMessage
import com.kaiser.rivet.provider.EncodedImage
import com.kaiser.rivet.provider.InputModality
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderMediaAttachments
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ProviderVisionAttachments
import com.kaiser.rivet.provider.VisionSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoDumbingAttachmentHonestyJiTTest {
    @Test fun composerNotesAreSeparateLabelledObservations() {
        val message = composerMessage(
            "",
            listOf(
                ComposerAttachment("photo.jpg", image = true),
                ComposerAttachment("notes.txt", image = false,
                    fileContext = "Shared file `inbox/notes.txt` (8 B)."),
            ),
            sharedImageName = null,
        ) { "/inbox/$it" }

        assertEquals("", message.text)
        val wire = modelMessages(listOf(message))
        assertEquals("", wire.first().text)
        val observations = wire.drop(1)
        assertTrue(observations.isNotEmpty())
        assertTrue(observations.all { it.provenance == MessageProvenance.Observation })
        val text = observations.joinToString("\n") { it.text }
        assertTrue(text, "Attached image: photo.jpg" in text)
        assertTrue(text, "inbox/notes.txt" in text)
        assertTrue(text, "Attachment observation" in text)
    }

    @Test fun providerImageNotesAreObservationsAndDetachedImagesAreAnnounced() {
        val old = AgentMessage.user("first").copy(userImagePath = "/cache/inbox/old.png")
        val newer = AgentMessage.user("second").copy(userImagePath = "/cache/inbox/new.png")
        val history = listOf(old, AgentMessage.assistant("seen"), newer)

        val (messages, _) = ProviderVisionAttachments.prepare(history, VisionSupport.Supported) {
            EncodedImage("image/jpeg", it)
        }
        assertEquals("first", messages[0].text)
        assertEquals("second", messages[2].text)
        assertTrue(messages.any { "no longer attached" in it.text && "old.png" in it.text })

        val (missing, images) = ProviderVisionAttachments.prepare(listOf(old), VisionSupport.Supported) { null }
        assertTrue(images.isEmpty())
        assertEquals("first", missing.first().text)
        assertTrue(missing.drop(1).any { "Shared image no longer available." in it.text })
        assertEquals(MessageProvenance.Observation, missing.last().provenance)
    }

    @Test fun unsupportedMediaNoteIsAnObservationNotUserText() {
        val config = ProviderConfig("c1", ProviderType.OpenAi, "OpenAI",
            "https://example.com/v1", "gpt-4o-mini")
        val message = AgentMessage.user("look").copy(
            mediaInputs = listOf(MediaInput(InputModality.Image, "/no/such/file.png", "image/png")))
        val prepared = ProviderMediaAttachments.prepare(listOf(message), config, config.model)

        assertEquals("look", prepared.messages.first().text)
        val observation = prepared.messages.drop(1).single()
        assertTrue(observation.text.contains("couldn't attach this image"))
        assertEquals(MessageProvenance.Observation, observation.provenance)
    }
}
