package com.kaiser.rivet.browser.companion.ipc

import com.kaiser.rivet.browser.companion.control.BrowserAttempt
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.control.BrowserDispatchJournal
import com.kaiser.rivet.browser.companion.control.Disposition
import java.util.UUID

// The serial worker owns disk I/O. Take control and Stop need only the separate local fence.
internal class BrowserDispatcher(
    private val control: BrowserControl,
    private val journal: BrowserDispatchJournal,
    private val offerToRenderer: (BrowserAttempt) -> Unit,
    private val independentReceipt: (UUID) -> Boolean
) {
    private var pending: BrowserAttempt? = null

    init { control.hold(journal.unresolved()) }

    @Synchronized
    fun prepare(attempt: BrowserAttempt): Boolean {
        if (pending != null || !control.claim(attempt)) return false
        return guarded(false) {
            if (journal.prepare(attempt.id)) {
                pending = attempt
                true
            } else {
                control.hold(journal.unresolved())
                false
            }
        }
    }

    @Synchronized
    fun arm(attempt: BrowserAttempt): Boolean {
        if (pending !== attempt || journal.receipt(attempt.id) != Disposition.PREPARED) return false
        return guarded(false) {
            journal.mark(attempt.id)
            true
        }
    }

    @Synchronized
    fun settleRevoked(): Disposition? {
        val attempt = pending ?: return null
        if (!control.revoked(attempt)) return null
        pending = null
        return guarded(Disposition.MAY_HAVE_SENT) {
            journal.abort(attempt.id)
            control.hold(false)
            Disposition.CANCELLED
        }
    }

    @Synchronized
    fun dispatch(attempt: BrowserAttempt): Disposition? {
        val prior = journal.receipt(attempt.id)
        if (pending !== attempt || prior != Disposition.MAY_HAVE_SENT) return prior
        pending = null
        return guarded(Disposition.MAY_HAVE_SENT) {
            val result = journal.cross(attempt.id) { control.handoff(attempt, offerToRenderer) }
            control.hold(journal.unresolved())
            result
        }
    }

    @Synchronized
    fun checkResult(id: UUID): Disposition? {
        val prior = journal.receipt(id)
        if (prior != Disposition.MAY_HAVE_SENT || pending != null) return prior
        return guarded(Disposition.MAY_HAVE_SENT) {
            if (!independentReceipt(id)) return@guarded prior
            journal.verify(id)
            control.hold(journal.unresolved())
            Disposition.VERIFIED
        }
    }

    private inline fun <T> guarded(fallback: T, operation: () -> T): T {
        return try {
            operation()
        } catch (_: Exception) {
            control.hold(true)
            fallback
        }
    }
}
