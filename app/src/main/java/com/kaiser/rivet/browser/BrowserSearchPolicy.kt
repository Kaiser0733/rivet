package com.kaiser.rivet.browser

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/**
 * Search routing and interstitial detection shared by the reader, the WebView
 * path and the Firefox relay. DuckDuckGo's HTML endpoint works without JS and
 * does not hand out Google's /sorry captcha page on mobile carriers.
 */
internal object BrowserSearchPolicy {
    const val DUCKDUCKGO_HOME = "https://html.duckduckgo.com/html/"

    fun searchUrl(query: String): String =
        "$DUCKDUCKGO_HOME?q=${URLEncoder.encode(query, Charsets.UTF_8.name())}"

    fun isGoogleHost(host: String?): Boolean {
        val value = host?.lowercase(Locale.ROOT) ?: return false
        return value == "google.com" || value.endsWith(".google.com") ||
            Regex("(^|.*\\.)google\\.[a-z]{2,3}(\\.[a-z]{2})?$").matches(value)
    }

    fun isGoogleSorry(url: String): Boolean {
        val uri = parse(url) ?: return false
        if (uri.host.equals("sorry.google.com", ignoreCase = true)) return true
        if (!isGoogleHost(uri.host)) return false
        return uri.path.orEmpty().lowercase(Locale.ROOT).startsWith("/sorry")
    }

    fun isGoogleSearch(url: String): Boolean {
        val uri = parse(url) ?: return false
        return isGoogleHost(uri.host) && uri.path.orEmpty().lowercase(Locale.ROOT).startsWith("/search")
    }

    fun searchQuery(url: String): String? {
        val uri = parse(url) ?: return null
        val params = parseQuery(uri.rawQuery)
        params["q"]?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        val cont = params["continue"]?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return searchQuery(cont) ?: parseQuery(parse(cont)?.rawQuery)["q"]?.trim()?.takeIf { it.isNotBlank() }
    }

    fun fallbackFor(url: String): String? {
        if (!isGoogleSorry(url) && !isGoogleSearch(url)) return null
        return searchQuery(url)?.let(::searchUrl)
    }

    fun fallbackForCaptcha(originalUrl: String, currentUrl: String? = null,
                           html: String? = null, text: String? = null): String? {
        val current = currentUrl ?: originalUrl
        val captcha = currentUrl == null || isCaptcha(current, html, text) || isCaptcha(originalUrl, html, text)
        if (!captcha) return null
        val query = searchQuery(current) ?: searchQuery(originalUrl) ?: return null
        if (!isGoogleHost(parse(current)?.host) && !isGoogleHost(parse(originalUrl)?.host)) return null
        return searchUrl(query)
    }

    fun isCaptchaUrl(url: String?): Boolean = url != null && isGoogleSorry(url)

    fun isCaptcha(url: String?, html: String? = null, text: String? = null): Boolean {
        if (isCaptchaUrl(url)) return true
        val content = (html ?: "") + "\n" + (text ?: "")
        if (content.isBlank()) return false
        val lower = content.lowercase(Locale.ROOT)
        val unusualTraffic = "our systems have detected unusual traffic" in lower ||
            "unusual traffic from your computer network" in lower ||
            "automated queries" in lower && "unusual traffic" in lower
        if (unusualTraffic) return true
        val phoneGoogleHost = parse(url)?.let { isGoogleHost(it.host) } == true
        return phoneGoogleHost && ("recaptcha" in lower || "i'm not a robot" in lower ||
            "g-recaptcha" in lower) && "search" in lower
    }

    fun captchaFailure(url: String?): BrowserFailure {
        val host = url?.let(::parse)?.host ?: "Google"
        val query = url?.let(::searchQuery)?.takeIf { it.isNotBlank() }
        val hint = if (query != null) " Search \"$query\" on DuckDuckGo instead." else ""
        return BrowserFailure("browser_captcha",
            "$host showed its unusual-traffic captcha (/sorry) instead of the page.$hint " +
                "Do not solve or loop on the captcha; open the page in Firefox and complete it yourself, or use another source.")
    }

    private fun parse(raw: String?): URI? =
        raw?.let { runCatching { URI(it.trim()) }.getOrNull() }

    private fun parseQuery(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val values = LinkedHashMap<String, String>()
        for (pair in raw.split('&')) {
            if (pair.isEmpty()) continue
            val key = pair.substringBefore('=')
            val value = pair.substringAfter('=', "")
            val decodedKey = runCatching { URLDecoder.decode(key, Charsets.UTF_8.name()) }.getOrDefault(key)
            val decodedValue = runCatching { URLDecoder.decode(value, Charsets.UTF_8.name()) }
                .getOrDefault(value)
            values.putIfAbsent(decodedKey, decodedValue)
        }
        return values
    }
}
