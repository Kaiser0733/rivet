package com.kaiser.rivet.agent

import com.kaiser.rivet.runtime.RuntimeCommandResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltinDeadlineJiTTest {
    @Test fun explicitLongForegroundBudgetIsDiscoverableNotAnUnboundedDefault() {
        val definition = AgentToolExecutor.definitions.single { it.name == "run_command" }
        val timeout = definition.parameters.jsonObject.getValue("properties").jsonObject
            .getValue("timeout_ms").jsonObject
        assertEquals("1800000", timeout.getValue("maximum").jsonPrimitive.content)
        assertEquals("1000", timeout.getValue("minimum").jsonPrimitive.content)
        assertTrue(definition.description.contains("30"))
    }

    @Test fun executorPassesOneBudgetToTheExistingSinkAndStillRequiresApproval() = runTest {
        val launches = mutableListOf<Long>()
        val executor = AgentToolExecutor(AgentToolExecutorTest.FakeWorkspace(), runCommand = { _, _, timeout ->
            launches.add(timeout)
            RuntimeCommandResult(0, sync = "ok")
        })
        for (extra in listOf("", ""","timeout_ms":600000""", ""","timeout_ms":2100000""")) {
            val call = AgentToolCall("check", "run_command", """{"command":"sleep 5"$extra}""")
            val prepared = executor.prepare(call)
            assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.Ask, prepared))
            assertFalse(prepared.execute().error)
        }
        assertEquals(listOf(120000L, 600000L, 1800000L), launches)
        assertEquals(120000L, foregroundCommandTimeout(600000))
    }
}
