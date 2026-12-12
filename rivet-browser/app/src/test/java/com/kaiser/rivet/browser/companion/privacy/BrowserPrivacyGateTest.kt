package com.kaiser.rivet.browser.companion.privacy

import com.kaiser.rivet.browser.companion.privacy.SafeBrowserDiagnostics.Event
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPrivacyGateTest {
    @Test fun countersAreLocalAndSaturateIndependently() {
        val first = SafeBrowserDiagnostics()
        val next = SafeBrowserDiagnostics()
        repeat(1_024) { first.record(Event.PEER_REJECTED) }
        first.record(Event.STALE_CALLBACK)
        assertEquals(255, first.count(Event.PEER_REJECTED))
        assertEquals(1, first.count(Event.STALE_CALLBACK))
        assertEquals(0, first.count(Event.MALFORMED_REQUEST))
        Event.entries.forEach { assertEquals(0, next.count(it)) }
    }

    @Test fun simultaneousCallbacksDoNotDropCounts() {
        val counters = SafeBrowserDiagnostics()
        val writers = List(4) {
            thread { repeat(60) { counters.record(Event.MALFORMED_REQUEST) } }
        }
        writers.forEach { it.join() }
        assertEquals(240, counters.count(Event.MALFORMED_REQUEST))
    }

    @Test fun diagnosticsHaveNoPayloadChannel() {
        val type = SafeBrowserDiagnostics::class.java
        assertEquals(listOf(IntArray::class.java), type.declaredFields.map { it.type })
        val methods = type.declaredMethods.filterNot { it.isSynthetic }
        assertEquals(2, methods.size)
        assertTrue(methods.all { it.parameterTypes.toList() == listOf(Event::class.java) })
        assertEquals(setOf(Void.TYPE, Integer.TYPE), methods.map { it.returnType }.toSet())
    }
}
