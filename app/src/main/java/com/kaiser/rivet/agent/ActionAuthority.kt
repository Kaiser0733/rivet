package com.kaiser.rivet.agent

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import java.util.concurrent.atomic.AtomicBoolean

/** Native run-generation and target checks. Nothing in this object is serialized to the model. */
class ActionAuthority internal constructor(
    private val ownerIsLive: () -> Boolean,
    private val scopeIsLive: suspend () -> Boolean,
    // An older imported run can be viewed/resumed without authorizing uncertain effects.
    internal val canDispatchEffects: Boolean = true,
    // A worker can explain its narrower scope without exposing or preparing a forbidden tool.
    internal val unavailableToolCode: (String) -> String = { "unknown_tool" },
) {
    internal suspend fun isLive(): Boolean = ownerIsLive() && scopeIsLive() && ownerIsLive()
}

/** A replay decision is independent of checkpoint and human-approval policy. */
enum class ActionReplay { ReadOnly, SingleAttempt }

/** Created by the loop; only the native review queue can attest that it was granted. */
class ActionReview internal constructor() {
    @Volatile private var stillValid: (() -> Boolean)? = null
    internal fun attest(check: () -> Boolean) { stillValid = check }
    internal fun active() = stillValid?.invoke() == true
}

internal class ActionNoLongerAuthorized(val code: String) : Exception(code)

/**
 * This proof is for one immutable prepared operation, not a blanket run token. Keep it
 * through a dispatcher hop, but invalidate it when the tool returns so a late callback
 * can't acquire a new action. Backends check at their last local hand-off.
 */
internal class ActionDispatch(
    private val invalidReason: suspend () -> String?,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ActionDispatch>

    private val open = AtomicBoolean(true)
    private val dispatched = AtomicBoolean(false)
    val mayHaveActed: Boolean get() = dispatched.get()

    fun markDispatch() { dispatched.set(true) }

    suspend fun refusal(): String? = if (!open.get()) "action_revoked" else {
        invalidReason() ?: if (!open.get()) "action_revoked" else null
    }

    fun close() { open.set(false) }
}

/** User-driven entry points do not carry an agent dispatch element and retain their own native gates. */
internal suspend fun requireCurrentAction() {
    val context = currentCoroutineContext()
    context.ensureActive()
    context[ActionDispatch]?.refusal()?.let { throw ActionNoLongerAuthorized(it) }
    context.ensureActive()
}

internal suspend fun actionIsCurrent(): Boolean = try {
    requireCurrentAction()
    true
} catch (_: ActionNoLongerAuthorized) {
    false
}

/** Preserve only the proof when starting an existing process-lifetime coroutine, never the caller Job. */
internal suspend fun actionDispatchContext(): CoroutineContext =
    currentCoroutineContext()[ActionDispatch] ?: EmptyCoroutineContext

internal suspend fun markActionDispatched() {
    currentCoroutineContext()[ActionDispatch]?.markDispatch()
}

internal suspend fun actionMayHaveActed(): Boolean =
    currentCoroutineContext()[ActionDispatch]?.mayHaveActed == true
