package com.kaiser.rivet.agent

import com.kaiser.rivet.runtime.RuntimeCommandResult
import com.kaiser.rivet.runtime.ToolchainAvailability
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/** Parent-safe tests use only the public command receipt, prompt and activity projection. */
class RuntimeDiagnosticsJiTTest {
    private val call = AgentToolCall("c", "run_command", """{"command":"python example.py","timeout_ms":600000}""")
    private val loader = "ImportError: dlopen failed: /some/private/path/libpyext__ssl.so not found"

    private suspend fun receipt(result: RuntimeCommandResult): AgentToolResult =
        AgentToolExecutor(AgentToolExecutorTest.FakeWorkspace(), runCommand = { _, _, _ -> result })
            .prepare(call).execute()

    private fun card(result: AgentToolResult): AgentActivityOperation =
        (AgentActivityProjection.conversation(listOf(AgentMessage.assistant("", listOf(call)),
            AgentMessage.tools(listOf(result)))).single() as AgentConversationItem.Activity).group.operations.single()

    @Test fun afterStderrSlicingTheModelStillSeesTheLoaderFailure() = runTest {
        val result = receipt(RuntimeCommandResult(1, stderr = "a".repeat(6000) + "\n" + loader + "\n" +
            "b".repeat(6000), sync = "ok"))
        val body = Json.parseToJsonElement(result.content).jsonObject
        assertEquals("command_failed", body["error"]?.jsonPrimitive?.content)
        assertEquals("stderr_reports_python_ssl_loader_failure", body["runtime_observation"]?.jsonPrimitive?.content)
        assertTrue(result.content.toByteArray().size <= AgentLoop.MAX_TOOL_RESULT_BYTES)
        assertTrue(card(result).outcomeDetail.orEmpty().contains("_ssl"))
        assertFalse(card(result).outcomeDetail.orEmpty().contains("private"))
    }

    @Test fun shimGuardAlsoShowsTheFailureOnTheResultCard() = runTest {
        val result = receipt(RuntimeCommandResult(1, stderr =
            "RuntimeError: Sandbox Python could not load _ssl: load failed earlier in this Rivet run.", sync = "ok"))
        assertTrue(card(result).outcomeDetail.orEmpty().contains("_ssl"))
    }

    @Test fun rejectedTimeoutIsNotAPausedProcessOrAnElapsedTimeout() = runTest {
        val result = receipt(RuntimeCommandResult(error = "battery_low", sync = "not_started"))
        val body = Json.parseToJsonElement(result.content).jsonObject
        assertTrue(result.error)
        assertEquals("battery_low", body["error"]?.jsonPrimitive?.content)
        assertEquals("not_started", body["sync"]?.jsonPrimitive?.content)
        assertEquals("false", body["timed_out"]?.jsonPrimitive?.content)
        assertFalse(body.containsKey("exit_code"))
        assertEquals("600000", body["requested_timeout_ms"]?.jsonPrimitive?.content)
        assertEquals("600000", body["effective_timeout_ms"]?.jsonPrimitive?.content)
        assertEquals(ActivityOutcome.Blocked, card(result).outcome)
        assertTrue(card(result).outcomeDetail.orEmpty().contains("Not started"))
    }

    @Test fun batteryGateExplainsTheThresholdRatherThanClaimingAPause() {
        val action = AgentToolError.action("battery_low").orEmpty()
        assertTrue(action.contains("60 s"))
        assertFalse(action.contains("paused"))
    }

    @Test fun noInferenceFromUnrelatedErrorsStdoutSuccessOrTimeout() = runTest {
        val failure = RuntimeCommandResult(1, stderr = loader, sync = "ok")
        for (result in listOf(failure.copy(exitCode = 0), failure.copy(timedOut = true),
            failure.copy(stdout = loader, stderr = ""), failure.copy(stderr = "Connection reset"),
            failure.copy(stderr = "ImportError: dlopen failed: libother.so"))) {
            assertFalse(receipt(result).content.contains("runtime_observation"))
        }
    }

    @Test fun noDownloadImplementationIsInventedFromTheBusyboxFlag() {
        val line = ToolchainContext.line(ToolchainAvailability(busybox = true))
        assertFalse(line.contains("use busybox wget"))
        assertFalse(line.contains("curl is not part"))
        assertTrue(line.contains("curl=unknown, wget=unknown"))
    }
}
