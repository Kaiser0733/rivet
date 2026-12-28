package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.ContextBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedImageVisionTest {
    private val path = "/cache/shared-in/inbox/crash.png"
    private val shared = listOf(AgentMessage.user("what's wrong here?").copy(userImagePath = path))

    @Test fun sharedImageIsEncodedIntoTheOpeningUserMessageForEveryCloudWireFormat() {
        val (messages, images) = ProviderVisionAttachments.prepare(shared, VisionSupport.Supported) {
            assertEquals(path, it)
            EncodedImage("image/jpeg", "QUJD")
        }

        val message = messages.single()
        for (wire in listOf(openAiMessages(message, images).single(), anthropicMessage(message, images),
                geminiMessage(message, images), responsesInputItems(message, images).single())) {
            assertTrue(wire.toString().contains("QUJD"))
            assertTrue(wire.toString().contains("what's wrong here?"))
        }
    }

    @Test fun anEarlierSharedImageStaysInTheRequestAfterALaterTextTurn() {
        val history = listOf(
            shared.single(),
            AgentMessage.assistant("I checked the screenshot."),
            AgentMessage.user("as you can see in the screenshot"),
        )
        val (messages, images) = ProviderVisionAttachments.prepare(history, VisionSupport.Supported) { path ->
            EncodedImage("image/jpeg", path)
        }

        assertEquals(1, images.size)
        assertEquals(path, ProviderVisionAttachments.userImages(messages.first(), images).single().base64)
        assertTrue(openAiMessages(messages.first(), images).single().toString().contains(path))
        assertEquals("as you can see in the screenshot", messages.last().text)
    }

    @Test fun aNewerSharedImageKeepsTheEarlierOneInItsOriginalMessage() {
        val newer = AgentMessage.user("this one now").copy(userImagePath = "/cache/shared-in/inbox/newer.jpg")
        val history = listOf(
            shared.single(),
            AgentMessage.assistant("I checked the first screenshot."),
            newer,
            AgentMessage.assistant("I checked the second screenshot."),
            AgentMessage.user("what changed?"),
        )
        val (messages, images) = ProviderVisionAttachments.prepare(history, VisionSupport.Supported) { path ->
            EncodedImage("image/jpeg", path)
        }

        assertEquals(2, images.size)
        assertEquals(path, ProviderVisionAttachments.userImages(messages[0], images).single().base64)
        assertEquals("/cache/shared-in/inbox/newer.jpg",
            ProviderVisionAttachments.userImages(messages[2], images).single().base64)
    }

    @Test fun contextBudgetCountsAllEarlierSharedImages() {
        val second = AgentMessage.user("second").copy(userImagePath = "/cache/shared-in/inbox/second.jpg")
        val history = listOf(shared.single(), AgentMessage.assistant("seen"), second)
        assertEquals(2, ContextBudget.attachedImageCount(history))
        assertEquals(1, ContextBudget.attachedImageCount(listOf(second)))
    }

    @Test fun carryingTheImageForwardDoesNotMutateTheEarlierTranscript() {
        val firstTurn = listOf(shared.single(), AgentMessage.assistant("I checked the screenshot."))
        val laterTurn = firstTurn + AgentMessage.user("as you can see")
        val encode = { path: String -> EncodedImage("image/jpeg", path) }
        val (preparedFirst, firstImages) = ProviderVisionAttachments.prepare(firstTurn, VisionSupport.Supported, encode = encode)
        val (preparedLater, laterImages) = ProviderVisionAttachments.prepare(laterTurn, VisionSupport.Supported, encode = encode)

        assertEquals(1, firstImages.size)
        assertEquals(1, laterImages.size)
        assertEquals(preparedFirst, preparedLater.take(preparedFirst.size))
        assertEquals(firstTurn.map { it.text }, preparedLater.take(firstTurn.size).map { it.text })
        assertTrue(preparedLater.last().text.contains("as you can see"))
    }

    @Test fun textOnlyModelGetsAnInboxPathAndNeverEncodesTheImage() {
        val (messages, images) = ProviderVisionAttachments.prepare(shared, VisionSupport.Unsupported("Text only")) {
            throw AssertionError("A text-only model must never encode the shared image")
        }

        val wire = messages.joinToString("\n") { openAiMessages(it, images).single().toString() }
        assertTrue(wire.contains("inbox/crash.png"))
        assertTrue(wire.contains("cannot view images"))
        assertFalse(wire.contains("image_url"))
        assertEquals("what's wrong here?", messages.first().text)
    }

    @Test fun anUnavailableImageLeavesTheOpeningTextAndAPlainNote() {
        val (messages, images) = ProviderVisionAttachments.prepare(shared, VisionSupport.Supported) { null }
        assertTrue(images.isEmpty())
        assertEquals("what's wrong here?", messages.first().text)
        assertTrue(messages.drop(1).any { it.text.contains("Shared image no longer available.") })
    }
}
