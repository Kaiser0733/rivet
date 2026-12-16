package com.kaiser.rivet.browser.companion.privacy

internal class SafeBrowserDiagnostics {
    enum class Event { PEER_REJECTED, MALFORMED_REQUEST, STALE_CALLBACK }

    private val counts = IntArray(Event.entries.size)

    @Synchronized
    fun record(event: Event) {
        val index = event.ordinal
        if (counts[index] < 255) counts[index]++
    }

    @Synchronized
    fun count(event: Event): Int = counts[event.ordinal]
}
