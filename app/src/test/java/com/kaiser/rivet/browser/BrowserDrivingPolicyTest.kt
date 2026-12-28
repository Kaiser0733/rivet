package com.kaiser.rivet.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserDrivingPolicyTest {
    @Test fun aPageInReaderModeShowsInItsOwningChatUntilClosed() {
        val opening = BrowserUiState(
            watchSessionId = "chat-a",
            chatPage = BrowserChatPage("https://example.org"),
            chatBrowserWorking = true,
        )
        assertFalse(opening.rendererVisible)
        assertTrue(opening.chatPreviewVisible("chat-a"))
        assertFalse(opening.chatPreviewVisible("chat-b"))
        assertTrue(opening.copy(chatBrowserWorking = false).chatPreviewVisible("chat-a"))
        assertFalse(opening.copy(visible = true).chatPreviewVisible("chat-a"))
        assertFalse(opening.copy(chatPage = null).chatPreviewVisible("chat-a"))
    }

    @Test fun onlyAnActiveAgentVisualRunShowsTheChatCard() {
        assertFalse(BrowserVisualPolicy.cardVisible(false, false, true, false))
        assertFalse(BrowserVisualPolicy.cardVisible(true, false, true, false))
        assertTrue(BrowserVisualPolicy.cardVisible(true, true, true, false))
        assertFalse(BrowserVisualPolicy.cardVisible(true, true, true, true))
    }

    @Test fun visualActivityFollowsTheAgentRunAndLiveRenderer() {
        assertTrue(BrowserVisualPolicy.visualActive(true, true, true))
        assertFalse(BrowserVisualPolicy.visualActive(true, true, false))
        assertFalse(BrowserVisualPolicy.visualActive(false, true, true))
    }
}
