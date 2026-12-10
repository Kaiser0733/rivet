package com.kaiser.rivet.browser

import com.kaiser.rivet.agent.AgentApprovalRequest
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolEffect
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.PreparedAgentTool
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserCardRefusalTest {
    @Test fun outerRefusalsStopOnlyTheCardThatOwnsTheCall() = runTest {
        val app: android.app.Application = RuntimeEnvironment.getApplication()
        val session = BrowserSession(app, null)
        val tools = BrowserTools(session, app, null, null, "first")
        session.beginAgentRun("one", "first")
        for (deadline in listOf(false, true)) {
            val tool = AgentToolCall("click", "browser_click", """{"selector":"button"}""")
            val loop = AgentLoop(
                requestModel = { messages, _, _ ->
                    if (messages.any { it.toolResults.isNotEmpty() }) AgentResponse(text = "Done")
                    else AgentResponse(toolCalls = listOf(tool))
                },
                prepareTool = { call ->
                    if (deadline) delay(60_000)
                    PreparedAgentTool(call, AgentApprovalRequest(call, "Approve", "Submit form"),
                        effect = AgentToolEffect.BrowserAction) { error("Refused action ran") }
                },
                requestApproval = { false },
            )
            val result = loop.run(listOf(AgentMessage.user("Open the form")), emptyList(),
                onMessage = { tools.noteTurnResults(it.toolResults) }).messages.flatMap { it.toolResults }.single()
            val code = if (deadline) "browser_tool_timeout" else "denied"
            assertEquals(code, JSONObject(result.content).getString("error"))
            assertTrue(session.state.value.chatPreviewVisible("one"))
            assertFalse(session.state.value.chatBrowserWorking)
            assertTrue(session.state.value.chatBrowserError.orEmpty().contains(if (deadline) "preparing" else "approve"))
        }
        session.endAgentRun("first")
        session.beginAgentRun("two", "second")
        tools.noteTurnResults(listOf(AgentToolResult("late", "browser_click", """{"error":"denied"}""", error = true)))
        assertNull(session.state.value.chatPage)
    }
}
