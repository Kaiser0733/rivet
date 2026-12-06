package com.kaiser.rivet.ui.chat

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.provider.EncodedImage
import com.kaiser.rivet.provider.ProviderVisionAttachments
import com.kaiser.rivet.provider.VisionSupport
import com.kaiser.rivet.storage.AgentSessionCodec
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class VideoAttachmentTranscriptTest {
    @get:Rule val compose = createComposeRule()

    @Test fun storedVideoIsOneTileWhileTheProviderReceivesItsNoteAndFrames() {
        val note = "Attached video (0:21). Frames in order: 0:00, 0:02\nVideo: inbox/clip.mp4"
        val paths = listOf("/cache/video-input/frame-first.jpg", "/cache/video-input/frame-second.jpg")
        val sent = AgentMessage.user("What happened?\n\n$note").copy(
            userImagePath = paths.first(), userImagePaths = paths.drop(1),
        )
        val restored = AgentSessionCodec.decode(AgentSessionCodec.encode(listOf(sent)).value).single()
        val (messages, images) = ProviderVisionAttachments.prepare(listOf(restored), VisionSupport.Supported) { path ->
            EncodedImage("image/jpeg", path)
        }
        assertEquals("What happened?\n\n$note", messages.single().text)
        assertEquals(paths, ProviderVisionAttachments.userImages(messages.single(), images).map { it.base64 })

        compose.setContent { MessageRow(restored) }
        compose.onNodeWithText("What happened?").assertExists()
        compose.onAllNodesWithText("clip.mp4").assertCountEquals(1)
        compose.onNodeWithText("0:21").assertExists()
        compose.onNodeWithText("Frames in order", substring = true).assertDoesNotExist()
        compose.onAllNodesWithText("Shared image no longer available.").assertCountEquals(0)
    }
}
