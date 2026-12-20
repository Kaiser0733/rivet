package com.kaiser.rivet.agent

import com.kaiser.rivet.workspace.WorkspaceFailure
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentToolErrorTest {

    private fun requiredAction(json: String): String? =
        Json.parseToJsonElement(json).jsonObject["required_action"]?.jsonPrimitive?.content

    @Test fun everyWorkspaceFailureReasonReachesTheModelWithAnExplanation() {
        WorkspaceFailure.Reason.entries.forEach { reason ->
            val code = reason.name.lowercase()
            assertEquals(code, requiredAction(AgentToolError.content(code)), reason.message)
        }
    }

    @Test fun unknownCodeStaysABareCodeWithoutInventingAdvice() {
        val json = AgentToolError.content("something_new")
        assertEquals("something_new",
            Json.parseToJsonElement(json).jsonObject["error"]?.jsonPrimitive?.content)
        assertNull(requiredAction(json))
    }

    @Test fun retryableIsNotClaimedContradictorily() {
        val json = AgentToolError.content("network_error")
        assertTrue(json.contains("\"required_action\""))
        assertTrue(!json.contains("retryable"))
        assertTrue(!AgentToolError.content("something_new").contains("retryable"))
    }

    @Test fun opaqueFailuresCarryACauseAndAction() {
        for (code in listOf("tool_failed", "workspace_error")) {
            val action = requiredAction(AgentToolError.content(code))
            assertNotNull(code, action)
            assertTrue(code, action!!.isNotBlank())
        }
    }

    @Test fun staleAlarmOnlyErrorsAreGone() {
        assertNull(AgentToolError.action("browser_foreground_required"))
        assertNull(AgentToolError.action("alarm_review_required"))
    }

    @Test fun theCheckpointLimitNamesItsRealNumbersAndTheWayOut() {
        val action = requiredAction(AgentToolError.content("checkpoint_unavailable"))
        org.junit.Assert.assertNotNull(action)
        assertTrue(action!!.contains("50,000"))
        assertTrue(action.contains("500 MB"))
        assertTrue(action.contains(".rivetignore"))
    }
    @Test fun backgroundProcessFailuresCarryAnExplicitAction() {
        listOf("output_unavailable", "process_limit", "thermal_blocked", "battery_low",
            "foreground_service_unavailable", "process_unavailable").forEach { code ->
            assertNotNull(code, requiredAction(AgentToolError.content(code)))
        }
    }

    @Test fun aReadOnlyWorkerWriteIsRefusedWithAScopeMessage() {
        val action = requiredAction(AgentToolError.content("worker_read_only"))
        assertNotNull(action)
        assertTrue(action!!.contains("read-only"))
        assertTrue(action.contains("without asking"))
    }

    @Test fun phoneShotFailuresSayWhatActuallyHappened() {
        assertEquals("Rivet needs to be on screen to ask for capture permission — bring Rivet to the front and retry",
            requiredAction(AgentToolError.content("phone_shot_needs_foreground")))
        val unavailable = requiredAction(AgentToolError.content("phone_shot_unavailable"))
        assertNotNull(unavailable)
        assertTrue(!unavailable!!.contains("Open Rivet"))
        assertEquals("Screen capture was declined.", requiredAction(AgentToolError.content("phone_shot_denied")))
        assertEquals("Screen capture was cancelled.", requiredAction(AgentToolError.content("phone_shot_cancelled")))
        assertNotNull(requiredAction(AgentToolError.content("phone_shot_notifications_off")))
    }

}
