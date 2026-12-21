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

    @Test fun theFourthIdenticalFailureIsBlockedWithErrorAndOtherCallsStillRun() = runTest {
        val executed = mutableListOf<String>()
        var requests = 0
        val bad = AgentToolCall("read-1", "read_image", """{"path":"file-1.png"}""")
        val run = AgentLoop(
            requestModel = { _, _, _ ->
                when (++requests) {
                    in 1..3 -> AgentResponse(toolCalls = listOf(bad.copy(id = "read-$requests")))
                    4 -> AgentResponse(toolCalls = listOf(
                        bad.copy(id = "blocked"),
                        AgentToolCall("other", "list_directory", """{"path":"src"}"""),
                        AgentToolCall("fallback", "read_file", """{"path":"README.md"}"""),
                    ))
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
        assertEquals(listOf("read-1", "read-2", "read-3", "other", "fallback"), executed)
        assertEquals(AgentStopReason.Completed, run.stopReason)
        val results = run.messages.flatMap { it.toolResults }
        assertTrue(results.take(3).all { it.error })
        val blocked = results.single { it.callId == "blocked" }
        assertTrue(blocked.content, blocked.error && "repeated_call_blocked" in blocked.content &&
            "stopped after three" in blocked.content)
        assertFalse(results.single { it.callId == "other" }.error)
        assertFalse(results.single { it.callId == "fallback" }.error)
    }
}
