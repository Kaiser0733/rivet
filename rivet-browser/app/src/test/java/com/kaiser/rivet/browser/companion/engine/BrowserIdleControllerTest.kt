package com.kaiser.rivet.browser.companion.engine

import org.junit.Assert.*
import org.junit.Test

class BrowserIdleControllerTest {
    private var now = 0L
    private val idle = BrowserIdleController { now }
    private fun remaining() = idle.remaining(false, false, false, false)

    @Test fun pollingNeverExtendsTheDeadlineAndForegroundOrLoadBreaksIdle() {
        assertEquals(300_000L, remaining())
        now += 299_999
        assertEquals(1L, remaining())
        now++
        assertEquals(0L, remaining())
        assertNull(idle.remaining(true, false, false, false))
        assertEquals(300_000L, remaining())
    }

    @Test fun activeLoadMediaOrDownloadBreaksIdle() {
        for (i in 0..2) {
            assertEquals(300_000L, remaining())
            now += 299_999
            assertNull(idle.remaining(false, i == 0, i == 1, i == 2))
            now += 9_999_999
        }
        assertEquals(300_000L, remaining())
    }
}
