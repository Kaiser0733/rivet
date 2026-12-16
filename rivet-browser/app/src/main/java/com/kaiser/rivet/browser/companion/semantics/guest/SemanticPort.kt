package com.kaiser.rivet.browser.companion.semantics.guest

import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.control.BrowserLease
import com.kaiser.rivet.browser.companion.control.BrowserPage
import com.kaiser.rivet.browser.companion.control.BrowserTask
import com.kaiser.rivet.browser.companion.control.PageClass
import java.util.UUID

// No shipping issuer. A URL, context ID or PUBLIC alone is not a storage boundary.
internal class GuestDocument(
    val lease: BrowserLease,
    val storage: Storage,
    val catalog: GuestCatalog,
) {
    enum class Storage { UNKNOWN, PERSONAL, ISOLATED_GUEST }
}

internal class GuestView(
    val document: GuestDocument,
    val page: BrowserPage,
    val binding: UUID,
    val task: BrowserTask,
    val revision: Long,
    val tabCount: Int,
    val surface: Surface,
) {
    enum class Surface { UNKNOWN, TRANSITION, MIXED, AUTH, REVIEWED_TOP }
}

// One explicit native selection. The local issuer must retire its view identity at
// every transition, even same-document changes, under the same owner fence.
internal class SemanticPort(
    private val control: BrowserControl,
    private val document: GuestDocument,
    private val currentView: () -> GuestView?,
) {
    class Read
    class Reply

    private class Pending(val ticket: Read, val view: GuestView, val base: SemanticSnapshot?)
    private class Ready(
        val ticket: Reply, val view: GuestView, val snapshot: SemanticSnapshot, val body: ExternalEvidence
    )

    private val display = UUID.randomUUID()
    private val lease = document.lease
    private var closed = false
    private var pending: Pending? = null
    private var ready: Ready? = null
    private var latest: SemanticSnapshot? = null
    private var seen: GuestView? = null
    private var shown: GuestView? = null
    private var resynced = false

    fun invalidate() = synchronized(control) {
        closed = true
        pending = null
        ready = null
        latest = null
        seen = null
        shown = null
    }

    private fun current(): GuestView? {
        if (closed) return null
        val view = try { currentView() } catch (_: Exception) { null }
        val prior = seen
        if (closed || view == null || view.document !== document ||
            document.storage != GuestDocument.Storage.ISOLATED_GUEST ||
            view.page != lease.request.page || view.page.privacy != PageClass.PUBLIC ||
            view.tabCount !in 1..2 || view.surface != GuestView.Surface.REVIEWED_TOP ||
            view.revision <= 0 || (prior != null && view !== prior && view.revision <= prior.revision) ||
            control.current(view.binding, view.task, lease.token, lease.row) !== lease
        ) {
            invalidate()
            return null
        }
        seen = view
        return view
    }

    // Only a local nonblocking collector may start here. A queued read must re-enter the fence.
    fun read(requester: BrowserTask, base: ViewKey?, collect: (Read) -> Unit): Boolean = synchronized(control) {
        val view = current() ?: return false
        if (view.task != requester || pending != null || ready != null) return false
        val known = latest
        val delta = known?.takeIf { it.key == base }
        if (delta == null && (known != null || base != null)) {
            if (resynced) return false
            resynced = true
        }
        val ticket = Read()
        pending = Pending(ticket, view, delta)
        try {
            collect(ticket)
            true
        } catch (_: Exception) {
            invalidate()
            false
        }
    }

    // The sender is resolved locally from the observation port, never from page data.
    fun received(ticket: Read, sender: GuestView, visible: Array<VisibleField>): Reply? = synchronized(control) {
        val read = pending ?: return null
        if (ticket !== read.ticket) return null
        pending = null
        if (sender !== read.view) {
            invalidate()
            return null
        }
        if (current() !== read.view) return null
        val key = ViewKey(display, sender.revision)
        val snapshot = document.catalog.snapshot(key, visible) ?: run {
            invalidate()
            return null
        }
        if (shown === sender && !snapshot.matches(latest)) {
            invalidate()
            return null
        }
        val body = snapshot.encode(read.base)
        Reply().also { ready = Ready(it, sender, snapshot, body) }
    }

    // Only local nonblocking handoffs here. This is not permission to persist or resend.
    fun export(ticket: Reply, recipient: BrowserTask, sink: (ExternalEvidence) -> Unit): Boolean =
        synchronized(control) {
            val next = ready ?: return false
            if (next.ticket !== ticket) return false
            ready = null
            if (current() !== next.view || next.view.task != recipient) return false
            control.export(lease) {
                latest = next.snapshot
                shown = next.view
                sink(next.body)
            }
        }

    fun readRow(key: ViewKey, handle: Int, recipient: BrowserTask, sink: (ExternalEvidence) -> Unit): Boolean =
        synchronized(control) {
            val prior = shown ?: return false
            if (current() !== prior || prior.task != recipient) return false
            val snapshot = latest?.takeIf { it.key == key } ?: return false
            val row = snapshot.row(handle) ?: return false
            control.export(lease) { sink(row) }
        }
}
