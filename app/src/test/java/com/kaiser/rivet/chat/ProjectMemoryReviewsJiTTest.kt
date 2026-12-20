package com.kaiser.rivet.chat

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentToolExecutor
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.MemoryFormat
import com.kaiser.rivet.agent.ProjectStateFiles
import com.kaiser.rivet.agent.SafAgentWorkspace
import com.kaiser.rivet.agent.modelMessages
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.MemoryReviewStatus
import com.kaiser.rivet.storage.ProjectMemoryReview
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.TestDocumentsProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class ProjectMemoryReviewsJiTTest {
    private val app = RuntimeEnvironment.getApplication()
    private val tree = DocumentsContract.buildTreeDocumentUri("com.kaiser.rivet.testdocs", "root")
    private val project = tree.toString()
    private lateinit var store: CodingSessions
    private lateinit var files: ProjectStateFiles
    private lateinit var workspace: SafWorkspace
    private lateinit var session: String

    @Before fun setup() = runBlocking {
        File(app.filesDir, "project-state").deleteRecursively()
        val info = ProviderInfo().apply {
            authority = tree.authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }
        Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(info)
        val resolver = app.contentResolver
        resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        workspace = SafWorkspace(resolver, tree, app)
        files = ProjectStateFiles(workspace)
        store = CodingSessions(app)
        session = checkNotNull(store.create(project).id)
    }

    private suspend fun draft(id: String, fact: String, how: MemoryReviewStatus = MemoryReviewStatus.Waiting) =
        ProjectMemoryReview(id, project, "Fixture", 1, checkNotNull(store.memoryBinding(session, project)),
            files.memorySnapshot()?.sha256, fact, how)

    private suspend fun decide(row: ProjectMemoryReview, decision: MemoryReviewDecision,
                               current: Boolean = true) {
        ProjectMemoryReviewActions.decide(store, session, row, decision, files,
            current = { current && store.memoryBinding(session, project) == row.binding },
            publish = { _, _ -> })
    }

    @Test fun completedTurnQueuesWithoutWaitingAndReopensHoursLater() = runBlocking {
        val facts = listOf("Use blue", "Use two spaces")
        var requests = 0
        val executor = AgentToolExecutor(SafAgentWorkspace(workspace),
            rememberMemory = { error("Ask cannot write before review") })
        val run = AgentLoop(
            requestModel = { _, _, _ ->
                val request = requests++
                if (request == 0) AgentResponse(toolCalls = facts.mapIndexed { i, fact ->
                    AgentToolCall("remember-$i", "remember", """{"fact":"$fact"}""")
                }) else AgentResponse(text = "Awaiting review.")
            },
            prepareTool = executor::prepare,
            requestApproval = { error("This cannot use the timer") },
            queueMemoryReview = { call, fact ->
                check(store.queueMemoryReview(session, draft(call.id, fact)))
                AgentToolResult(call.id, call.name, """{"status":"waiting_for_review"}""")
            },
        ).run(listOf(AgentMessage.user("Remember these two facts")), AgentToolExecutor.definitions)
        assertEquals(2, requests)
        assertEquals(0, run.mutationsCompleted)
        assertEquals("", files.loadMemory())

        ShadowSystemClock.advanceBy(Duration.ofHours(6))
        store = CodingSessions(app)
        val rows = store.pendingMemoryReviews(session)
        assertEquals(facts, rows.map { it.fact })
        assertEquals(2, rows.size)
        // Repeated UI delivery of the first action must not act on the next row.
        decide(rows.first(), MemoryReviewDecision.Discard)
        decide(rows.first(), MemoryReviewDecision.Apply)
        assertEquals("", files.loadMemory())
        val remaining = store.pendingMemoryReviews(session).single()
        assertEquals(facts.last(), remaining.fact)
        decide(remaining, MemoryReviewDecision.Apply)
        assertEquals(listOf(facts.last()), MemoryFormat.facts(files.loadMemory()))
        assertTrue(store.pendingMemoryReviews(session).isEmpty())
        val history = store.transcriptBefore(session).messages
        assertTrue(history.any { "Discarded" in it.internalContext?.content.orEmpty() })
        assertTrue(history.any { "Saved" in it.internalContext?.content.orEmpty() })
        assertTrue(modelMessages(store.load(session).messages).none { "Discarded" in it.text || "Saved:" in it.text })
    }

    @Test fun appliesSecondQueuedNoteAgainstOurOwnFirstWrite() = runBlocking {
        val first = draft("first", "Use red")
        val second = draft("second", "Use two spaces")
        assertTrue(store.queueMemoryReview(session, first))
        assertTrue(store.queueMemoryReview(session, second))
        assertTrue(store.queueMemoryReview(session, second.copy(id = "resend")))
        assertEquals(2, store.pendingMemoryReviews(session).size)
        decide(first, MemoryReviewDecision.Apply)
        decide(store.pendingMemoryReviews(session).single(), MemoryReviewDecision.Apply)
        assertTrue(store.pendingMemoryReviews(session).isEmpty())
        assertEquals(listOf(first.fact, second.fact), MemoryFormat.facts(files.loadMemory()))
    }

    @Test fun changedNotebookNeverClobbersAndRequiresFreshReview() = runBlocking {
        val initial = "# Project memory\n\nDo not discard this explanation.\n- Old note\n"
        files.saveMemory(initial)
        val row = draft("update", "Another note")
        assertTrue(store.queueMemoryReview(session, row))
        val new = initial + "- External edit\n"
        files.saveMemory(new)
        decide(row, MemoryReviewDecision.Apply)
        val failed = store.pendingMemoryReviews(session).single()
        assertEquals(MemoryReviewStatus.Failed, failed.status)
        assertEquals(ProjectMemoryReviewActions.NOTEBOOK_CHANGED, failed.reason)
        assertEquals(new, files.loadMemory())
        decide(failed, MemoryReviewDecision.Refresh)
        assertEquals(new, files.loadMemory())
        val refreshed = store.pendingMemoryReviews(session).single()
        decide(refreshed, MemoryReviewDecision.Apply)
        assertEquals(new + "- Another note\n", files.loadMemory())
    }

    @Test fun movedBackAndMissingGrantDoNotReauthorizeAnOldDraft() = runBlocking {
        val row = draft("held", "Keep this pending")
        assertTrue(store.queueMemoryReview(session, row))
        decide(row, MemoryReviewDecision.Apply, current = false)
        store.setWorkspace(session, "content://other/tree/other")
        store.setWorkspace(session, project)
        val retry = store.pendingMemoryReviews(session).single()
        assertNotEquals(row.binding, store.memoryBinding(session, project))
        decide(retry, MemoryReviewDecision.Apply, current = true)
        assertEquals("", files.loadMemory())
        assertEquals(MemoryReviewStatus.Failed, store.pendingMemoryReviews(session).single().status)
    }

    @Test fun interruptedCommitReconcilesPresentFactWithoutReplaying() = runBlocking {
        val row = draft("uncertain", "Use blue", how = MemoryReviewStatus.Attempting)
        assertTrue(store.queueMemoryReview(session, row))
        val already = "# Project memory\n\n- Use blue\nUnrelated user line.\n"
        files.saveMemory(already)
        decide(row, MemoryReviewDecision.Apply)
        assertEquals(already, files.loadMemory())
        assertTrue(store.pendingMemoryReviews(session).isEmpty())
    }
}
