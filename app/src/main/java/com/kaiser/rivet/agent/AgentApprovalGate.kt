package com.kaiser.rivet.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

internal data class ApprovalLapse(val request: AgentApprovalRequest, val reason: String)

internal class ApprovalUnavailable(val code: String) : Exception(code)

class AgentApprovalGate(
    private val elapsedNanos: () -> Long = System::nanoTime,
    private val identify: (AgentApprovalRequest) -> AgentApprovalRequest = { it },
) {
    private data class Pending(
        val owner: Any?,
        val request: AgentApprovalRequest,
        val decision: CompletableDeferred<Boolean>,
        val displayedAt: CompletableDeferred<Long> = CompletableDeferred(),
        var startedAtNanos: Long? = null,
    )

    private val lock = Any()
    private val queue = ArrayDeque<Pending>()
    private var nextToken = 0L
    private val mutablePending = MutableStateFlow<AgentApprovalRequest?>(null)
    val pending: StateFlow<AgentApprovalRequest?> = mutablePending.asStateFlow()

    private val mutableLapses = MutableSharedFlow<ApprovalLapse>(extraBufferCapacity = 16)
    internal val lapses = mutableLapses.asSharedFlow()

    private fun publishLapse(request: AgentApprovalRequest, reason: String) {
        mutableLapses.tryEmit(ApprovalLapse(request, reason))
    }

    /** Time spent behind another card is not charged to this review. */
    private fun displayHead() {
        val head = queue.firstOrNull()
        if (head != null && head.startedAtNanos == null) {
            head.startedAtNanos = elapsedNanos()
            head.displayedAt.complete(checkNotNull(head.startedAtNanos))
        }
        mutablePending.value = head?.request
    }

    suspend fun await(request: AgentApprovalRequest): Boolean = await(request, owner = null)

    suspend fun await(request: AgentApprovalRequest, owner: Any?): Boolean {
        val item = synchronized(lock) {
            check(nextToken < Long.MAX_VALUE) { "Approval token space exhausted." }
            val identified = identify(request).copy(approvalToken = ++nextToken)
            Pending(owner, identified, CompletableDeferred()).also {
                queue.addLast(it)
                displayHead()
            }
        }
        return try {
            val shownAt = item.displayedAt.await()
            val remaining = (APPROVAL_NS - (elapsedNanos() - shownAt)) / NANOS_PER_MILLI
            withTimeoutOrNull(remaining.coerceAtLeast(1)) { item.decision.await() } ?: run {
                resolve(item.request.approvalToken, approved = false, rejection = "approval_expired")
                item.decision.await()
            }
        } finally {
            val abandoned = synchronized(lock) {
                queue.remove(item).also { if (it) displayHead() }
            }
            if (abandoned) publishLapse(item.request, "waiting turn cancelled")
        }
    }

    suspend fun grant(approvalToken: Long): Boolean {
        val current = synchronized(lock) {
            queue.firstOrNull()?.takeIf { it.request.approvalToken == approvalToken }
        } ?: return false
        val currentDetails = try { current.request.reviewAtGrant?.invoke() != false }
        catch (e: CancellationException) { throw e } catch (_: Exception) { false }
        return resolve(approvalToken, approved = true,
            rejection = if (currentDetails) null else "approval_changed")
    }

    fun resolve(approvalToken: Long, approved: Boolean): Boolean {
        if (approved && synchronized(lock) { queue.firstOrNull()?.request?.reviewAtGrant != null }) {
            // Production acceptance must pass the live native review, not a raw Boolean.
            return false
        }
        return resolve(approvalToken, approved, rejection = null)
    }

    private fun resolve(approvalToken: Long, approved: Boolean, rejection: String?): Boolean = synchronized(lock) {
        val current = queue.firstOrNull()?.takeIf { it.request.approvalToken == approvalToken } ?: return false
        val shownAt = checkNotNull(current.startedAtNanos)
        val reason = if (!reviewLive(shownAt)) "approval_expired" else rejection
        queue.removeFirst()
        displayHead()
        if (reason != null) {
            publishLapse(current.request, reason)
            current.decision.completeExceptionally(ApprovalUnavailable(reason))
            false
        } else {
            if (approved) current.request.actionReview?.attest { reviewLive(shownAt) }
            current.decision.complete(approved)
        }
    }

    fun cancel(owner: Any) = cancelMatching("owner cancelled") { it.owner == owner }

    fun cancelSession(sessionId: String?) = cancelMatching("session stopped") { it.request.sessionId == sessionId }

    private fun cancelMatching(reason: String, matches: (Pending) -> Boolean) {
        val removed = synchronized(lock) {
            val matching = queue.filter(matches)
            if (matching.isEmpty()) return
            queue.removeAll(matches)
            displayHead()
            matching
        }
        removed.forEach {
            publishLapse(it.request, reason)
            it.decision.cancel()
        }
    }

    fun cancel() = cancelMatching("approval queue cleared") { true }

    private fun reviewLive(displayedAt: Long) = elapsedNanos() - displayedAt < APPROVAL_NS

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
        const val APPROVAL_NS = 5 * 60 * 1_000L * NANOS_PER_MILLI
    }
}
