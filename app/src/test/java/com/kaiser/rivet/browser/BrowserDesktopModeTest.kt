package com.kaiser.rivet.browser

import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserDesktopModeTest {
    @Test fun visualBrowserDefaultsToRealDesktop() {
        assertTrue(BrowserDesktopMode.DEFAULT_DESKTOP)
        assertTrue(BrowserDesktopMode.DESKTOP_USER_AGENT.contains("X11"))
        assertTrue(BrowserDesktopMode.DESKTOP_USER_AGENT.contains("Chrome/"))
    }

    @Test fun textReaderUsesARealAndroidBrowserUserAgent() {
        assertTrue(BrowserDesktopMode.READER_USER_AGENT.contains("Android"))
        assertTrue(BrowserDesktopMode.READER_USER_AGENT.contains("Chrome/"))
        assertTrue(BrowserDesktopMode.READER_USER_AGENT.contains("Mobile"))
    }
}
