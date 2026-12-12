package com.kaiser.rivet.browser.companion

import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.control.BrowserPage
import com.kaiser.rivet.browser.companion.control.BrowserTask
import com.kaiser.rivet.browser.companion.control.PageClass
import com.kaiser.rivet.browser.companion.engine.BrowserIdleController
import com.kaiser.rivet.browser.companion.engine.BrowserProfileStore
import com.kaiser.rivet.browser.companion.engine.InertPort
import com.kaiser.rivet.browser.companion.engine.Navigation.History
import com.kaiser.rivet.browser.ipc.BrowserWire.State
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BrowserLifecycleTest {
    @get:Rule val temp = TemporaryFolder()
    private var clock = 0L
    private val port = InertPort()
    private val control = BrowserControl()
    private val browser = ManualBrowser(control, port, idle = BrowserIdleController { clock })
    private val channel = UUID.randomUUID()
    private val task = BrowserTask(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
    private val site = BrowserAddressPolicy.commit("fixture.example")!!

    private fun load(): BrowserPage {
        browser.go(site.address)
        val page = BrowserPage(browser.slot, UUID.randomUUID(), 1L, UUID.randomUUID(), PageClass.PUBLIC)
        browser.settled(port.load, page, site, emptySet())
        return page
    }

    @Test fun staleOrUncertainLeasesCannotExtendIdleOrHandBack() {
        control.hold(false)
        assertTrue(control.attach(channel))
        val page = load()
        val lease = control.fullSnapshot(control.offer(channel, task, page)!!, page)!!
        browser.activity(false)
        assertNull(browser.remaining())
        assertTrue(browser.requestIdle(lease, 10))
        browser.take()
        assertFalse(browser.requestIdle(lease, 20))
        port.barriers.single().invoke()
        assertEquals(600_000L, browser.remaining())
        control.hold(true)
        browser.handBack()
        assertTrue(port.snapshots.isEmpty())
        assertFalse(browser.history(History.RELOAD))
        assertEquals(State.CHECK_RESULT, control.state())
    }

    @Test fun activeWorkPreventsShutdownAndTheLastIdleTickNeedsALocalFence() {
        browser.go(site.address)
        browser.activity(false)
        assertNull(browser.remaining())
        browser.settled(port.load, null, null, emptySet())
        browser.busy(playing = false, activeDownload = true)
        assertNull(browser.remaining())
        browser.busy(playing = false, activeDownload = false)
        assertEquals(300_000L, browser.remaining())
        clock += 300_000
        browser.checkIdle()
        assertFalse(browser.manual)
        assertNotNull(port.active)
        port.barriers.single().invoke()
        assertNull(port.active)
        assertEquals(BrowserControl.Owner.OFF, browser.chrome.owner)
        browser.activity(true)
        assertEquals(1, port.opened)
        assertEquals(1, port.requests.size)
    }

    @Test fun aNewControllerRepairsOnlyTheSlotLayoutAndCannotReplayPriorNavigation() {
        val store = BrowserProfileStore(temp.root)
        browser.add()
        load()
        assertTrue(store.save(browser.layout()))
        browser.off(pressure = true)
        port.barriers.single().invoke()
        val next = ManualBrowser(BrowserControl(), port, store.read())
        assertEquals(1, next.selected)
        assertEquals(ManualBrowser.Notice.RESTORE, next.notice)
        assertNull(next.origin)
        assertNull(port.active)
        assertFalse(next.history(History.BACK))
        assertEquals(1, port.requests.size)
    }

    @Test fun changedSiteCannotResumeTheOldConsentOrExportAnotherTabsView() {
        control.hold(false)
        assertTrue(control.attach(channel))
        val page = load()
        control.fullSnapshot(control.offer(channel, task, page)!!, page)
        browser.take()
        port.barriers.single().invoke()
        browser.go(site.address)
        browser.settled(port.load, page.copy(scope = UUID.randomUUID()), site, emptySet())
        assertFalse(browser.chrome.canResume)
        browser.handBack()
        assertTrue(port.snapshots.isEmpty())
        browser.add()
        browser.go(site.address)
        browser.settled(port.load, page, site, History.entries.toSet())
        assertNull(browser.origin)
        assertFalse(browser.history(History.BACK))
        assertEquals(State.PRIVATE, control.state())
    }

    @Test fun failedActionOrUnverifiedHistoryNeverFallsBackToSearchOrRetransmit() {
        port.rejectNavigation = true
        browser.go(site.address)
        assertEquals(ManualBrowser.Notice.FAILED, browser.notice)
        assertEquals(1, port.requests.size)
        port.rejectNavigation = false
        load()
        for (action in History.entries) assertFalse(browser.history(action))
        assertEquals(2, port.requests.size)
    }
}
