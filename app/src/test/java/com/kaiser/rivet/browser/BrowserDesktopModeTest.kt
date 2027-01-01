package com.kaiser.rivet.browser

import java.util.Locale
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserDesktopModeTest {
    @Test fun visualBrowserDefaultsToMobileChromeLikeAndroid() {
        assertFalse(BrowserDesktopMode.DEFAULT_DESKTOP)
        val ua = BrowserDesktopMode.mobileUserAgent(123, "Pixel 9", "15")
        assertTrue(ua.contains("Android 15; Pixel 9"))
        assertTrue(ua.contains("Chrome/123.0.0.0 Mobile"))
        assertFalse(ua.contains("wv"))
        assertFalse(ua.contains("Version/4.0"))
        assertFalse(ua.contains("X11"))
    }

    @Test fun desktopLayoutUsesDesktopChromeWhenTheUserAsks() {
        val ua = BrowserDesktopMode.desktopUserAgent(123)
        assertTrue(ua.contains("X11"))
        assertTrue(ua.contains("Chrome/123.0.0.0"))
    }

    @Test fun textReaderUsesARealAndroidBrowserUserAgent() {
        assertTrue(BrowserDesktopMode.READER_USER_AGENT.contains("Android"))
        assertTrue(BrowserDesktopMode.READER_USER_AGENT.contains("Chrome/"))
        assertTrue(BrowserDesktopMode.READER_USER_AGENT.contains("Mobile"))
        assertFalse(BrowserDesktopMode.READER_USER_AGENT.contains("wv"))
    }

    @Test fun acceptLanguageMatchesTheDeviceLocale() {
        assertTrue(BrowserDesktopMode.acceptLanguage(Locale.forLanguageTag("en-IN")) == "en-IN,en;q=0.9")
        assertTrue(BrowserDesktopMode.acceptLanguage(Locale.forLanguageTag("en")) == "en")
    }
}
