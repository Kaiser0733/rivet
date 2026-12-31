package com.kaiser.rivet.agent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolBatchContinuationJiTTest {
    @Test fun parallelToolCallsShareOneContinuationRequest() = runBlocking {
        val calls = listOf("a", "b", "c").map { id ->
            AgentToolCall(id, "read_file", "{\"path\":\"$id.txt\"}")
        }
        val requests = mutableListOf<List<AgentMessage>>()
        var executions = 0
        val loop = AgentLoop(
            requestModel = { messages, _, _ ->
                requests += messages
                if (requests.size == 1) AgentResponse(text = "Reading.", toolCalls = calls)
                else AgentResponse(text = "Done.")
            },
            prepareTool = { call -> PreparedAgentTool(call, null) {
                executions++
                AgentToolResult(call.id, call.name, """{"text":"${call.id}"}""")
            } },
            requestApproval = { error("No approval required") },
        )
        val result = loop.run(listOf(AgentMessage.user("Read three files")), emptyList())
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(3, executions)
        assertEquals("three tool results must not become three model requests", 2, requests.size)
        val continuation = requests[1].last()
        assertEquals(AgentRole.Tool, continuation.role)
        assertEquals(listOf("a", "b", "c"), continuation.toolResults.map { it.callId })
        assertTrue(requests[1].count { it.role == AgentRole.Tool } == 1)
    }
}
