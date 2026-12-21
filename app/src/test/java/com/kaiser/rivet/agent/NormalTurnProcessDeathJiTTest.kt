package com.kaiser.rivet.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NormalTurnProcessDeathJiTTest {
    @get:Rule val temp = TemporaryFolder()
    private val call = AgentToolCall("write-1", "write_file", """{"path":"note.txt","content":"one"}""")
    private fun prompt() = AgentMessage.user("Write the note").copy(composerTurnId = "normal-turn-1")

    private fun receiptsJournal() = RunJournal(DirectoryRunStorage(temp.newFolder("journal")))
    private val anchor = InternalContext.digest("turn:normal-turn-1")

    @Test fun processDeathAfterAStartedMutationDoesNotRepeatItOnResume() = runBlocking {
        val journal = receiptsJournal()
        val receipts = ScopedActionReceipts.openCoordinator(journal, "chat", anchor, resuming = false)
        receipts.persistBoundary()
        val persisted = mutableListOf(prompt())
        var effects = 0
        val started = CompletableDeferred<Unit>()
        val first = AgentLoop(
            requestModel = { _, _, _ -> AgentResponse(toolCalls = listOf(call)) },
            prepareTool = { requested ->
                PreparedAgentTool(requested, null, effect = AgentToolEffect.WorkspaceMutation,
                    replay = ActionReplay.SingleAttempt) {
                    effects++
                    started.complete(Unit)
                    awaitCancellation()
                }
            },
            requestApproval = { true },
            journalTool = { key, receipt -> receipts.write(key, receipt) },
        )
        val job = launch(Dispatchers.Default) {
            first.run(persisted.toList(), emptyList(), onMessage = { persisted += it },
                currentAutonomyMode = { AutonomyMode.Yolo })
        }
        withTimeout(5_000) { started.await() }
        // Freeze before the crash cleanup can append a tool result.
        val frozen = persisted.toList()
        job.cancelAndJoin()
        assertEquals(1, effects)

        val reopened = ScopedActionReceipts.openCoordinator(journal, "chat", anchor, resuming = true)
        assertTrue(reopened.attempts.values.any { it.failed == null })
        var requests = 0
        val replay = AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = listOf(call.copy(id = "retry-id")))
                else AgentResponse("Finished.")
            },
            prepareTool = { error("A started mutation must not be prepared again") },
            requestApproval = { error("A replay needs no approval") },
            resumeReceipts = reopened.attempts,
        ).run(frozen, emptyList(), currentAutonomyMode = { AutonomyMode.Yolo })
        assertEquals(AgentStopReason.Completed, replay.stopReason)
        assertEquals(1, effects)
        assertTrue(replay.messages.flatMap { it.toolResults }.any { "outcome_unknown" in it.content })
    }

    @Test fun processDeathAfterACompletedMutationReportsAlreadyDoneOnResume() = runBlocking {
        val journal = receiptsJournal()
        val receipts = ScopedActionReceipts.openCoordinator(journal, "chat", anchor, resuming = false)
        receipts.persistBoundary()
        val persisted = mutableListOf(prompt())
        var effects = 0
        val secondRequest = CompletableDeferred<Unit>()
        var requests = 0
        val first = AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = listOf(call))
                else { secondRequest.complete(Unit); awaitCancellation() }
            },
            prepareTool = { requested ->
                PreparedAgentTool(requested, null, effect = AgentToolEffect.WorkspaceMutation,
                    replay = ActionReplay.SingleAttempt) {
                    effects++
                    AgentToolResult(requested.id, requested.name, """{"written":true}""")
                }
            },
            requestApproval = { true },
            journalTool = { key, receipt -> receipts.write(key, receipt) },
        )
        val job = launch(Dispatchers.Default) {
            first.run(persisted.toList(), emptyList(), onMessage = { persisted += it },
                currentAutonomyMode = { AutonomyMode.Yolo })
        }
        withTimeout(5_000) { secondRequest.await() }
        val frozen = persisted.toList()
        job.cancelAndJoin()
        assertEquals(1, effects)
        assertTrue(frozen.last().toolResults.any { !it.error })

        val reopened = ScopedActionReceipts.openCoordinator(journal, "chat", anchor, resuming = true)
        assertTrue(reopened.attempts.values.any { it.failed == false })
        var replayRequests = 0
        val replay = AgentLoop(
            requestModel = { _, _, _ ->
                if (replayRequests++ == 0) AgentResponse(toolCalls = listOf(call.copy(id = "retry-id")))
                else AgentResponse("Finished.")
            },
            prepareTool = { error("A completed mutation must not be prepared again") },
            requestApproval = { error("A replay needs no approval") },
            resumeReceipts = reopened.attempts,
        ).run(frozen, emptyList(), currentAutonomyMode = { AutonomyMode.Yolo })
        assertEquals(AgentStopReason.Completed, replay.stopReason)
        assertEquals(1, effects)
        val result = replay.messages.flatMap { it.toolResults }.single { it.callId == "retry-id" }
        assertEquals("Already done · write_file", result.summary)
        assertTrue(result.content, "already_done" in result.content)
    }
}
