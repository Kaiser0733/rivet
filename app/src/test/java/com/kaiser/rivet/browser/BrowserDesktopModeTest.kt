package com.kaiser.rivet.browser

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserDesktopModeTest {
    private fun mobileUserAgent(major: Int, model: String, release: String): String? {
        val method = BrowserDesktopMode::class.java.methods.firstOrNull {
            it.name == "mobileUserAgent" && it.parameterCount == 3
        } ?: return null
        return runCatching { method.invoke(BrowserDesktopMode, major, model, release) as? String }.getOrNull()
    }

    @Test fun visualBrowserDefaultsToMobileChromeLikeAndroid() {
        assertFalse(BrowserDesktopMode.DEFAULT_DESKTOP)
        val ua = mobileUserAgent(123, "Pixel 9", "15")
        assertNotNull("mobileUserAgent helper missing", ua)
        assertTrue(ua!!.contains("Android 15; Pixel 9"))
        assertTrue(ua.contains("Chrome/123.0.0.0 Mobile"))
        assertFalse(ua.contains("wv"))
        assertFalse(ua.contains("Version/4.0"))
        assertFalse(ua.contains("X11"))
    }

    @Test fun desktopLayoutUsesDesktopChromeWhenTheUserAsks() {
        val ua = BrowserDesktopMode.DESKTOP_USER_AGENT
        assertTrue(ua.contains("X11"))
        assertTrue(ua.contains("Chrome/"))
        assertFalse(ua.contains("wv"))
    }

    @Test fun textReaderUsesARealAndroidBrowserUserAgent() {
        assertTrue(BrowserDesktopMode.READER_USER_AGENT.contains("Android"))
        assertTrue(BrowserDesktopMode.READER_USER_AGENT.contains("Chrome/"))
        assertTrue(BrowserDesktopMode.READER_USER_AGENT.contains("Mobile"))
        assertFalse(BrowserDesktopMode.READER_USER_AGENT.contains("wv"))
    }

    @Test fun acceptLanguageMatchesTheDeviceLocale() {
        val method = BrowserDesktopMode::class.java.methods.firstOrNull {
            it.name == "acceptLanguage" && it.parameterCount == 1
        }
        assertNotNull("acceptLanguage helper missing", method)
        assertEquals("en-IN,en;q=0.9", method!!.invoke(BrowserDesktopMode, Locale.forLanguageTag("en-IN")))
        assertEquals("en", method.invoke(BrowserDesktopMode, Locale.forLanguageTag("en")))
    }
}
