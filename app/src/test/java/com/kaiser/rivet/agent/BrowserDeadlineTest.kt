package com.kaiser.rivet.agent

import com.kaiser.rivet.browser.BrowserDrivingLease
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserDeadlineTest {
    private suspend fun runBrowser(call: AgentToolCall, prepare: suspend (AgentToolCall) -> PreparedAgentTool): AgentToolResult {
        val loop = AgentLoop(
            requestModel = { transcript, _, _ ->
                if (transcript.any { it.toolResults.isNotEmpty() }) AgentResponse(text = "Done")
                else AgentResponse(toolCalls = listOf(call))
            },
            prepareTool = prepare,
            requestApproval = { true },
        )
        return loop.run(listOf(AgentMessage.user("Use the browser")), emptyList()).messages
            .flatMap { it.toolResults }.single()
    }

    @Test fun unresponsivePreparationAndExecutionHaveBrowserErrors() = runTest {
        for (phase in listOf("prepare", "execute")) {
            val result = runBrowser(AgentToolCall("step", "browser_click", """{"selector":"button"}""")) { call ->
                if (phase == "prepare") delay(60_000)
                PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) {
                    if (phase == "execute") delay(60_000)
                    AgentToolResult(call.id, call.name, "late")
                }
            }
            assertTrue("unbounded $phase returned ${result.content}", result.error)
            val reply = Json.parseToJsonElement(result.content).jsonObject
            assertEquals("browser_tool_timeout", reply["error"]?.jsonPrimitive?.content)
            assertEquals(phase, reply["stage"]?.jsonPrimitive?.content)
            assertTrue(reply["required_action"]?.jsonPrimitive?.content.orEmpty().contains("browser_status"))
        }
    }

    @Test fun liveTargetChecksGetTimeToStartTheRendererBeforeApproval() = runTest {
        for (name in listOf("browser_click", "browser_key", "browser_tap")) {
            val call = AgentToolCall("step", name, "{}")
            val result = runBrowser(call) {
                delay(8_001)
                PreparedAgentTool(it, AgentApprovalRequest(it, "Approve page action", "Submit form"),
                    effect = AgentToolEffect.BrowserAction) { AgentToolResult(call.id, call.name, "dispatched") }
            }
            assertFalse("$name could not finish its target check: ${result.content}", result.error)
        }
    }

    @Test fun timeSpentInTheLeaseCountsAndTheExpiredWaitNeverRuns() = runTest {
        val lease = BrowserDrivingLease()
        val holding = CompletableDeferred<Unit>()
        val holder = launch {
            val first = AgentToolCall("one", "browser_open", "{}")
            lease.wrap("first", PreparedAgentTool(first, null) {
                holding.complete(Unit)
                delay(2_000)
                AgentToolResult(first.id, first.name, "{}")
            }).execute()
        }
        holding.await()
        var executions = 0
        try {
            val call = AgentToolCall("two", "browser_wait_for", """{"text":"done","timeout_ms":100}""")
            val result = runBrowser(call) {
                lease.wrap("second", PreparedAgentTool(it, null) {
                    executions++
                    AgentToolResult(call.id, call.name, "late")
                })
            }
            assertTrue("wait ran after its bound: ${result.content}", result.error)
            val reply = Json.parseToJsonElement(result.content).jsonObject
            assertEquals("browser_wait_timeout", reply["error"]?.jsonPrimitive?.content)
            assertEquals("true", reply["timed_out"]?.jsonPrimitive?.content)
            assertEquals("100", reply["timeout_ms"]?.jsonPrimitive?.content)
        } finally {
            holder.cancelAndJoin()
        }
        assertEquals(0, executions)
        val next = AgentToolCall("three", "browser_scroll", "{}")
        assertFalse(runBrowser(next) {
            lease.wrap("third", PreparedAgentTool(it, null) { AgentToolResult(it.id, it.name, "{}") })
        }.error)
    }
}
