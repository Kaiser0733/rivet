package com.kaiser.rivet.agent

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeContextTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-01T06:30:00Z"), ZoneId.of("Asia/Kolkata"))

    @Test fun lineCarriesDateClockAndZone() {
        val line = TimeContext.line(clock)
        assertEquals("Current time: 2026-12-01 12:00 IST (Asia/Kolkata).", line)
    }

    @Test fun lineIsInsertedBeforeTheCurrentUserMessage() {
        val first = AgentMessage.user("First")
        val current = AgentMessage.user("Current")
        val messages = TimeContext.insert(listOf(first, current), clock, beforeText = current.text)
        assertEquals(3, messages.size)
        assertTrue(messages[1].text.startsWith("Current time: 2026-12-01"))
        assertEquals(current, messages.last())
    }
}
