package com.kaiser.rivet.agent

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ActionBoundaryJiTTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun expiredApprovalCannotStartTheAction() = runTest {
        val gate = AgentApprovalGate()
        val request = AgentApprovalRequest(AgentToolCall("draft", "write_file", "{}"), "Edit", "Fixture")
        val waiting = async { runCatching { gate.await(request) } }
        yield()
        val token = requireNotNull(gate.pending.value).approvalToken
        delay(300_001)

        assertFalse("A five-minute-old native review is no longer executable", gate.grant(token))
        assertEquals("approval_expired", (waiting.await().exceptionOrNull() as ApprovalUnavailable).code)
        assertNull(gate.pending.value)
    }

    @Test fun grantWithdrawnDuringReceiptWaitDoesNotDispatch() = runTest {
        for (mode in AutonomyMode.entries) {
            val call = AgentToolCall("edit", "write_file", """{"path":"fixture.txt","content":"ok"}""")
            var current = true
            var requests = 0
            var writes = 0
            val loop = AgentLoop(
                requestModel = { _, _, _ -> if (requests++ == 0) AgentResponse(toolCalls = listOf(call))
                    else AgentResponse(text = "Done") },
                prepareTool = { requested ->
                    PreparedAgentTool(requested, AgentApprovalRequest(requested, "Edit", "Fixture"),
                        basicAutonomyRisk = BasicAutonomyRisk.Routine) {
                        writes++
                        AgentToolResult(requested.id, requested.name, "{}")
                    }
                },
                requestApproval = { true },
                workspaceIsCurrent = { current },
                journalTool = { _, receipt -> if (receipt.failed == null) current = false },
            )
            val result = loop.run(listOf(AgentMessage.user("Edit the fixture")), emptyList(),
                currentAutonomyMode = { mode })
            assertEquals("Nothing reached the workspace in $mode", 0, writes)
            assertEquals(AgentStopReason.WorkspaceChanged, result.stopReason)
        }
    }

    @Test fun reviewedMemoryBatchDoesNotWriteAfterGrantWithdrawal() = runTest {
        val call = AgentToolCall("memo", "remember", """{"fact":"Fixture fact"}""")
        var current = true
        var requests = 0
        var writes = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ -> if (requests++ == 0) AgentResponse(toolCalls = listOf(call))
                else AgentResponse(text = "Proposed") },
            prepareTool = { requested ->
                PreparedAgentTool(requested, AgentApprovalRequest(requested, "Update memory", "Fixture fact"),
                    effect = AgentToolEffect.WorkspaceMutation, memoryFact = "Fixture fact") {
                    error("Deferred memory must use the reviewed batch")
                }
            },
            requestApproval = { true },
            workspaceIsCurrent = { current },
            journalTool = { _, receipt -> if (receipt.failed == null) current = false },
            writeMemoryBatch = { requested, _ ->
                writes++
                AgentToolResult(requested.id, requested.name, "{}")
            },
        )
        val result = loop.run(listOf(AgentMessage.user("Remember one harmless fact")), emptyList())
        assertEquals("A pending review is not a durable write permission", 0, writes)
        assertEquals(AgentStopReason.WorkspaceChanged, result.stopReason)
    }

    @Test fun legacyProjectReceiptCannotReplacePrivateReceipt() = runTest {
        val privateStorage = DirectoryRunStorage(temp.newFolder("private"))
        val projectStorage = DirectoryRunStorage(temp.newFolder("project"))
        val original = RunMachine.begin("run", "fixture", "Edit", now = 1, sessionId = "chat")
            .copy(toolReceipts = mapOf("fingerprint" to RunToolReceipt("write_file")))
        RunJournal(privateStorage).save(original)
        RunJournal(projectStorage).save(original.copy(updatedAt = 99,
            toolReceipts = mapOf("fingerprint" to RunToolReceipt("write_file", failed = false))))

        val reopened = requireNotNull(RunJournal(privateStorage, projectStorage).load("run"))
        assertEquals("An untrusted mirror cannot settle an app-private unknown", original, reopened)
    }

    @Test fun lateRefusalAfterNativeHandoffLeavesOutcomeUnknown() = runTest {
        val call = AgentToolCall("first", "write_file", """{"path":"fixture","content":"ok"}""")
        var active = true
        var writes = 0
        var requests = 0
        val receipts = mutableMapOf<String, RunToolReceipt>()
        val first = AgentLoop(
            requestModel = { _, _, _ -> if (requests++ == 0) AgentResponse(toolCalls = listOf(call))
                else AgentResponse(text = "Done") },
            prepareTool = { req -> PreparedAgentTool(req, null) {
                markActionDispatched()
                writes++
                active = false
                requireCurrentAction()
                error("The revoked step must not report success")
            } },
            requestApproval = { error("This fixture runs in YOLO") },
            workspaceIsCurrent = { active },
            journalTool = { key, receipt -> receipts[key] = receipt },
        ).run(listOf(AgentMessage.user("Edit the fixture")), emptyList(), currentAutonomyMode = { AutonomyMode.Yolo })
        assertEquals(1, writes)
        assertTrue(first.messages.flatMap { it.toolResults }.any { "outcome_unknown" in it.content })
        assertFalse(receipts.values.single().notDispatched)
        assertNull(receipts.values.single().failed)

        requests = 0
        val replay = AgentLoop(
            requestModel = { _, _, _ -> if (requests++ == 0) AgentResponse(toolCalls = listOf(call.copy(id = "new")))
                else AgentResponse(text = "Check the fixture") },
            prepareTool = { error("This action may already have happened") },
            requestApproval = { error("A replay cannot be approved") },
            resumeReceipts = receipts.toMap(),
        ).run(listOf(AgentMessage.user("Edit the fixture")), emptyList())
        assertTrue(replay.messages.flatMap { it.toolResults }.any { "outcome_unknown" in it.content })
    }

    @Test fun uncertainDispatchedActionIsNotCancelledOrFailed() {
        val calls = listOf("cancelled", "interrupted", "outcome_unknown").mapIndexed { i, _ ->
            AgentToolCall("edit-$i", "write_file", "{}")
        }
        val results = calls.zip(listOf("cancelled", "interrupted", "outcome_unknown")).map { (call, code) ->
            AgentToolResult(call.id, call.name, """{"error":"$code"}""", error = true)
        }
        val operations = AgentActivityProjection.conversation(listOf(
            AgentMessage.assistant("", toolCalls = calls), AgentMessage.tools(results),
        )).filterIsInstance<AgentConversationItem.Activity>().single().group.operations
        assertEquals(listOf(ActivityOutcome.Cancelled, ActivityOutcome.Unknown, ActivityOutcome.Unknown),
            operations.map { it.outcome })
    }
}
