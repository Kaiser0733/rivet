package com.kaiser.rivet.agent

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class MemoryConsentJiTTest {
    @Test fun yoloCanAuthorizeThePreparedRememberTool() = runTest {
        val tool = executor().prepare(remember())
        // Same fixture and API on the parent: this used to return AskUser.
        assertEquals(ApprovalDecision.AutoAuthorize, ApprovalPolicy.decide(AutonomyMode.Yolo, tool))
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.Ask, tool))
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.BasicYolo, tool))
    }

    @Test fun yoloSavesBeforeReturningToTheModelAndProducesNoReview() = runTest {
        val facts = mutableListOf<String>()
        var requests = 0
        val result = AgentLoop(
            requestModel = { history, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = listOf(remember()))
                else {
                    assertEquals(listOf("Two spaces"), facts)
                    assertEquals("Project memory saved", history.flatMap { it.toolResults }.single().summary)
                    AgentResponse(text = "Done.")
                }
            },
            prepareTool = executor { facts += it; MemoryFormat.Append.Saved("", 1, false) }::prepare,
            requestApproval = { error("There must be no generic review") },
            queueMemoryReview = { _, _ -> error("There must be no memory draft") },
        ).run(listOf(AgentMessage.user("Remember that")), AgentToolExecutor.definitions,
            currentAutonomyMode = { AutonomyMode.Yolo })
        assertEquals(1, result.mutationsCompleted)
        assertTrue(result.messages.any { it.internalContext?.content == "Project memory\nSaved." })
        assertTrue(modelMessages(result.messages).none { "Project memory\nSaved." in it.text })
    }

    @Test fun readingMemoryDoesNotAsk() = runTest {
        val tool = executor().prepare(AgentToolCall("read", "read_file", """{"path":".rivet/memory.md"}"""))
        assertFalse(tool.execute().error)
        AutonomyMode.entries.forEach {
            assertEquals(ApprovalDecision.AutoAuthorize, ApprovalPolicy.decide(it, tool))
        }
    }

    private fun executor(write: suspend (String) -> MemoryFormat.Append = { error("Unexpected write") }) =
        AgentToolExecutor(AgentToolExecutorTest.FakeWorkspace(text = "# Project memory\n"),
            rememberMemory = write)

    private fun remember() = AgentToolCall("memo", "remember", """{"fact":"Two spaces"}""")
}
