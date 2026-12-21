package com.kaiser.rivet.agent

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoDumbingFeedbackJiTTest {
    @Test fun errorsDoNotContradictTheirOwnActionOrHideOpaqueFailures() {
        val network = Json.parseToJsonElement(AgentToolError.content("network_error")).jsonObject
        assertNotNull(network["required_action"])
        assertNull(network["retryable"])
        for (code in listOf("tool_failed", "workspace_error")) {
            val action = Json.parseToJsonElement(AgentToolError.content(code)).jsonObject["required_action"]
            assertNotNull(code, action)
            assertTrue(code, action!!.jsonPrimitive.content.isNotBlank())
        }
        assertNull(AgentToolError.action("browser_foreground_required"))
        assertNull(AgentToolError.action("alarm_review_required"))
    }

    @Test fun invalidArgumentsNamesTheOneOfAlternativesInsteadOfClaimingNoneAreRequired() {
        val tool = AgentToolExecutor.definitions.single { it.name == "run_command" }
        val error = buildJsonObject { put("error", "invalid_arguments") }
        val result = AgentToolResult("call", "run_command", error.toString(), error = true, summary = "Bad args")
        val updated = AgentToolError.withExpectedArguments(result, error, tool)
        val action = Json.parseToJsonElement(updated.content).jsonObject["required_action"]!!.jsonPrimitive.content
        assertTrue(action, "command or output_id" in action)
        assertFalse(action, "No arguments are required." in action)

        val click = AgentToolExecutor.definitions.none { it.name == "browser_click" }
        assertTrue("browser_click is a browser tool, not a workspace tool", click)
        val clickTool = AgentToolDefinition("browser_click", "Click", Json.parseToJsonElement(
            """{"type":"object","properties":{"selector":{"type":"string"},"text":{"type":"string"}}}""").jsonObject)
        val clickResult = AgentToolError.withExpectedArguments(result.copy(name = "browser_click"), error, clickTool)
        assertTrue(clickResult.content, "selector or text" in clickResult.content)
    }

    @Test fun threeFailuresBlockOnlyTheSameCallAndMarkTheRefusalAsAnError() = runTest {
        val failing = AgentToolCall("a", "read_file", """{"path":"a.kt"}""")
        val corrected = AgentToolCall("b", "read_file", """{"path":"b.kt"}""")
        val executed = mutableListOf<String>()
        var requests = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                when (++requests) {
                    in 1..3 -> AgentResponse(toolCalls = listOf(failing.copy(id = "fail-$requests")))
                    4 -> AgentResponse(toolCalls = listOf(corrected, failing.copy(id = "blocked")))
                    else -> AgentResponse(text = "Done")
                }
            },
            prepareTool = { call ->
                PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) {
                    executed += call.id
                    if (call.arguments == failing.arguments) {
                        AgentToolResult(call.id, call.name, """{"error":"invalid_arguments"}""", error = true)
                    } else AgentToolResult(call.id, call.name, """{"content":"b.kt"}""")
                }
            },
            requestApproval = { false },
        ).run(listOf(AgentMessage.user("Read")), emptyList())
        assertEquals(listOf("fail-1", "fail-2", "fail-3", "b"), executed)
        val results = result.messages.flatMap { it.toolResults }
        assertFalse(results.single { it.callId == "b" }.error)
        val blocked = results.single { it.callId == "blocked" }
        assertTrue(blocked.content, blocked.error && "repeated_call_blocked" in blocked.content &&
            "stopped after three" in blocked.content)
        assertEquals("repeated_call_blocked",
            Json.parseToJsonElement(blocked.content).jsonObject["error"]!!.jsonPrimitive.content)
    }

    @Test fun resumedAlreadyDoneReceiptKeepsTheOriginalResultBody() = runTest {
        val oldCall = AgentToolCall("old", "write_file", """{"path":"a.kt"}""")
        val oldResult = AgentToolResult("old", "write_file",
            """{"path":"a.kt","sha256":"sha-abc","size":42,"note":"saved-body-evidence"}""",
            summary = "Wrote a.kt")
        val fresh = oldCall.copy(id = "fresh")
        val initial = listOf(
            AgentMessage.user("Edit a.kt"),
            AgentMessage.assistant("", listOf(oldCall)),
            AgentMessage.tools(listOf(oldResult)),
        )
        var effects = 0
        var requests = 0
        val run = AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = listOf(fresh)) else AgentResponse(text = "Done.")
            },
            prepareTool = { call ->
                PreparedAgentTool(call, null, replay = ActionReplay.SingleAttempt) {
                    effects++
                    AgentToolResult(call.id, call.name, """{"repeated":true}""")
                }
            },
            requestApproval = { error("Unexpected approval") },
        ).run(initial, emptyList(), currentAutonomyMode = { AutonomyMode.Yolo })
        assertEquals(0, effects)
        val receipt = run.messages.flatMap { it.toolResults }.single { it.callId == "fresh" }
        val body = Json.parseToJsonElement(receipt.content).jsonObject
        assertEquals("already_done", body["status"]!!.jsonPrimitive.content)
        assertEquals("saved-body-evidence",
            body["result"]!!.jsonObject["note"]!!.jsonPrimitive.content)
        assertEquals("sha-abc", body["result"]!!.jsonObject["sha256"]!!.jsonPrimitive.content)
    }
}
