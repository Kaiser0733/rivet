package com.kaiser.rivet.browser

import android.icu.text.IDNA
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

class BrowserFailure(val code: String, override val message: String = code) : Exception(message)

object BrowserUrlPolicy {
    internal const val GOOGLE_HOME = "https://www.google.com/"
    private val scheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val port = Regex("^\\d+(?:[/?#]|$)")
    private val idna by lazy {
        IDNA.getUTS46Instance(IDNA.USE_STD3_RULES or IDNA.CHECK_BIDI or IDNA.CHECK_CONTEXTJ or IDNA.NONTRANSITIONAL_TO_ASCII)
    }
    private val searchOperators = setOf("site", "filetype", "intitle", "inurl", "intext", "before", "after")
    private val urlSchemes = setOf(
        "http", "https", "file", "content", "data", "javascript", "about", "blob", "intent",
        "mailto", "tel", "sms", "geo", "ftp", "ftps", "ssh", "ws", "wss", "urn", "did",
        "sip", "sips", "magnet", "news", "smsto", "market", "chrome",
    )

    internal fun addressTarget(raw: String): String? {
        val input = raw.trim()
        if (isBlankTab(input)) return null
        val name = explicitScheme(input)
        if (name != null) {
            val rest = input.substring(name.length + 1)
            if ((name == "http" || name == "https") && rest.startsWith("//")) {
                val address = rest.substring(2)
                return input.take(name.length + 3) + (bareAddress(address) ?: address)
            }
            if (!isSearchLabel(name, rest)) return input
        } else {
            if (input.startsWith("//")) return input
            bareAddress(input)?.let { return it }
        }
        return "${GOOGLE_HOME}search?q=${URLEncoder.encode(input, Charsets.UTF_8.name())}"
    }

    private fun isSearchLabel(name: String, rest: String): Boolean {
        val value = rest.trimStart()
        if (name in urlSchemes || value.startsWith('/') || value.startsWith('\\')) return false
        if (name in searchOperators) return true
        // A compact, unknown scheme can be a private app link; don't send it to search.
        return name.all(Char::isLetter) && rest.any(Char::isWhitespace) &&
            value.takeWhile { !it.isWhitespace() }.all { it.isLetterOrDigit() || it in "-_'" }
    }

    internal fun explicitScheme(input: String): String? {
        val match = scheme.find(input) ?: return null
        val name = match.value.dropLast(1).lowercase(Locale.ROOT)
        val canHavePort = name == "localhost" || '.' in name
        return name.takeUnless { canHavePort && port.containsMatchIn(input.substring(match.range.last + 1)) }
    }

    private fun bareAddress(input: String): String? {
        val authority = input.takeWhile { it != '/' && it != '?' && it != '#' }
        if (authority.any(Char::isWhitespace)) return null
        if ('@' in authority || authority.startsWith('[')) return input
        val host = authority.substringBefore(':')
        if (host.equals("localhost", ignoreCase = true)) return input
        if (host.none { it in ".。．｡" }) return null
        if (host.all { it.code < 128 }) return input
        val info = IDNA.Info()
        val ascii = idna.nameToASCII(host, StringBuilder(), info)
        if (info.hasErrors()) throw BrowserFailure("browser_invalid_url", "That page address is not valid.")
        return ascii.toString() + input.substring(host.length)
    }

    internal fun isBlankTab(url: String): Boolean = url.isBlank() || url == "about:blank"

    fun normalize(raw: String): String {
        val target = addressTarget(raw) ?: throw BrowserFailure("browser_invalid_url", "Enter a page address or search terms.")
        return BrowserOpenPreflight.normalize(target)
    }

    fun validate(raw: String): String {
        val url = raw.trim()
        if (url.isEmpty()) throw BrowserFailure("browser_invalid_url", "Enter a page address.")
        val uri = runCatching { URI(url) }.getOrNull()
            ?: throw BrowserFailure("browser_invalid_url", "That page address is not valid.")
        if (uri.userInfo != null) throw BrowserFailure("browser_invalid_url", "Page addresses with credentials are not allowed.")
        if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https")) {
            throw BrowserFailure("browser_scheme", "Rivet's browser opens http and https pages. Project previews use the local preview server.")
        }
        if (uri.host.isNullOrBlank()) throw BrowserFailure("browser_invalid_url", "That page has no host.")
        if (uri.port > 65535) throw BrowserFailure("browser_invalid_url", "That page address has an invalid port.")
        return uri.toString()
    }

    fun requireReadable(raw: String): String = validate(raw)
}
