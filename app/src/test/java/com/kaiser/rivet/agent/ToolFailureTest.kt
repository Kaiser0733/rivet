package com.kaiser.rivet.agent

import com.kaiser.rivet.agent.AgentToolExecutorTest.FakeWorkspace
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolFailureTest {
    @Test fun invalidArgumentsNameTheCalledToolsRequiredFieldsAndTypes() = runTest {
        val executor = AgentToolExecutor(FakeWorkspace(), readProjectImage = {
            error("An invalid path argument must never reach the file reader.")
        })
        val calls = listOf(
            AgentToolCall("image", "read_image", """{"path":17}"""),
            AgentToolCall("search", "search_files", "{}"),
        )
        var requests = 0
        val run = AgentLoop(
            requestModel = { _, _, _ ->
                if (++requests == 1) AgentResponse(toolCalls = calls) else AgentResponse(text = "Done")
            },
            prepareTool = executor::prepare, requestApproval = { false },
        ).run(listOf(AgentMessage.user("Read the project")), AgentToolExecutor.definitions)
        val results = run.messages.flatMap { it.toolResults }
        assertEquals(2, results.size)
        assertTrue(results.all { it.error && it.content.contains("invalid_arguments") })
        assertTrue(results[0].content.contains("Required arguments: path (string)."))
        assertTrue(results[1].content.contains("Required arguments: query (string)."))
    }

    @Test fun theFourthFailureIsBlockedBeforeExecutionAndOtherToolsStillRun() = runTest {
        val executed = mutableListOf<String>()
        var requests = 0
        val run = AgentLoop(
            requestModel = { _, _, _ ->
                when (++requests) {
                    in 1..3 -> AgentResponse(toolCalls = listOf(
                        AgentToolCall("read-$requests", "read_image", """{"path":"file-$requests.png"}"""),
                    ))
                    4 -> AgentResponse(toolCalls = listOf(
                        AgentToolCall("blocked", "read_image", """{"path":"another.png"}"""),
                        AgentToolCall("fallback", "read_file", """{"path":"README.md"}"""),
                    ))
                    5 -> AgentResponse(toolCalls = listOf(AgentToolCall("blocked-again", "read_image", "{}")))
                    else -> AgentResponse(text = "Continued")
                }
            },
            prepareTool = { call ->
                PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) {
                    executed += call.id
                    if (call.name == "read_image") {
                        AgentToolResult(call.id, call.name, """{"error":"invalid_arguments"}""", error = true)
                    } else AgentToolResult(call.id, call.name, """{"content":"README"}""")
                }
            },
            requestApproval = { false },
        ).run(listOf(AgentMessage.user("View an image")), AgentToolExecutor.definitions)
        assertEquals(listOf("read-1", "read-2", "read-3", "fallback"), executed)
        assertEquals(AgentStopReason.Completed, run.stopReason)
        val results = run.messages.flatMap { it.toolResults }
        assertTrue(results.take(3).all { it.error })
        val blocked = results.filter { it.callId.startsWith("blocked") }
        assertEquals(2, blocked.size)
        assertTrue(blocked.all { !it.error && it.content.contains("Continue without this call.") })
        assertFalse(results.single { it.callId == "fallback" }.error)
    }
}
