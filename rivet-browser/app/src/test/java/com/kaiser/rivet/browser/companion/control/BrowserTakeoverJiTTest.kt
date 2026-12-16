package com.kaiser.rivet.browser.companion.control

import com.kaiser.rivet.browser.companion.ipc.BrowserDispatcher
import com.kaiser.rivet.browser.ipc.BrowserWire.State
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

internal class Session(
    private val journal: BrowserDispatchJournal,
    sink: (BrowserAttempt) -> Unit,
    receipt: (UUID) -> Boolean
) {
    val control = BrowserControl()
    val channel = UUID.randomUUID()
    val task = BrowserTask(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
    val page = BrowserPage(UUID.randomUUID(), UUID.randomUUID(), 1, UUID.randomUUID(), PageClass.PUBLIC)
    val worker = BrowserDispatcher(control, journal, sink, receipt)

    init {
        check(control.attach(channel))
        control.observe(page)
    }

    fun grant(): BrowserLease {
        val request = checkNotNull(control.offer(channel, task, page))
        return checkNotNull(control.fullSnapshot(request, page))
    }

    fun prepare(lease: BrowserLease, id: UUID = UUID.randomUUID()): BrowserAttempt {
        val attempt = checkNotNull(control.approve(lease, id))
        check(worker.prepare(attempt))
        return attempt
    }
}

class BrowserTakeoverJiTTest {
    @get:Rule val temp = TemporaryFolder()
    private val ledger by lazy { BrowserDispatchJournal(temp.root) }
    private val arrivals = mutableListOf<UUID>()
    private val session by lazy { Session(ledger, { arrivals.add(it.id) }, arrivals::contains) }
    private val control get() = session.control
    private val worker get() = session.worker

    @After fun close() = ledger.close()

    @Test fun takeBeforeDispatchBlocksLateSaveAndReplyWhileDifferentNextStepWorks() {
        val old = session.grant()
        val save = session.prepare(old)
        assertTrue(worker.arm(save))
        assertFalse(control.humanInputAllowed())
        val fence = control.revoke()!!
        assertFalse(control.humanInputAllowed())
        control.fenced(fence)
        assertTrue(control.humanInputAllowed())
        assertEquals(Disposition.CANCELLED, worker.dispatch(save))
        assertFalse(control.export(old) { fail("late data") })
        assertTrue(arrivals.isEmpty())

        val fresh = session.grant()
        assertEquals(old.request.page.tab, fresh.request.page.tab)
        assertEquals(old.request.task, fresh.request.task)
        assertNotEquals(old.token, fresh.token)
        assertNotEquals(old.row.document, fresh.row.document)
        assertNull(control.current(session.channel, session.task, old.token, old.row))
        assertNull(control.current(session.channel, session.task, fresh.token, old.row))
        assertNull(control.current(session.channel, session.task, fresh.token, fresh.row.copy(handle = old.row.handle)))
        assertSame(fresh, control.current(session.channel, session.task, fresh.token, fresh.row))
        assertFalse(control.export(old) { fail("stale result after hand-back") })
        assertTrue(control.export(fresh) { assertEquals(fresh.row, it) })
        assertFalse(worker.prepare(control.approve(fresh, save.id)!!))
        val next = session.prepare(fresh)
        assertTrue(worker.arm(next))
        assertEquals(Disposition.MAY_HAVE_SENT, worker.dispatch(next))
        assertEquals(Disposition.VERIFIED, worker.checkResult(next.id))
        assertEquals(listOf(next.id), arrivals)
    }

    @Test fun waitingForTheRendererDoesNotHoldTheHumanOrReviveAnOldGrant() {
        val save = session.prepare(session.grant())
        val ready = CountDownLatch(1)
        val release = CountDownLatch(1)
        val result = AtomicReference<Disposition>()
        val late = thread {
            check(worker.arm(save))
            ready.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            result.set(worker.dispatch(save))
        }
        try {
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            control.fenced(control.revoke()!!)
            assertTrue(control.humanInputAllowed())
            assertTrue(late.isAlive)
        } finally {
            release.countDown()
            late.join(5000)
        }
        assertEquals(Disposition.CANCELLED, result.get())
        assertTrue(arrivals.isEmpty())
    }

    @Test fun queuedWorkCanSettleAndHandBackWithoutWaitingForItsCallback() {
        for (mark in listOf(false, true)) {
            val old = session.grant()
            val save = session.prepare(old)
            if (mark) assertTrue(worker.arm(save))
            assertNull(worker.settleRevoked())
            control.fenced(control.revoke()!!)
            assertEquals(Disposition.CANCELLED, worker.settleRevoked())
            val fresh = session.grant()
            assertFalse(worker.arm(save))
            assertEquals(Disposition.CANCELLED, worker.dispatch(save))
            assertTrue(control.export(fresh) { assertEquals(fresh.row, it) })
            assertTrue(arrivals.isEmpty())
            control.fenced(control.revoke()!!)
        }
    }

    @Test fun aStaleBarrierCannotUnlockThePageOrRestoreAStoppedRun() {
        val old = session.grant()
        val stale = control.revoke()!!
        val stop = control.revoke(stop = true)!!
        control.fenced(stale)
        assertFalse(control.humanInputAllowed())
        control.fenced(stop)
        assertTrue(control.humanInputAllowed())
        assertEquals(State.USER, control.state())
        assertNull(control.approve(old, UUID.randomUUID()))
        assertFalse(control.attach(UUID.randomUUID()))
    }

    @Test fun noOtherSessionRouteGenerationOrBindingCanTakeTheLease() {
        val lease = session.grant()
        val task = session.task
        val rivals = listOf(
            task.copy(session = UUID.randomUUID()),
            task.copy(run = UUID.randomUUID()),
            task.copy(route = UUID.randomUUID())
        )
        assertNull(control.current(UUID.randomUUID(), task, lease.token, lease.row))
        for (other in rivals) {
            assertNull(control.current(session.channel, other, lease.token, lease.row))
        }
        control.fenced(control.revoke()!!)
        assertNull(control.offer(UUID.randomUUID(), task, session.page))
        for (other in rivals) assertNull(control.offer(session.channel, other, session.page))
        val ticket = control.offer(session.channel, task, session.page)!!
        assertFalse(control.humanInputAllowed())
        assertNull(control.fullSnapshot(ticket, session.page.copy(revision = 2)))
        assertNull(control.fullSnapshot(ticket, session.page))
        assertEquals(State.PAUSED, control.state())
    }

    @Test fun evenSignedInAndAmbiguousPagesStayDarkAcrossPendingActions() {
        for (kind in PageClass.entries.filterNot { it == PageClass.PUBLIC }) {
            val lease = session.grant()
            val save = session.prepare(lease)
            val changed = session.page.copy(privacy = kind)
            val barrier = control.observe(changed)!!
            assertEquals(State.PRIVATE, control.state())
            assertFalse(control.export(lease) { fail("private page") })
            control.fenced(barrier)
            assertTrue(worker.arm(save))
            assertEquals(Disposition.CANCELLED, worker.dispatch(save))
            assertNull(control.offer(session.channel, session.task, changed))
            assertNull(control.offer(session.channel, session.task, session.page))
            assertTrue(arrivals.isEmpty())
            control.observe(session.page)
        }
    }

    @Test fun disconnectDuringSnapshotOrBeforeDispatchRequiresANewExplicitGrant() {
        val first = control.offer(session.channel, session.task, session.page)!!
        control.fenced(control.disconnect(session.channel)!!)
        assertNull(control.fullSnapshot(first, session.page))
        assertEquals(State.DETACHED, control.state())
        val rebound = UUID.randomUUID()
        assertTrue(control.attach(rebound))
        assertNull(control.offer(session.channel, session.task, session.page))
        val next = control.offer(rebound, session.task, session.page)!!
        val save = session.prepare(control.fullSnapshot(next, session.page)!!)
        assertTrue(worker.arm(save))
        assertNull(control.disconnect(session.channel))
        control.fenced(control.disconnect(rebound)!!)
        assertEquals(Disposition.CANCELLED, worker.dispatch(save))
        assertTrue(arrivals.isEmpty())
    }

    @Test fun consentCannotBeCopiedOrSpentTwice() {
        val lease = session.grant()
        val consent = control.approve(lease, UUID.randomUUID())!!
        assertNull(control.approve(lease, UUID.randomUUID()))
        assertFalse(worker.prepare(BrowserAttempt(lease, consent.id)))
        assertTrue(worker.prepare(consent))
        assertTrue(worker.arm(consent))
        assertFalse(worker.arm(consent))
        assertFalse(control.handoff(BrowserAttempt(lease, consent.id)) { fail("copied grant") })
        repeat(2) { assertEquals(Disposition.MAY_HAVE_SENT, worker.dispatch(consent)) }
        assertFalse(control.handoff(consent) { fail("second submission") })
        assertEquals(Disposition.VERIFIED, worker.checkResult(consent.id))
        assertFalse(worker.prepare(consent))
        assertEquals(listOf(consent.id), arrivals)
    }
}
