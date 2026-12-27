package com.kaiser.rivet.browser.companion

import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.control.BrowserPage
import com.kaiser.rivet.browser.companion.control.PageClass
import com.kaiser.rivet.browser.companion.engine.BrowserDocument
import com.kaiser.rivet.browser.companion.engine.BrowserIdleController
import com.kaiser.rivet.browser.companion.engine.BrowserProfileStore
import com.kaiser.rivet.browser.companion.engine.InertPort
import com.kaiser.rivet.browser.companion.engine.Navigation.History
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
    private val browser = ManualBrowser(control, port, idle = BrowserIdleController { clock }).apply {
        var shutdowns = 0
        onShutdown = { shutdowns++ }
    }
    private val site = BrowserAddressPolicy.commit("fixture.example")!!

    private fun load(): BrowserPage {
        browser.go(site.address)
        val page = BrowserPage(browser.slot, UUID.randomUUID(), 1L, UUID.randomUUID(), PageClass.PUBLIC)
        browser.settled(port.load, page, site, emptySet())
        return page
    }

    @Test fun activeWorkPreventsShutdownAndTheLastIdleTickNeedsALocalFence() {
        var shutdowns = 0
        browser.onShutdown = { shutdowns++ }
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
        assertEquals(1, shutdowns)
        browser.activity(true)
    }

    @Test fun anAgentCommandKeepsTheBrowserAlivePastTheIdleDeadline() {
        load()
        var shutdowns = 0
        browser.onShutdown = { shutdowns++ }
        browser.agentWorking(true)
        browser.activity(false)
        assertNull(browser.remaining())
        clock += 1_000_000
        browser.checkIdle()
        assertTrue(port.barriers.isEmpty())
        assertEquals(0, shutdowns)
        browser.agentWorking(false)
        assertEquals(300_000L, browser.remaining())
    }

    @Test fun foregroundEntryCancelsAnIdleShutdownBeforeItsFenceRuns() {
        load()
        var shutdowns = 0
        browser.onShutdown = { shutdowns++ }
        browser.activity(false)
        assertEquals(300_000L, browser.remaining())
        clock += 300_000
        browser.checkIdle()
        browser.activity(true)
        port.barriers.single().invoke()
        assertEquals(0, shutdowns)
        assertNotNull(port.active)
        assertTrue(browser.manual)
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

    @Test fun userAndAgentNavigationShareTheLiveTabAndLatestActionWins() {
        load()
        browser.agentGo("https://agent.example/")
        assertEquals(2, port.requests.size)
        val doc = BrowserDocument(browser, checkNotNull(port.active))
        doc.begin(port.load)
        doc.start()
        assertTrue(doc.location("https://agent.example/"))
        doc.stop(true)
        assertEquals("https://agent.example", browser.origin)
        browser.go("https://user.example/")
        assertEquals(3, port.requests.size)
        assertEquals((port.requests.last() as com.kaiser.rivet.browser.companion.engine.Navigation.Go)
            .target.address, "https://user.example/")
    }

    @Test fun privatePageClearsHistoryAndAgentAccessUntilAPublicPageSettles() {
        control.attach(UUID.randomUUID())
        val page = load()
        browser.go("accounts.example")
        val auth = page.copy(document = UUID.randomUUID(), revision = 2L, privacy = PageClass.AUTH)
        browser.settled(port.load, auth, BrowserAddressPolicy.web("https://accounts.example/"), History.entries.toSet())
        assertEquals(ManualBrowser.Notice.PRIVATE, browser.notice)
        assertEquals(com.kaiser.rivet.browser.ipc.BrowserWire.State.PRIVATE, control.state())
        assertNull(browser.origin)
        assertFalse(browser.history(History.BACK))
        assertFalse(browser.agentHistory(History.RELOAD))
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
