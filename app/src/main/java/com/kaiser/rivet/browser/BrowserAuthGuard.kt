package com.kaiser.rivet.browser

import java.net.URI
import java.util.Locale

/** Identity pages load in Rivet's browser. Only loopback detection remains. */
object BrowserAuthGuard {
    /** Compatibility seam: identity pages are not blocked any more. */
    @Suppress("UNUSED_PARAMETER")
    fun isAuthSurface(url: String): Boolean = false

    fun isLoopback(url: String): Boolean = runCatching {
        val uri = URI(url)
        val host = uri.host?.trim('[', ']')?.lowercase(Locale.ROOT) ?: return@runCatching false
        host in setOf("127.0.0.1", "localhost", "::1")
    }.getOrDefault(false)
}
