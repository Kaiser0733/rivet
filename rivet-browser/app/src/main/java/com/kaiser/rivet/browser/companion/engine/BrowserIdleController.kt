package com.kaiser.rivet.browser.companion.engine

import android.os.SystemClock

internal class BrowserIdleController(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private var nextMinutes = 5
    private var deadline: Long? = null

    fun requestNext(minutes: Int): Boolean {
        if (minutes != 10 && minutes != 20 || deadline != null) return false
        nextMinutes = minutes
        return true
    }

    fun cancelDeadline() {
        deadline = null
    }

    fun remaining(
        foreground: Boolean,
        owned: Boolean,
        loading: Boolean,
        media: Boolean,
        download: Boolean
    ): Long? {
        if (foreground || owned || loading || media || download) {
            cancelDeadline()
            return null
        }
        val time = now()
        if (deadline == null) {
            deadline = time + nextMinutes * 60_000L
            nextMinutes = 5
        }
        return (checkNotNull(deadline) - time).coerceAtLeast(0)
    }
}
