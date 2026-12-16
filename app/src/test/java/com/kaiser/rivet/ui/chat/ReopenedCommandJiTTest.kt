package com.kaiser.rivet.ui.chat

import com.kaiser.rivet.agent.ActivityOutcome
import com.kaiser.rivet.agent.AgentActivityProjection
import com.kaiser.rivet.agent.AgentApprovalGate
import com.kaiser.rivet.agent.AgentApprovalRequest
import com.kaiser.rivet.agent.AgentConversationItem
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.PreparedAgentTool
import com.kaiser.rivet.storage.AgentSessionCodec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ReopenedCommandJiTTest {
    private val command = AgentToolCall("cmd", "run_command", """{"command":"python --version"}""")

    private fun reopen(rows: List<AgentMessage>, expected: ActivityOutcome): String {
        val reopened = AgentSessionCodec.decode(AgentSessionCodec.encode(rows).value)
        val operations = AgentActivityProjection.conversation(reopened)
            .filterIsInstance<AgentConversationItem.Activity>().single().group.operations
        assertEquals(expected, operations.single().outcome)
        return processGroupSummary(operations, closed = true).title()
    }

    @Test fun expiredReviewDoesNotBecomeRanCommandsWhenTheTranscriptIsFolded() = runTest {
        val gate = AgentApprovalGate(elapsedNanos = { testScheduler.currentTime * 1_000_000L })
        var dispatches = 0
        var requests = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = listOf(command))
                else AgentResponse(text = "Want me to try again?")
            },
            prepareTool = { call ->
                PreparedAgentTool(call, AgentApprovalRequest(call, "Run", "Check Python")) {
                    dispatches++
                    AgentToolResult(call.id, call.name, """{"exit_code":0}""")
                }
            },
            requestApproval = { gate.await(it) },
        ).run(listOf(AgentMessage.user("Check Python")), emptyList())
        assertEquals(0, dispatches)
        assertTrue(testScheduler.currentTime >= 300_000L)
        assertTrue(result.messages.flatMap { it.toolResults }.single().content.contains("approval_expired"))
        assertEquals("Approval expired · command not run", reopen(result.messages, ActivityOutcome.Blocked))
    }

    private fun receipt(json: String, expected: ActivityOutcome): String = reopen(listOf(
        AgentMessage.assistant("", listOf(command)),
        AgentMessage.tools(listOf(AgentToolResult(command.id, command.name, json))),
    ), expected)

    @Test fun anUncertainReceiptDoesNotClaimExecution() {
        assertEquals("Command outcome unknown", receipt("""{"error":"outcome_unknown"}""", ActivityOutcome.Unknown))
    }

    @Test fun aReceiptMissingAnyEvidenceOfExecutionDoesNotMeanSuccess() {
        assertEquals("Command outcome unknown", receipt("{}", ActivityOutcome.Unknown))
    }

    @Test fun anUnansweredCallDoesNotClaimExecution() {
        assertEquals("Command outcome unknown", reopen(
            listOf(AgentMessage.assistant("", listOf(command))), ActivityOutcome.Unknown))
    }

    @Test fun aRejectedCommandIsNotReportedAsRun() {
        assertEquals("Command denied", receipt("""{"error":"denied"}""", ActivityOutcome.Denied))
    }

    @Test fun aSuccessfulCommandStillReadsAsRun() {
        assertEquals("Ran commands", receipt("""{"exit_code":0}""", ActivityOutcome.Completed))
    }
}
