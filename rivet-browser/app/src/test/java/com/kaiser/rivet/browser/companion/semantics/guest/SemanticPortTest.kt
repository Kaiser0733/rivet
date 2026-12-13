package com.kaiser.rivet.browser.companion.semantics.guest

import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.control.BrowserLease
import com.kaiser.rivet.browser.companion.control.BrowserPage
import com.kaiser.rivet.browser.companion.control.BrowserTask
import com.kaiser.rivet.browser.companion.control.PageClass
import com.kaiser.rivet.browser.companion.semantics.guest.GuestDocument.Storage
import com.kaiser.rivet.browser.companion.semantics.guest.GuestField.Role
import com.kaiser.rivet.browser.companion.semantics.guest.GuestView.Surface
import com.kaiser.rivet.browser.companion.semantics.guest.VisibleField.State
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

internal class GuestFixture(storage: Storage = Storage.ISOLATED_GUEST) {
    val owner = BrowserControl()
    val channel = UUID.randomUUID()
    val task = BrowserTask(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
    val page = BrowserPage(UUID.randomUUID(), UUID.randomUUID(), 5, UUID.randomUUID(), PageClass.PUBLIC)
    val heading = GuestField(Role.HEADING, "परिणाम")
    val button = GuestField(Role.BUTTON, "Next")
    val caption = GuestField(Role.TEXT, "Round 2")
    val catalog = GuestCatalog.review(listOf(heading, button, caption))!!
    val rows = arrayOf(VisibleField(heading, State.SHOWN), VisibleField(button, State.SHOWN))
    val exports = mutableListOf<ExternalEvidence>()

    init {
        owner.hold(false)
        check(owner.attach(channel))
        owner.observe(page)
    }

    fun grant(): BrowserLease = owner.fullSnapshot(owner.offer(channel, task, page)!!, page)!!

    val lease = grant()
    val document = GuestDocument(lease, storage, catalog)
    var live: GuestView? = view()
    val port = SemanticPort(owner, document) { live }

    fun view(
        doc: GuestDocument = document, at: BrowserPage = page, sender: UUID = channel,
        who: BrowserTask = task, revision: Long = 1, tabs: Int = 1, surface: Surface = Surface.REVIEWED_TOP,
    ) = GuestView(doc, at, sender, who, revision, tabs, surface)

    fun read(key: ViewKey? = null): SemanticPort.Read {
        lateinit var ticket: SemanticPort.Read
        assertTrue(port.read(task, key) { ticket = it })
        return ticket
    }

    fun accept(key: ViewKey? = null, visible: Array<VisibleField> = rows) =
        checkNotNull(port.received(read(key), live!!, visible))

    fun render(key: ViewKey? = null, visible: Array<VisibleField> = rows): ExternalEvidence {
        assertTrue(port.export(accept(key, visible), task, exports::add))
        return exports.last()
    }
}

class SemanticPortTest {
    @Test fun aPublicClassificationDoesNotProveIsolation() {
        for (storage in listOf(Storage.UNKNOWN, Storage.PERSONAL)) with(GuestFixture(storage)) {
            assertFalse(port.read(task, null) { fail("collector reached") })
        }
        with(GuestFixture()) { assertTrue(render().text.contains("परिणाम")) }
    }

    @Test fun nullUnsettledOrMixedViewsNeverReachTheCollector() {
        for (kind in Surface.entries.filterNot { it == Surface.REVIEWED_TOP }) with(GuestFixture()) {
            live = view(surface = kind)
            assertFalse(port.read(task, null) { fail("unsafe read") })
        }
        with(GuestFixture()) {
            live = null
            assertFalse(port.read(task, null) { fail("missing proof") })
            live = view()
            assertFalse(port.read(task, null) { fail("stale grant") })
        }
    }

    @Test fun anotherBindingTaskOrTabCannotReuseTheReview() {
        val changes = listOf<GuestFixture.() -> GuestView>(
            { view(sender = UUID.randomUUID()) },
            { view(who = task.copy(route = UUID.randomUUID())) },
            { view(who = task.copy(session = UUID.randomUUID())) },
            { view(who = task.copy(run = UUID.randomUUID())) },
            { view(at = page.copy(tab = UUID.randomUUID())) },
            { view(at = page.copy(scope = UUID.randomUUID())) },
            { view(at = page.copy(document = UUID.randomUUID())) },
            { view(at = page.copy(revision = 6)) },
            { view(doc = GuestDocument(lease, Storage.ISOLATED_GUEST, catalog)) },
            { view(tabs = 3) }, { view(tabs = 0) }, { view(revision = 0) },
        )
        for (change in changes) with(GuestFixture()) {
            live = change()
            assertFalse(port.read(task, null) { fail("mismatched proof") })
        }
        with(GuestFixture()) {
            live = view(tabs = 2)
            assertTrue(render().text.isNotBlank())
        }
    }

