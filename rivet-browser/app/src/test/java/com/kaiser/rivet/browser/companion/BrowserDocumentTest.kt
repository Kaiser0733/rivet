package com.kaiser.rivet.browser.companion

import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.control.BrowserPage
import com.kaiser.rivet.browser.companion.control.BrowserTask
import com.kaiser.rivet.browser.companion.control.PageClass
import com.kaiser.rivet.browser.companion.engine.BrowserDocument
import com.kaiser.rivet.browser.companion.engine.BrowserIdleController
import com.kaiser.rivet.browser.companion.engine.InertPort
import com.kaiser.rivet.browser.companion.engine.ManualBrowserPort
import com.kaiser.rivet.browser.companion.engine.Navigation.History
import com.kaiser.rivet.browser.ipc.BrowserWire
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
class BrowserDocumentTest {
    private val control = BrowserControl(statusOnly = true)
    private val port = InertPort()
    private val channel = UUID.randomUUID()
    private val browser = ManualBrowser(control, port)

    private fun begin(): BrowserDocument {
        browser.go("first.example")
        return BrowserDocument(browser, port.active!!).also { it.begin(port.load); it.start() }
    }

    @Test fun startingTheHumanEngineDoesNotHoldTheStatusMailboxLock() {
        assertTrue(control.manual { assertFalse(Thread.holdsLock(control)) })
        val shared = BrowserControl()
        assertTrue(shared.manual { assertTrue(Thread.holdsLock(shared)) })
    }

    @Test fun signedInOrPublicLookingPagesCannotIssueLeasesOrHideManualControls() {
        check(control.attach(channel))
        val doc = begin()
        assertNull(browser.origin)
        assertTrue(doc.location("https://next.example/path?x=1"))
        doc.changed(History.BACK, true)
        doc.finish(true)
        assertEquals("https://next.example", browser.origin)
        assertTrue(browser.can(History.BACK))
        assertTrue(browser.can(History.RELOAD))
        assertFalse(browser.can(History.FORWARD))
        val page = BrowserPage(browser.slot, UUID.randomUUID(), 1, UUID.randomUUID(), PageClass.PUBLIC)
        control.observe(page)
        control.hold(false)
        val task = BrowserTask(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
        assertNull(control.offer(channel, task, page))
        assertEquals(BrowserWire.State.PRIVATE, control.state())
        assertNull(control.disconnect(channel))
        assertTrue(browser.manual)
        assertEquals(BrowserWire.State.DETACHED, control.state())
        assertEquals(1, port.opened)
    }

    @Test fun callbacksNeverBecomeSearchOrRevealAnUncommittedStart() {
        val doc = begin()
        for (bad in listOf(null, "", "http://news.example", "https://bad@news.example",
                "https://news.example:99999", "https://127.0.0.1", "file:///sdcard/x",
                "news.example", "http blah", " about:blank", "https://news.example/ ")) {
            assertFalse(doc.location(bad))
        }
        doc.finish(true)
        assertNull(browser.origin)
        assertEquals(ManualBrowser.Notice.FAILED, browser.notice)
        assertFalse(browser.can(History.RELOAD))
        assertEquals(1, port.requests.size)
    }

    @Test fun blankSessionStopDoesNotReleaseTheFirstNavigationOrPermitAReplay() {
        browser.go("one.example")
        val doc = BrowserDocument(browser, port.active!!)
        doc.begin(port.load)
        doc.stop(true)
        browser.go("one.example")
        assertEquals(1, port.requests.size)
        assertTrue(browser.loading)
        doc.start()
        doc.location("https://one.example/")
        doc.stop(true)
        assertFalse(browser.loading)
        assertEquals("https://one.example", browser.origin)
    }

    @Test fun fragmentAndHistoryChangesStayLocalAndNeverGrantAnotherRequest() {
        val doc = begin()
        doc.location("https://one.example/")
        doc.finish(true)
        assertTrue(doc.location("https://one.example/#fragment"))
        assertEquals("https://one.example/#fragment", browser.address)
        doc.changed(History.FORWARD, true)
        assertTrue(browser.can(History.FORWARD))
        doc.changed(History.FORWARD, false)
        assertFalse(browser.can(History.FORWARD))
        assertEquals(1, port.requests.size)
    }

    @Test fun pausedSlotsKeepOnlyAnOriginForDeliberateRootReload() {
        val first = begin()
        first.location("https://simple.example/")
        first.finish(true)
        browser.add()
        val second = begin()
        second.location("https://other.example/callback?token=synthetic#fragment")
        second.finish(true)
        browser.select(0)
        assertEquals("https://simple.example", browser.parkedHome)
        assertNull(browser.address)
        assertFalse(first.location("https://late.example"))
        browser.select(1)
        assertNull(browser.parkedHome)
        assertNull(browser.origin)
        assertEquals(2, port.requests.size)
        assertNull(port.active)
    }

    @Test fun cancellingAndRendererLossInvalidateEvenAnOldTabWithTheSameId() {
        val first = begin()
        val oldVisit = port.active!!
        browser.cancelLoad()
        assertEquals(ManualBrowser.Notice.CANCELLED, browser.notice)
        assertFalse(first.location("https://late.example"))
        assertNull(port.active)
        val second = begin()
        assertNotSame(oldVisit, port.active)
        browser.rendererLost(oldVisit)
        assertTrue(browser.loading)
        browser.rendererLost(port.active!!)
        assertEquals(ManualBrowser.Notice.LOST, browser.notice)
        assertFalse(second.location("https://late.example"))
        assertNull(port.active)
        assertFalse(browser.loading)
        assertEquals(2, port.requests.size)
    }

    @Test fun engineStillIdlesWhenTheLastLiveTabWasClosed() {
        val resident = object : ManualBrowserPort by port { override val resident = true }
        var now = 5L
        val owner = ManualBrowser(control, resident, idle = BrowserIdleController { now })
        owner.activity(false)
        assertEquals(300_000L, owner.remaining())
        now += 299_999L
        assertEquals(1L, owner.remaining())
        owner.playing(true)
        assertNull(owner.remaining())
        owner.transferring(true)
        owner.playing(false)
        assertNull(owner.remaining())
        owner.transferring(false)
        assertEquals(300_000L, owner.remaining())
        now += 300_001L
        owner.checkIdle()
        port.barriers.single().invoke()
        assertEquals(BrowserControl.Owner.OFF, owner.chrome.owner)
    }

    @Test fun errorAndRepostHaveNoHistoryOrFallbackAction() {
        val doc = begin()
        doc.location("https://one.example/")
        doc.refuse(ManualBrowser.Notice.REPOST)
        doc.finish(true)
        assertFalse(browser.loading)
        assertNull(browser.origin)
        assertEquals(ManualBrowser.Notice.REPOST, browser.notice)
        assertFalse(browser.history(History.RELOAD))
        assertEquals(1, port.requests.size)
    }
}
