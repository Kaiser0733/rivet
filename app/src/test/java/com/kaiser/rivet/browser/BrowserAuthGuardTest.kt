package com.kaiser.rivet.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserAuthGuardTest {
    @Test fun signInPagesLoadAsNormalBrowserPages() {
        assertFalse(BrowserAuthGuard.isAuthSurface("https://accounts.google.com/signin/v2/identifier"))
        assertFalse(BrowserAuthGuard.isAuthSurface("https://login.microsoftonline.com/common/oauth2/v2.0/authorize?client_id=x&redirect_uri=y"))
        assertFalse(BrowserAuthGuard.isAuthSurface("https://github.com/login"))
        assertFalse(BrowserAuthGuard.isAuthSurface("https://example.com/oauth/authorize?client_id=abc&redirect_uri=https%3A%2F%2Fexample.com"))
    }

    @Test fun checkoutAndNormalPagesAlsoLoadNormally() {
        assertFalse(BrowserAuthGuard.isAuthSurface("https://checkout.stripe.com/c/pay/cs_test"))
        assertFalse(BrowserAuthGuard.isAuthSurface("https://www.paypal.com/checkoutnow"))
        assertFalse(BrowserAuthGuard.isAuthSurface("https://developer.android.com/topic/performance/memory/guide/webview-memory"))
    }

    @Test fun loopbackStillRecognizesBracketedIpv6AndMixedCaseHosts() {
        assertTrue(BrowserAuthGuard.isLoopback("http://[::1]:8123/index.html"))
        assertTrue(BrowserAuthGuard.isLoopback("http://LOCALHOST:3000/"))
        assertTrue(BrowserAuthGuard.isLoopback("http://127.0.0.1:8123/index.html"))
        assertFalse(BrowserAuthGuard.isLoopback("https://example.com/"))
    }
}
