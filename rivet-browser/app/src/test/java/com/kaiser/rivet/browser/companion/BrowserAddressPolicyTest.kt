package com.kaiser.rivet.browser.companion

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
class BrowserAddressPolicyTest {
    @Test fun phrasesUseOneEncodedSearch() {
        val words = BrowserAddressPolicy.commit("  rain in Pune + tea & coffee?  ")!!
        assertEquals("https://www.google.com/search?q=rain+in+Pune+%2B+tea+%26+coffee%3F", words.address)
        assertTrue(words.search)
        val operator = BrowserAddressPolicy.commit("site:example.org topic")!!
        assertTrue(operator.search)
        assertTrue(operator.address.endsWith("site%3Aexample.org+topic"))
        assertFalse(operator.toString().contains("topic"))
    }

    @Test fun hostsUseCanonicalHttpsAndNeverBecomeSearches() {
        val a = BrowserAddressPolicy.commit("HTTPS://BÜCHER.example:443/a?b=c#d")!!
        assertEquals("https://xn--bcher-kva.example", a.origin)
        assertEquals(a.origin + "/a?b=c#d", a.address)
        assertFalse(a.search)
        assertEquals("https://example.org:8443/x", BrowserAddressPolicy.commit("example.org:8443/x")!!.address)
        assertEquals("https://example.org", BrowserAddressPolicy.commit("example。org")!!.origin)
    }

    @Test fun badAddressesAreNotSearchFallbacks() {
        for (raw in listOf(
            " ", "http://example.org", "file:///path", "intent://x", "javascript:void(0)", "test:word",
            "//example.org", "https:/example.org", "https://", "https://x:y@example.org", "x@example.org",
            "https://bad..example", "example.org:0", "example.org:", "example.org:65536",
            "x.example:bad", "example.org /path", "a_b.example", "xn--.example", "127.0.0.1",
            "localhost:8000", "https://localhost", "router.local", "[::1]", "http://[::1]",
            "https://x.example\\y", "https://x.example/%0A", "x.example\nmore", "x\u202e.example",
            "https://x.example/%xy", "example.org:%32", "https://a%40b.example", "x".repeat(4097)
        )) assertNull(BrowserAddressPolicy.commit(raw))
    }
}
