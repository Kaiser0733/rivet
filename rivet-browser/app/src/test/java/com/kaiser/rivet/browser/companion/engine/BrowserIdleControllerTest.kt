package com.kaiser.rivet.browser.companion.engine

import org.junit.Assert.*
import org.junit.Test

class BrowserIdleControllerTest {
    private var now = 0L
    private val idle = BrowserIdleController { now }
    private fun remaining() = idle.remaining(false, false, false, false, false)

    @Test fun aLongerIntervalAppliesOnceAndPollingCannotExtendIt() {
        for (minutes in listOf(5, 10, 20)) {
            if (minutes != 5) assertTrue(idle.requestNext(minutes))
            assertEquals(minutes * 60_000L, remaining())
            now += minutes * 60_000L - 1
            assertFalse(idle.requestNext(20))
            assertEquals(1L, remaining())
            now++
            assertEquals(0L, remaining())
            assertNull(idle.remaining(true, false, false, false, false))
        }
        assertFalse(idle.requestNext(60))
        assertEquals(300_000L, remaining())
    }

    @Test fun activeUserLeaseLoadMediaOrDownloadBreaksIdle() {
        for (i in 0..4) {
            assertEquals(300_000L, remaining())
            now += 299_999
            assertNull(idle.remaining(i == 0, i == 1, i == 2, i == 3, i == 4))
            now += 9_999_999
        }
        assertEquals(300_000L, remaining())
    }
}
