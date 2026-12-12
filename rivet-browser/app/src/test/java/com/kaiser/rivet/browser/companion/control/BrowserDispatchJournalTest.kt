package com.kaiser.rivet.browser.companion.control

import com.kaiser.rivet.browser.ipc.BrowserWire.State
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

class BrowserDispatchJournalTest {
    @get:Rule val temp = TemporaryFolder()
    private val arrivals = mutableListOf<UUID>()

    @Test fun closeBeforeMarkProvesCancellationAndConsumesTheAttempt() {
        val id = UUID.randomUUID()
        BrowserDispatchJournal(temp.root).use { journal ->
            val old = Session(journal, { fail() }, { false })
            old.prepare(old.grant(), id)
        }
        BrowserDispatchJournal(temp.root).use { journal ->
            assertEquals(Disposition.CANCELLED, journal.receipt(id))
            assertFalse(journal.unresolved())
            val next = Session(journal, { fail() }, { false })
            val approval = next.control.approve(next.grant(), id)!!
            assertFalse(next.worker.prepare(approval))
        }
    }

    @Test fun lossAfterDurableMarkButBeforeHandoffBlocksAChangedCallId() {
        val id = UUID.randomUUID()
        BrowserDispatchJournal(temp.root).use { journal ->
            val old = Session(journal, { fail() }, { false })
            assertTrue(old.worker.arm(old.prepare(old.grant(), id)))
        }
        repeat(2) {
            BrowserDispatchJournal(temp.root).use { journal ->
                val next = Session(journal, { fail() }, { false })
                assertEquals(Disposition.MAY_HAVE_SENT, next.worker.checkResult(id))
                assertEquals(State.CHECK_RESULT, next.control.state())
                assertNull(next.control.offer(next.channel, next.task, next.page))
                assertFalse(journal.prepare(UUID.randomUUID()))
            }
        }
    }

    @Test fun aThrownRendererCallAfterCrossingIsNeverAConfirmedCancellation() {
        val id = UUID.randomUUID()
        BrowserDispatchJournal(temp.root).use { journal ->
            val old = Session(journal, {
                assertEquals(Disposition.MAY_HAVE_SENT, journal.receipt(it.id))
                arrivals.add(it.id)
                error("inert handoff interrupted")
            }, { false })
            val save = old.prepare(old.grant(), id)
            old.worker.arm(save)
            assertEquals(Disposition.MAY_HAVE_SENT, old.worker.dispatch(save))
            assertThrows(IllegalStateException::class.java) { journal.abort(id) }
            old.control.fenced(old.control.revoke(stop = true)!!)
            assertEquals(Disposition.MAY_HAVE_SENT, old.worker.dispatch(save))
            assertEquals(State.CHECK_RESULT, old.control.state())
        }
        BrowserDispatchJournal(temp.root).use { journal ->
            val next = Session(journal, { fail() }, { false })
            assertEquals(Disposition.MAY_HAVE_SENT, next.worker.checkResult(id))
            assertFalse(journal.prepare(UUID.randomUUID()))
        }
        assertEquals(listOf(id), arrivals)
    }

    @Test fun arrivalWithoutReceiptStaysUnknownUntilIndependentProofAndNeverRepeats() {
        val id = UUID.randomUUID()
        BrowserDispatchJournal(temp.root).use { journal ->
            val old = Session(journal, { arrivals.add(it.id) }, { false })
            val save = old.prepare(old.grant(), id)
            assertTrue(old.worker.arm(save))
            assertEquals(Disposition.MAY_HAVE_SENT, old.worker.dispatch(save))
            old.control.fenced(old.control.disconnect(old.channel)!!)
            assertEquals(Disposition.MAY_HAVE_SENT, old.worker.checkResult(id))
        }
        BrowserDispatchJournal(temp.root).use { journal ->
            val next = Session(journal, { fail() }, arrivals::contains)
            assertNull(next.control.offer(next.channel, next.task, next.page))
            assertNull(next.worker.checkResult(UUID.randomUUID()))
            assertEquals(Disposition.VERIFIED, next.worker.checkResult(id))
            assertEquals(State.USER, next.control.state())
        }
        BrowserDispatchJournal(temp.root).use { journal ->
            assertEquals(Disposition.VERIFIED, journal.receipt(id))
            assertFalse(journal.prepare(id))
            assertEquals(listOf(id), arrivals)
        }
    }

    @Test fun aClosedWriterOrTornRecordCannotDispatch() {
        val journal = BrowserDispatchJournal(temp.root)
        val current = Session(journal, { fail() }, { false })
        val save = current.prepare(current.grant())
        journal.close()
        assertFalse(current.worker.arm(save))
        assertEquals(State.CHECK_RESULT, current.control.state())
        assertEquals(Disposition.PREPARED, current.worker.dispatch(save))

        val file = temp.root.listFiles()!!.single()
        file.appendBytes(byteArrayOf(1))
        assertThrows(IllegalStateException::class.java) { BrowserDispatchJournal(temp.root) }
        file.writeBytes(ByteArray(28))
        assertThrows(IllegalStateException::class.java) { BrowserDispatchJournal(temp.root) }
    }

    @Test fun aClosedWriterAfterMarkStopsTheFinalHandoff() {
        val journal = BrowserDispatchJournal(temp.root)
        val current = Session(journal, { fail() }, { false })
        val save = current.prepare(current.grant())
        assertTrue(current.worker.arm(save))
        journal.close()
        assertEquals(Disposition.MAY_HAVE_SENT, current.worker.dispatch(save))
        BrowserDispatchJournal(temp.root).use { reopened ->
            assertTrue(reopened.unresolved())
            assertThrows(IllegalStateException::class.java) { reopened.abort(save.id) }
        }
    }

    @Test fun writesAreOnlyFramedIdsAndDispositions() {
        BrowserDispatchJournal(temp.root).use { journal ->
            val session = Session(journal, { arrivals.add(it.id) }, arrivals::contains)
            val save = session.prepare(session.grant())
            session.worker.arm(save)
            session.worker.dispatch(save)
            session.worker.checkResult(save.id)
            val bytes = temp.root.listFiles()!!.single().readBytes()
            assertEquals(3 * 28, bytes.size)
            val reader = java.nio.ByteBuffer.wrap(bytes)
            for (state in listOf(1, 3, 4)) {
                assertEquals(0x52425631, reader.int)
                assertEquals(save.id, UUID(reader.long, reader.long))
                assertEquals(state, reader.int)
                reader.int
            }
        }
    }
}
