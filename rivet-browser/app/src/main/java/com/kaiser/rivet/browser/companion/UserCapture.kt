package com.kaiser.rivet.browser.companion

import com.kaiser.rivet.browser.companion.ManualBrowser.Notice
import java.net.URI

// This is only Android's local window policy. A capturable page is not a public
// browser document and must never be used to classify a page for the agent.
internal object UserCapture {
    // A refused permission or popup does not replace an already committed page.
    private val settledNotices = setOf(Notice.PRIVATE, Notice.POPUP, Notice.DENIED, Notice.FULL, Notice.FILE_LIMIT)
    private val reserved = setOf("example", "invalid", "test", "onion")
    private val sensitive = Regex(
        "(?:^|[^a-z0-9])(?:accounts?|auth(?:enticate|orize|entication)?|oauth2?|sso|sign[-_]?in|" +
            "sign[-_]?up|log[-_]?in|register|pass(?:word|key)s?|otp|mfa|2fa|verify|challenge|" +
            "security|credentials?|billing|payments?|checkout|callback|recover(?:y)?|tokens?|secrets?)" +
            "(?:[^a-z0-9]|$)", RegexOption.IGNORE_CASE
    )
    private val secretParam = Regex(
        "(?:^|[?&#;])(?:code|state|session(?:id)?|key|sig(?:nature)?|jwt|ticket|assertion|samlresponse)=",
        RegexOption.IGNORE_CASE
    )

    fun allowed(browser: ManualBrowser, text: String): Boolean {
        val state = browser.chrome
        if (!browser.foreground || !browser.manual || browser.loading || state.paused || state.checkResult) {
            return false
        }
        val address = browser.address
        if (address == null) {
            return browser.live == null && browser.origin == null && text.isEmpty() &&
                (browser.notice == Notice.READY || browser.notice == Notice.RESTORE)
        }
        if (browser.live == null || browser.origin == null || address != text ||
            browser.notice !in settledNotices) return false

        val page = runCatching { URI(address) }.getOrNull() ?: return false
        val host = page.host ?: return false
        if (page.scheme != "https" || page.userInfo != null || page.port != -1 ||
            browser.origin != "https://$host" || host.substringAfterLast('.') in reserved) return false

        // Use decoded components; a nested escape must not hide a sign-in route.
        val route = listOfNotNull(host, page.path, page.query, page.fragment).joinToString("?")
        return '%' !in route && !sensitive.containsMatchIn(route) && !secretParam.containsMatchIn(route)
    }
}
