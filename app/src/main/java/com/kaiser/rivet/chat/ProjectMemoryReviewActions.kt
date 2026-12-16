package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.ActionDispatch
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.agent.MemoryFormat
import com.kaiser.rivet.agent.ProjectStateFiles
import com.kaiser.rivet.agent.requireCurrentAction
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.MemoryReviewStatus
import com.kaiser.rivet.storage.ProjectMemoryReview
import com.kaiser.rivet.workspace.WorkspaceFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class MemoryReviewDecision { Apply, Refresh, Discard }

/** Explicit UI action on an immutable draft. It cannot acquire or recreate a project grant. */
internal object ProjectMemoryReviewActions {
    val writes = Mutex()

    suspend fun decide(
        store: CodingSessions,
        session: String,
        row: ProjectMemoryReview,
        decision: MemoryReviewDecision,
        files: ProjectStateFiles?,
        current: suspend () -> Boolean,
        publish: (com.kaiser.rivet.agent.AgentMessage, String?) -> Unit,
    ) = writes.withLock {
        if (store.pendingMemoryReviews(session).firstOrNull() != row) return@withLock
        var expected = row
        fun history(result: String) = InternalContext.commandReply(
            "Project memory", result, workspace = row.project)
        suspend fun fail(reason: String) {
            store.changeMemoryReview(session, expected, expected.copy(
                status = MemoryReviewStatus.Failed, reason = reason))
        }
        if (decision == MemoryReviewDecision.Discard) {
            val event = history("Discarded: ${row.fact}")
            if (store.changeMemoryReview(session, row, null, history = event)) publish(event, null)
            return@withLock
        }
        if (files == null || !current()) {
            fail("The original project access changed. Nothing was written.")
            return@withLock
        }
        val boundary = ActionDispatch { if (current()) null else "workspace_changed" }
        try {
            val snapshot = files.memorySnapshot()
            if (!current()) {
                fail("The original project access changed. Nothing was written.")
                return@withLock
            }
            val existing = snapshot?.text.orEmpty()
            // A crash after SAF finished but before the SQLite receipt is possible.
            // Presence is observable, provenance isn't: do not send another write.
            if (row.fact in MemoryFormat.facts(existing)) {
                val event = history("Already in project memory: ${row.fact}")
                if (store.changeMemoryReview(session, row, null, history = event)) publish(event, existing)
                return@withLock
            }
            if (decision == MemoryReviewDecision.Refresh) {
                store.changeMemoryReview(session, row, row.copy(
                    revision = snapshot?.sha256, status = MemoryReviewStatus.Waiting, reason = null))
                return@withLock
            }
            if (snapshot?.sha256 != row.revision) {
                fail(NOTEBOOK_CHANGED)
                return@withLock
            }
            val attempting = row.copy(status = MemoryReviewStatus.Attempting, reason = null)
            if (!store.changeMemoryReview(session, row, attempting)) return@withLock
            expected = attempting
            val result = withContext(boundary) {
                requireCurrentAction()
                files.appendMemory(listOf(row.fact), expected = row.revision)
            }
            if (result is MemoryFormat.Append.Saved) {
                val event = history("Saved: ${row.fact}")
                val revision = InternalContext.digest(result.markdown)
                if (store.changeMemoryReview(session, expected, null, event, revision, applied = true)) {
                    publish(event, result.markdown)
                }
            } else fail("Rivet couldn't write to the project notebook.")
        } catch (e: CancellationException) {
            // The persisted Attempting row is reconciled on the next explicit tap.
            throw e
        } catch (e: WorkspaceFailure) {
            fail(if (e.reason == WorkspaceFailure.Reason.CONFLICT) NOTEBOOK_CHANGED
                else "Rivet couldn't read or write the project notebook.")
        } catch (_: Exception) {
            fail("Rivet couldn't verify that this note was saved.")
        } finally {
            boundary.close()
        }
    }

    const val NOTEBOOK_CHANGED = "The notebook changed. Review again before saving."
}
