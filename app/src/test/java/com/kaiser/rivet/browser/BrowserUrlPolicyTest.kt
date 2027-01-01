package com.kaiser.rivet.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BrowserUrlPolicyTest {
    @Test fun addressWordsUseDuckDuckGoAndUrlsKeepTheirPolicy() {
        assertEquals("https://html.duckduckgo.com/html/?q=Kotlin+%26+Android", BrowserUrlPolicy.addressTarget(" Kotlin & Android "))
        assertEquals("https://html.duckduckgo.com/html/?q=Rivet", BrowserUrlPolicy.addressTarget("Rivet"))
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
            "kaggle kernels" to "https://html.duckduckgo.com/html/?q=kaggle+kernels",
            " lichess elite dataset " to "https://html.duckduckgo.com/html/?q=lichess+elite+dataset",
            "शतरंज + 3 & 4" to "https://html.duckduckgo.com/html/?q=%E0%A4%B6%E0%A4%A4%E0%A4%B0%E0%A4%82%E0%A4%9C+%2B+3+%26+4",
            "kaggle.com" to "https://kaggle.com",
            "https://example.org/a%20b?q=x#y" to "https://example.org/a%20b?q=x#y",
            "localhost:8080/path" to "http://localhost:8080/path",
        )) assertEquals(input, expected, BrowserUrlPolicy.normalize(input))
    }

    @Test fun aColonInProseSearchesOnEachSubmission() {
        sameTargetTwice("dataset: chess openings", "https://html.duckduckgo.com/html/?q=dataset%3A+chess+openings")
        sameTargetTwice("topic:chess openings", "https://html.duckduckgo.com/html/?q=topic%3Achess+openings")
    }

    @Test fun aSiteQueryIsNotAnAppLink() {
        sameTargetTwice("site:kaggle.com chess openings", "https://html.duckduckgo.com/html/?q=site%3Akaggle.com+chess+openings")
        sameTargetTwice("site:kaggle.com", "https://html.duckduckgo.com/html/?q=site%3Akaggle.com")
    }

    @Test fun permittedCompleteUrlsKeepTheirSpelling() {
        val url = "HTTPS://EXAMPLE.org:443/A%2Fb?q=a%2Bb&x=1#Frag"
        sameTargetTwice(url, url)
    }

    @Test fun malformedAndNonWebAddressesNeverReachSearch() {
        for (input in listOf(
            "https://not a host", "http:/private", "private-app://bad host/token",
            "javascript: alert(1)", "data:text/plain,private note", "mailto: name@example.org",
            "file:///sdcard/a note", "content://rivet/a note", "private-app:opaque",
            "tel:911", "https://user:pass@example.org/", "example.org/private note",
            "https://example.org:99999/private", "site://bad host", "//private.example/notes"
        )) repeat(2) { assertThrows(input, BrowserFailure::class.java) { BrowserUrlPolicy.normalize(input) } }
    }

    private fun sameTargetTwice(input: String, expected: String) {
        repeat(2) {
            val target = BrowserUrlPolicy.normalize(input)
            assertEquals(input, expected, target)
            assertEquals("normalizing the same target for a second open", target, BrowserUrlPolicy.normalize(target))
        }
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