    @Test fun privateOrUnknownPageCannotReturnAfterCollection() {
        for (kind in PageClass.entries.filterNot { it == PageClass.PUBLIC }) with(GuestFixture()) {
            val next = accept()
            live = view(at = page.copy(privacy = kind), revision = 2)
            assertFalse(port.export(next, task, exports::add))
            assertTrue(exports.isEmpty())
        }
    }

    @Test fun lookalikeFrameAndSameDocumentTransitionDiscardPendingObservations() = with(GuestFixture()) {
        val before = live!!
        val first = read()
        live = view(revision = 2)
        assertNull(port.received(first, before, rows))
        val second = read()
        assertNull(port.received(second, view(revision = 2), rows))
        assertFalse(port.read(task, null) { fail("ambiguous sender") })
        assertTrue(exports.isEmpty())
    }

    @Test fun aChangedRevisionAfterCaptureDoesNotRevealTheOldRows() = with(GuestFixture()) {
        val first = render()
        val old = live
        val next = accept(first.key)
        live = view(revision = 2)
        assertFalse(port.export(next, task, exports::add))
        assertFalse(port.readRow(first.key, 1, task, exports::add))
        live = old
        assertFalse(port.readRow(first.key, 1, task, exports::add))
        assertEquals(1, exports.size)
    }

    @Test fun oldTaskHasNoReadAndNewRouteCannotRedirectTheReply() = with(GuestFixture()) {
        val changed = task.copy(route = UUID.randomUUID())
        assertFalse(port.read(changed, null) { fail("wrong reader") })
        val next = accept()
        assertFalse(port.export(next, changed, exports::add))
        assertFalse(port.export(next, task, exports::add))
        assertTrue(exports.isEmpty())
    }

    @Test fun noSecondReadOrDuplicateCallbackAndTheReplyIsSingleUse() = with(GuestFixture()) {
        val first = read()
        assertFalse(port.read(task, null) { fail("second read") })
        assertNull(port.received(SemanticPort.Read(), live!!, rows))
        val next = port.received(first, live!!, rows)!!
        assertNull(port.received(first, live!!, rows))
        assertFalse(port.read(task, null) { fail("undelivered result") })
        assertFalse(port.export(SemanticPort.Reply(), task, exports::add))
        assertTrue(port.export(next, task, exports::add))
        assertFalse(port.export(next, task, exports::add))
        assertEquals(1, exports.size)
    }

    @Test fun handBackRotatesDisplayAndOldTicketEvenOnSameTab() = with(GuestFixture()) {
        val old = render()
        val next = accept(old.key)
        owner.fenced(owner.revoke()!!)
        val fresh = GuestDocument(grant(), Storage.ISOLATED_GUEST, catalog)
        val now = view(doc = fresh)
        val resumed = SemanticPort(owner, fresh) { now }
        assertFalse(port.export(next, task, exports::add))
        assertFalse(port.readRow(old.key, 1, task, exports::add))
        lateinit var ticket: SemanticPort.Read
        assertTrue(resumed.read(task, old.key) { ticket = it })
        val reply = resumed.received(ticket, now, rows)!!
        assertTrue(resumed.export(reply, task, exports::add))
        assertTrue(exports.last().text.startsWith("full "))
        assertNotEquals(old.key.display, exports.last().key.display)
        assertFalse(resumed.readRow(old.key, 1, task, exports::add))
        assertEquals(2, exports.size)
    }

    @Test fun takeControlDoesNotWaitForLateObservation() = with(GuestFixture()) {
        val ticket = read()
        val ready = CountDownLatch(1)
        val release = CountDownLatch(1)
        val returned = AtomicBoolean(false)
        val accepted = AtomicBoolean(true)
        val late = thread {
            ready.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            accepted.set(port.received(ticket, live!!, rows) != null)
            returned.set(true)
        }
        try {
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            owner.fenced(owner.revoke()!!)
            assertTrue(owner.humanInputAllowed())
        } finally {
            release.countDown()
            late.join(5000)
        }
        assertTrue(returned.get())
        assertFalse(accepted.get())
        assertTrue(exports.isEmpty())
    }

    @Test fun revokedOrUncertainOrDisconnectedMeansNoLastExport() {
        val losses = listOf<GuestFixture.() -> Unit>(
            { owner.revoke(stop = true) }, { owner.disconnect(channel) },
            { owner.hold(true) }, { port.invalidate() }, { live = null },
        )
        for (lose in losses) with(GuestFixture()) {
            val next = accept()
            lose()
            assertFalse(port.export(next, task, exports::add))
            assertTrue(exports.isEmpty())
        }
    }

    @Test fun brokenIssuerOrCollectorClosesWithoutLeakingAnException() = with(GuestFixture()) {
        val fault = SemanticPort(owner, document) { error("synthetic address") }
        assertFalse(fault.read(task, null) { fail("issuer failed") })
        assertFalse(port.read(task, null) { error("synthetic collector") })
        assertFalse(port.read(task, null) { fail("closed") })
    }
}
