package com.kaiser.rivet.browser.companion.engine

import org.junit.Assert.*
import org.junit.Test

class BrowserTabsTest {
    private val port = InertPort()
    private val tabs = BrowserTabs(port)

    @Test fun twoSlotsOnlyOneLiveSessionAndNoResubmission() {
        val first = tabs.activate()!!
        assertSame(first, tabs.activate())
        assertEquals(BrowserTabs.Result.CHANGED, tabs.add())
        assertNull(port.active)
        val second = tabs.activate()!!
        assertNotEquals(first.tab, second.tab)
        assertEquals(BrowserTabs.Result.FULL, tabs.add())
        assertSame(second, port.active)
        assertEquals(BrowserTabs.Result.CHANGED, tabs.select(0))
        val again = tabs.activate()!!
        assertEquals(first.tab, again.tab)
        assertNotSame(first, again)
        assertFalse(tabs.begin(Load(first), Navigation.History.RELOAD))
        assertEquals(3, port.opened)
        assertEquals(2, port.released)
        assertTrue(port.requests.isEmpty())
    }

    @Test fun aRefusedReleaseDoesNotOpenAnotherSessionOrDiscardTheOldOne() {
        val first = tabs.activate()!!
        port.rejectRelease = true
        assertEquals(BrowserTabs.Result.HELD, tabs.add())
        assertEquals(BrowserTabs.Result.HELD, tabs.close())
        assertEquals(1, tabs.count)
        assertSame(first, port.active)
        assertEquals(1, port.opened)
    }

    @Test fun closeLastTabCreatesOnlyAFreshBlankSlot() {
        val before = tabs.current
        assertEquals(BrowserTabs.Result.CHANGED, tabs.close())
        assertNotEquals(before, tabs.current)
        assertEquals(1, tabs.count)
        assertEquals(0, tabs.selected)
        assertNull(port.active)
    }

    @Test fun restoringSlotsDoesNotRestoreAVisitOrStartTheEngine() {
        tabs.add()
        val fresh = BrowserTabs(port, tabs.layout())
        assertEquals(2, fresh.count)
        assertEquals(1, fresh.selected)
        assertNotEquals(tabs.current, fresh.current)
        assertTrue(fresh.unavailable)
        assertNull(port.active)
        assertTrue(port.requests.isEmpty())
    }
}
