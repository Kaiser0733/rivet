package com.kaiser.rivet.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// A snapshot may stream thousands of SAF documents before it can publish Undo.
internal const val CHECKPOINT_TIMEOUT_MS = 120_000L

internal class ProjectDeadlineExceeded : Exception("Project operation timed out")

internal suspend fun <T> projectDeadline(millis: Long, work: suspend () -> T): T {
    val io = CoroutineScope(currentCoroutineContext().minusKey(Job) + Dispatchers.IO)
    val task = io.async { work() }
    try {
        val completed = withContext(Dispatchers.Default) {
            withTimeoutOrNull(millis) { Result.success(task.await()) }
        } ?: throw ProjectDeadlineExceeded()
        return completed.getOrThrow()
    } finally {
        // SAF can block while handling cancellation too; wait briefly for the
        // cancelled work's own cleanup so child processes and the project lock are
        // released before returning, without hanging on an uncooperative caller.
        task.cancel()
        withContext(NonCancellable) { withTimeoutOrNull(2_000) { task.join() } }
    }
}

internal suspend fun <T> checkpointDeadline(millis: Long, work: suspend () -> T): T =
    (withTimeoutOrNull(millis) { Result.success(work()) } ?: throw ProjectDeadlineExceeded()).getOrThrow()
