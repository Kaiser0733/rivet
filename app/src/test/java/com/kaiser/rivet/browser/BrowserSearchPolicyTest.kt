package com.kaiser.rivet.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSearchPolicyTest {
    @Test fun searchDefaultsToDuckDuckGoHtmlWithoutJavaScript() {
        assertEquals("https://html.duckduckgo.com/html/?q=chess+openings",
            BrowserSearchPolicy.searchUrl("chess openings"))
        assertEquals("https://html.duckduckgo.com/html/?q=chess+openings",
            BrowserUrlPolicy.normalize("chess openings"))
        assertEquals(BrowserSearchPolicy.DUCKDUCKGO_HOME, BrowserUrlPolicy.DUCKDUCKGO_HOME)
    }

    @Test fun googleSorryInterstitialsAreRecognisedOnGoogleHosts() {
        for (url in listOf(
            "https://www.google.com/sorry/index?continue=https%3A%2F%2Fwww.google.com%2Fsearch%3Fq%3Drivet&q=rivet",
            "https://google.com/sorry?q=rivet",
            "https://www.google.co.uk/sorry/index?q=rivet",
            "https://sorry.google.com/sorry/index?q=rivet",
        )) assertTrue(url, BrowserSearchPolicy.isGoogleSorry(url))
        assertFalse(BrowserSearchPolicy.isGoogleSorry("https://www.google.com/search?q=rivet"))
        assertFalse(BrowserSearchPolicy.isGoogleSorry("https://example.test/sorry"))
        assertFalse(BrowserSearchPolicy.isGoogleSearch("https://www.google.com/sorry/?q=rivet"))
    }

    @Test fun springboardFallsBackToDuckDuckGoWithTheOriginalQuery() {
        val sorry = "https://www.google.com/sorry/index?continue=https%3A%2F%2Fwww.google.com%2Fsearch%3Fq%3Drivet+browser&q=rivet+browser"
        assertEquals("rivet browser", BrowserSearchPolicy.searchQuery(sorry))
        assertEquals("https://html.duckduckgo.com/html/?q=rivet+browser",
            BrowserSearchPolicy.fallbackFor(sorry))
        assertEquals("https://html.duckduckgo.com/html/?q=rivet+browser",
            BrowserSearchPolicy.fallbackForCaptcha("https://www.google.com/search?q=rivet+browser"))
        assertEquals("https://html.duckduckgo.com/html/?q=rivet+browser",
            BrowserSearchPolicy.fallbackForCaptcha(
                "https://www.google.com/search?q=rivet+browser",
                "https://www.google.com/search?q=rivet+browser",
                "<html><body>Our systems have detected unusual traffic from your computer network.</body></html>"))
        assertNull(BrowserSearchPolicy.fallbackForCaptcha("https://example.test/search?q=rivet"))
        assertNull(BrowserSearchPolicy.fallbackForCaptcha("https://www.google.com/search?q=rivet",
            "https://www.google.com/search?q=rivet", "<html><body>result list</body></html>"))
    }

    @Test fun captchaPagesAreDetectedByTextAndReportedAsBrowserCaptcha() {
        val text = "<html><body><h1>Our systems have detected unusual traffic from your computer network.</h1>" +
            "<p>Please show you're not a robot.</p></body></html>"
        assertTrue(BrowserSearchPolicy.isCaptcha("https://www.google.com/search?q=rivet", text))
        assertTrue(BrowserSearchPolicy.isCaptcha("https://www.google.com/search?q=rivet", null,
            "Our systems have detected unusual traffic from your computer network."))
        assertFalse(BrowserSearchPolicy.isCaptcha("https://www.google.com/search?q=rivet",
            "<html><body><h1>Rivet search results</h1></body></html>"))
        val failure = BrowserSearchPolicy.captchaFailure("https://www.google.com/sorry/index?q=rivet+docs")
        assertEquals("browser_captcha", failure.code)
        assertTrue(failure.message, "DuckDuckGo" in failure.message && "rivet docs" in failure.message)
        assertTrue(failure.message, "/sorry" in failure.message)
    }
}
