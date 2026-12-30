package com.kaiser.rivet.agent

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RepeatedFailureEscalationJiTTest {
    @Test fun thirdIdenticalFailureEscalatesWordingWhileKeepingRealError() = runTest {
        val call = AgentToolCall("e1", "browser_eval", """{"expression":"document.title"}""")
        var requests = 0
        val run = AgentLoop(
            requestModel = { _, _, _ ->
                if (++requests <= 3) AgentResponse(toolCalls = listOf(call.copy(id = "e-$requests")))
                else AgentResponse(text = "Stopped and reported.")
            },
            prepareTool = { c ->
                PreparedAgentTool(c, null, effect = AgentToolEffect.ReadOnly) {
                    AgentToolResult(
                        c.id, c.name,
                        """{"error":"browser_eval_failed","detail":"The page script didn't finish.","required_action":"Try again."}""",
                        error = true,
                    )
                }
            },
            requestApproval = { false },
        ).run(listOf(AgentMessage.user("Read title")), emptyList())

        val results = run.messages.flatMap { it.toolResults }
        assertEquals(3, results.size)
        val third = Json.parseToJsonElement(results[2].content).jsonObject
        assertEquals("browser_eval_failed", third["error"]!!.jsonPrimitive.content)
        assertEquals("The page script didn't finish.", third["detail"]!!.jsonPrimitive.content)
        assertEquals("3", third["repeated_failures"]!!.jsonPrimitive.content)
        val action = third["required_action"]!!.jsonPrimitive.content.lowercase()
        assertTrue(action, "stop retrying" in action)
    }

    @Test fun thirdSameToolErrorWithDifferentArgumentsAlsoEscalates() = runTest {
        val calls = listOf(
            AgentToolCall("e1", "browser_eval", """{"expression":"document.title"}"""),
            AgentToolCall("e2", "browser_eval", """{"expression":"location.href"}"""),
            AgentToolCall("e3", "browser_eval", """{"expression":"1+1"}"""),
        )
        var requests = 0
        val run = AgentLoop(
            requestModel = { _, _, _ ->
                val idx = requests++
                if (idx < calls.size) AgentResponse(toolCalls = listOf(calls[idx]))
                else AgentResponse(text = "Browser is unresponsive.")
            },
            prepareTool = { c ->
                PreparedAgentTool(c, null, effect = AgentToolEffect.ReadOnly) {
                    AgentToolResult(
                        c.id, c.name,
                        """{"error":"renderer_unresponsive","detail":"Bridge dead."}""",
                        error = true,
                    )
                }
            },
            requestApproval = { false },
        ).run(listOf(AgentMessage.user("Check page")), emptyList())

        val third = Json.parseToJsonElement(run.messages.flatMap { it.toolResults }[2].content).jsonObject
        assertEquals("renderer_unresponsive", third["error"]!!.jsonPrimitive.content)
        assertEquals("Bridge dead.", third["detail"]!!.jsonPrimitive.content)
        assertEquals("3", third["repeated_failures"]!!.jsonPrimitive.content)
        assertTrue(third["required_action"]!!.jsonPrimitive.content.lowercase().contains("stop retrying"))
    }
}
