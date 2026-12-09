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
    @Test fun searchAndNavigationHaveTheSameTargetsForTheAddressBarAndAgent() {
        for ((input, expected) in mapOf(
            "kaggle kernels" to "https://www.google.com/search?q=kaggle+kernels",
            " lichess elite dataset " to "https://www.google.com/search?q=lichess+elite+dataset",
            "शतरंज + 3 & 4" to "https://www.google.com/search?q=%E0%A4%B6%E0%A4%A4%E0%A4%B0%E0%A4%82%E0%A4%9C+%2B+3+%26+4",
            "kaggle.com" to "https://kaggle.com",
            "https://example.org/a%20b?q=x#y" to "https://example.org/a%20b?q=x#y",
            "localhost:8080/path" to "http://localhost:8080/path",
        )) assertEquals(input, expected, BrowserUrlPolicy.normalize(input))
    }

    @Test fun aBlockedAddressIsNotSentToSearch() {
        for (input in listOf("file:///sdcard/private", "https://user:pass@example.com",
            "http://example.com", "about:blank", " ", "https://not a host")) {
            assertThrows(input, BrowserFailure::class.java) { BrowserUrlPolicy.normalize(input) }
        }
    }

    @Test fun acceptsUppercaseHttpAndHttpsSchemes() {
        assertEquals("HTTP://example.com/path", BrowserUrlPolicy.validate("HTTP://example.com/path"))
        assertEquals("HTTPS://example.com/docs", BrowserUrlPolicy.validate("HTTPS://example.com/docs"))
    }
}
