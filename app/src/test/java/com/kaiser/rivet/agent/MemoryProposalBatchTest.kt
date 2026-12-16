package com.kaiser.rivet.agent

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class MemoryProposalBatchTest {
    @Test fun askAndBasicQueueImmediatelyAndFinishWithoutGenericReview() = runTest {
        for (mode in listOf(AutonomyMode.Ask, AutonomyMode.BasicYolo)) {
            val facts = listOf("Use papaya", "Use two spaces")
            val queued = mutableListOf<String>()
            var requests = 0
            val run = AgentLoop(
                requestModel = { history, _, _ ->
                    val next = requests++
                    assertEquals(facts.take(next), queued)
                    assertEquals(next, history.flatMap { it.toolResults }.size)
                    if (next < facts.size) AgentResponse(toolCalls = listOf(
                        AgentToolCall("remember-$next", "remember", """{"fact":"${facts[next]}"}"""),
                    )) else AgentResponse(text = "Notes awaiting review.")
                },
                prepareTool = { call -> PreparedAgentTool(call, AgentApprovalRequest(call, "Remember", "Fixture"),
                    effect = AgentToolEffect.WorkspaceMutation, memoryFact = facts[requests - 1]) {
                    error("A draft is not a write")
                } },
                requestApproval = { error("Must not use the timed approval gate") },
                queueMemoryReview = { call, fact ->
                    queued.add(fact)
                    AgentToolResult(call.id, call.name, """{"status":"waiting_for_review"}""")
                },
            ).run(listOf(AgentMessage.user("Remember facts")), emptyList(), currentAutonomyMode = { mode })
            assertEquals(facts, queued)
            assertEquals(AgentStopReason.Completed, run.stopReason)
            assertEquals(0, run.mutationsCompleted)
            assertTrue(run.messages.flatMap { it.toolResults }.all { "approval_expired" !in it.content })
        }
    }

    @Test fun aKnownProviderSecretDoesNotGetIntoADraft() = runTest {
        val value = "fixtureKnownSecret"
        val call = AgentToolCall("memory", "remember", """{"fact":"Use $value"}""")
        var requests = 0
        val run = AgentLoop(
            requestModel = { _, _, _ -> if (requests++ == 0) AgentResponse(toolCalls = listOf(call))
                else AgentResponse(text = "Done.") },
            prepareTool = { PreparedAgentTool(call, AgentApprovalRequest(call, "Remember", "Fixture"),
                effect = AgentToolEffect.WorkspaceMutation, memoryFact = "Use $value") { error("No write") } },
            requestApproval = { error("No timed review") },
            queueMemoryReview = { _, _ -> error("Secret must not be queued") },
            secretValues = listOf(value),
        ).run(listOf(AgentMessage.user("Remember a thing")), emptyList())
        assertTrue("secret" in run.messages.flatMap { it.toolResults }.single().content)
    }
}
