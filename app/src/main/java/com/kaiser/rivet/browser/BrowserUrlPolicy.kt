package com.kaiser.rivet.browser

import java.net.URI
import java.net.URLEncoder
import java.util.Locale

class BrowserFailure(val code: String, override val message: String = code) : Exception(message)

object BrowserUrlPolicy {
    internal const val GOOGLE_HOME = "https://www.google.com/"
    private val scheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

    internal fun addressTarget(raw: String): String? {
        val input = raw.trim()
        if (isBlankTab(input)) return null
        if (scheme.containsMatchIn(input)) return input
        val host = runCatching { URI("https://$input").host }.getOrNull()
        if (host != null && (host.contains('.') || host.equals("localhost", true) || host.startsWith('['))) {
            return input
        }
        return "${GOOGLE_HOME}search?q=${URLEncoder.encode(input, Charsets.UTF_8.name())}"
    }

    internal fun isBlankTab(url: String): Boolean = url.isBlank() || url == "about:blank"

    fun normalize(raw: String): String {
        val target = addressTarget(raw) ?: throw BrowserFailure("browser_invalid_url", "Enter a page address or search terms.")
        return BrowserOpenPreflight.normalize(target)
    }

    fun validate(raw: String): String {
        val url = raw.trim()
        if (url.isEmpty()) throw BrowserFailure("browser_invalid_url", "Enter a page address.")
        val uri = runCatching { java.net.URI(url) }.getOrNull()
            ?: throw BrowserFailure("browser_invalid_url", "That page address is not valid.")
        if (uri.userInfo != null) throw BrowserFailure("browser_invalid_url", "Page addresses with credentials are not allowed.")
        if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https")) {
            throw BrowserFailure("browser_scheme", "Rivet's browser opens http and https pages. Project previews use the local preview server.")
        }
        if (uri.host.isNullOrBlank()) throw BrowserFailure("browser_invalid_url", "That page has no host.")
        return uri.toString()
    }

    fun requireReadable(raw: String): String = validate(raw)
}
