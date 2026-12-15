package com.kaiser.rivet.browser.companion

// Android window permission only. The personal Gecko profile cannot attest that
// a site is signed out, even if the URL looks public. No permission flows to Rivet.
internal object UserCapture {
    private val examples = setOf("https://example.com", "https://example.net", "https://example.org")
    private val publicText = Regex(
        "https://(?:www[.]rfc-editor[.]org/rfc/rfc[0-9]{1,6}[.](?:txt|html)" +
            "|docs[.]python[.]org/3(?:[.][0-9]+)?/(?:library|tutorial|reference)/[a-z0-9_-]+[.]html)"
    )

    fun allowed(browser: ManualBrowser, text: String): Boolean {
        val state = browser.chrome
        if (!browser.foreground || !browser.manual || browser.loading || state.paused || state.checkResult) {
            return false
        }
        val address = browser.address
        if (address == null) {
            return browser.live == null && browser.origin == null && text.isEmpty() &&
                (browser.notice == ManualBrowser.Notice.READY || browser.notice == ManualBrowser.Notice.RESTORE)
        }
        if (browser.notice != ManualBrowser.Notice.PRIVATE || address != text) return false
        // Only these non-account documents. No query, fragment, arbitrary path,
        // escaped component or hostname suffix can gain an exception from a redirect.
        return address.removeSuffix("/") in examples || publicText.matches(address)
    }
}
