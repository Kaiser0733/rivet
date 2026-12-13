package com.kaiser.rivet.browser.companion

import android.icu.text.IDNA
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

internal object BrowserAddressPolicy {
    class Target(val address: String, val origin: String, val search: Boolean) {
        override fun toString() = "Manual target"
    }

    private val dots = ".。．｡"
    private val searchOperator = Regex("(?i)^(site|filetype|intitle|inurl|intext|before|after):\\S+\\s+.+")
    private val unsafeEscape = Regex("(?i)%(0[0-9a-f]|1[0-9a-f]|7f)")
    private val idna by lazy {
        IDNA.getUTS46Instance(
            IDNA.USE_STD3_RULES or IDNA.CHECK_BIDI or IDNA.CHECK_CONTEXTJ or
                IDNA.CHECK_CONTEXTO or IDNA.NONTRANSITIONAL_TO_ASCII
        )
    }

    // Engine callbacks are never search terms. An absent or invalid address is not evidence of a page.
    fun web(value: String?): Target? {
        if (value == null || !value.startsWith("https://", true) || value != value.trim()) return null
        return commit(value)?.takeUnless { it.search }
    }

    fun commit(raw: String): Target? {
        if (raw.length > 4096 || raw.any { it.isISOControl() || it.category == CharCategory.FORMAT }) return null
        val input = raw.trim()
        if (input.isEmpty() || '\\' in input || !Charsets.UTF_8.newEncoder().canEncode(input)) return null
        val explicit = input.startsWith("https://", ignoreCase = true)
        val rest = if (explicit) input.substring(8) else input
        val first = rest.takeWhile { !it.isWhitespace() }
        val authority = rest.takeWhile { it != '/' && it != '?' && it != '#' }
        val operator = searchOperator.matches(input) && "://" !in input && '@' !in input

        if (!explicit && !operator) {
            if (input.startsWith('/') || '@' in authority || first.startsWith('[')) return null
            if (first.equals("localhost", true) || first.startsWith("localhost/", true)) return null
            if (':' in first || first.any { it in dots } || "://" in input) {
                return direct(rest, authority)
            }
        }
        if (explicit) return direct(rest, authority)
        val words = URLEncoder.encode(input, "UTF-8")
        return Target("https://www.google.com/search?q=$words", "https://www.google.com", true)
    }

    private fun direct(rest: String, authority: String): Target? {
        if (authority.isEmpty() || authority.any { it in "@[]%" } || rest.any(Char::isWhitespace)) return null
        val host = authority.substringBefore(':')
        val port = if (':' in authority) {
            val text = authority.substringAfter(':')
            if (text.length !in 1..5 || text.any { it !in '0'..'9' }) return null
            text.toInt().takeIf { it in 1..65535 } ?: return null
        } else 443
        val info = IDNA.Info()
        val ascii = idna.nameToASCII(host, StringBuilder(), info).toString().lowercase(Locale.ROOT)
        if (info.hasErrors() || ascii.length > 253 || '.' !in ascii || ascii.endsWith('.')) return null
        val suffix = ascii.substringAfterLast('.')
        if (suffix in setOf("localhost", "local", "internal", "lan", "home") ||
            suffix.none { it in 'a'..'z' } || suffix.startsWith("0x")) return null
        val origin = if (port == 443) "https://$ascii" else "https://$ascii:$port"
        val address = origin + rest.substring(authority.length)
        if (unsafeEscape.containsMatchIn(address)) return null
        val uri = runCatching { URI(address) }.getOrNull() ?: return null
        if (uri.host != ascii || uri.rawUserInfo != null) return null
        return Target(uri.toASCIIString(), origin, false)
    }
}
