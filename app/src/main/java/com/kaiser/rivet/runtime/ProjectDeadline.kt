package com.kaiser.rivet.runtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// A snapshot may stream thousands of SAF documents before it can publish Undo.
internal const val CHECKPOINT_TIMEOUT_MS = 120_000L

internal class ProjectDeadlineExceeded : Exception("Project operation timed out")

internal suspend fun <T> projectDeadline(millis: Long, work: suspend () -> T): T = coroutineScope {
    val task = async(Dispatchers.IO) { work() }
    try {
        val completed = withContext(Dispatchers.Default) {
            withTimeoutOrNull(millis) { Result.success(task.await()) }
        } ?: throw ProjectDeadlineExceeded()
        completed.getOrThrow()
    } finally {
        // SAF can block while handling cancellation too; wait for the cancelled
        // work's own cleanup before returning so child processes are actually gone
        // and the project lock is released.
        task.cancel()
        withContext(NonCancellable) { withTimeoutOrNull(3_000) { task.join() } }
    }
}

internal suspend fun <T> checkpointDeadline(millis: Long, work: suspend () -> T): T =
    (withTimeoutOrNull(millis) { Result.success(work()) } ?: throw ProjectDeadlineExceeded()).getOrThrow()
