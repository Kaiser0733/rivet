package com.kaiser.rivet.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BrowserUrlPolicyTest {
    @Test fun addressWordsUseGoogleAndUrlsKeepTheirPolicy() {
        assertEquals("https://www.google.com/search?q=Kotlin+%26+Android", BrowserUrlPolicy.addressTarget(" Kotlin & Android "))
        assertEquals("https://www.google.com/search?q=Rivet", BrowserUrlPolicy.addressTarget("Rivet"))
        for (address in listOf("example.com/docs", "localhost:8080", "https://example.com/", "javascript:alert(1)")) {
            assertEquals(address, BrowserUrlPolicy.addressTarget(address))
        }
        assertThrows(BrowserFailure::class.java) {
            BrowserUrlPolicy.normalize(requireNotNull(BrowserUrlPolicy.addressTarget("javascript:alert(1)")))
        }
        assertNull(BrowserUrlPolicy.addressTarget("about:blank"))
        assertNull(BrowserUrlPolicy.addressTarget(" "))
    }
    @Test fun acceptsUppercaseHttpAndHttpsSchemes() {
        assertEquals("HTTP://example.com/path", BrowserUrlPolicy.validate("HTTP://example.com/path"))
        assertEquals("HTTPS://example.com/docs", BrowserUrlPolicy.validate("HTTPS://example.com/docs"))
    }
}
