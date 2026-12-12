package com.kaiser.rivet.browser.companion.control

import com.kaiser.rivet.browser.ipc.BrowserWire.State
import java.util.UUID

internal class BrowserControl {
    enum class Owner { OFF, USER, HAND_BACK, AGENT, REVOKING }

    private var owner = Owner.USER
    private var binding: UUID? = null
    private var page: BrowserPage? = null
    private var paused: BrowserTask? = null
    private var lease: BrowserLease? = null
    private var revocation: Revocation? = null
    private var proposal: HandBack? = null
    private var approval: BrowserAttempt? = null
    private var claimed: BrowserAttempt? = null
    private var checkResult = true

    @Synchronized
    fun state(): State = when {
        binding == null || owner == Owner.OFF -> State.DETACHED
        page?.privacy != PageClass.PUBLIC -> State.PRIVATE
        checkResult -> State.CHECK_RESULT
        owner == Owner.AGENT -> State.WATCH
        paused != null || owner != Owner.USER -> State.PAUSED
        else -> State.USER
    }

    @Synchronized
    fun humanInputAllowed() = owner == Owner.USER

    @Synchronized
    fun attach(channel: UUID): Boolean {
        if (binding != null || owner != Owner.USER) return false
        binding = channel
        return true
    }

    @Synchronized
    fun disconnect(channel: UUID): Revocation? {
        if (channel != binding) return null
        binding = null
        return revoke(stop = true)
    }

    @Synchronized
    fun observe(value: BrowserPage?): Revocation? {
        page = value
        if (owner == Owner.USER || owner == Owner.OFF) return null
        return revoke()
    }

    @Synchronized
    fun revoke(stop: Boolean = false, turnOff: Boolean = false): Revocation? {
        if (owner == Owner.OFF) return null
        if (stop || turnOff) paused = null
        lease = null
        proposal = null
        approval = null
        claimed = null
        owner = Owner.REVOKING
        if (turnOff) binding = null
        return Revocation(turnOff || revocation?.turnOff == true).also { revocation = it }
    }

    // Only the local input/renderer barrier can acknowledge this ticket, never the remote run.
    @Synchronized
    fun fenced(ticket: Revocation) {
        if (ticket !== revocation) return
        revocation = null
        owner = if (ticket.turnOff) Owner.OFF else Owner.USER
    }

    @Synchronized
    fun offer(channel: UUID, task: BrowserTask, reviewed: BrowserPage): HandBack? {
        if (binding != channel || owner != Owner.USER || checkResult) return null
        if (paused != null && paused != task) return null
        if (reviewed != page || reviewed.privacy != PageClass.PUBLIC) return null
        owner = Owner.HAND_BACK
        paused = task
        return HandBack(channel, task, reviewed).also { proposal = it }
    }

    @Synchronized
    fun fullSnapshot(ticket: HandBack, observed: BrowserPage): BrowserLease? {
        if (proposal !== ticket || owner != Owner.HAND_BACK) return null
        proposal = null
        if (observed != page || observed != ticket.page || checkResult) {
            owner = Owner.USER
            return null
        }
        owner = Owner.AGENT
        return BrowserLease(ticket).also { lease = it }
    }

    @Synchronized
    fun current(binding: UUID, task: BrowserTask, token: UUID, row: BrowserLease.Row): BrowserLease? {
        val current = lease ?: return null
        if (binding != this.binding || task != paused || checkResult) return null
        return current.takeIf { it.token == token && it.row == row && it.request.page == page }
    }

    @Synchronized
    fun approve(current: BrowserLease, attemptId: UUID): BrowserAttempt? {
        if (lease !== current || checkResult || approval != null) return null
        return BrowserAttempt(current, attemptId).also { approval = it }
    }

    @Synchronized
    fun claim(attempt: BrowserAttempt): Boolean {
        if (attempt !== approval || checkResult) return false
        approval = null
        claimed = attempt
        checkResult = true
        return true
    }

    @Synchronized
    fun hold(unresolved: Boolean) {
        claimed = null
        checkResult = unresolved
    }

    @Synchronized
    fun revoked(attempt: BrowserAttempt) = attempt.lease !== lease

    // Sinks are local, nonblocking final handoffs. No waits or I/O inside the owner lock.
    @Synchronized
    fun handoff(attempt: BrowserAttempt, sink: (BrowserAttempt) -> Unit): Boolean {
        if (lease !== attempt.lease || claimed !== attempt) return false
        claimed = null
        sink(attempt)
        return true
    }

    @Synchronized
    fun export(expected: BrowserLease, sink: (BrowserLease.Row) -> Unit): Boolean {
        if (lease !== expected || checkResult) return false
        sink(expected.row)
        return true
    }
}
