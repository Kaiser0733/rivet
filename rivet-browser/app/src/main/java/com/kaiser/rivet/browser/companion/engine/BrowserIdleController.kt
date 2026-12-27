package com.kaiser.rivet.browser.companion.engine

import android.os.SystemClock

internal class BrowserIdleController(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private var deadline: Long? = null

    fun cancelDeadline() {
        deadline = null
    }

    fun remaining(
        foreground: Boolean,
        loading: Boolean,
        media: Boolean,
        download: Boolean
    ): Long? {
        if (foreground || loading || media || download) {
            cancelDeadline()
            return null
        }
        val time = now()
        if (deadline == null) deadline = time + IDLE_MINUTES * 60_000L
        return (checkNotNull(deadline) - time).coerceAtLeast(0)
    }

    private companion object {
        const val IDLE_MINUTES = 5
    }
}
