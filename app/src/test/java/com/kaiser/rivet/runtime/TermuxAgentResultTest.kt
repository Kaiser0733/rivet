package com.kaiser.rivet.runtime

import android.app.Activity
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Bundle
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
@OptIn(ExperimentalCoroutinesApi::class)
class TermuxAgentResultTest {
    @After fun restoreMain() = Dispatchers.resetMain()

    @Test fun warningOnlySuccessesDoNotLockTheFourthCommand() = runTest {
        val command = args("printf 'job 42'; printf 'warning' >&2")
        val (starts, results) = turn(List(4) { command })
        assertEquals(4, starts)
        for (result in results) {
            assertFalse(result.content, result.error)
            assertEquals("0", result.field("exit_code"))
            assertEquals("job 42", result.field("stdout"))
            assertEquals("warning", result.field("stderr"))
        }
    }

    @Test fun aNonzeroExitReturnsBothStreamsAndThreeFailuresLockTheFourthCommand() = runTest {
        val command = args("printf 'job 42'; printf 'bad input' >&2; exit 7")
        val (starts, results) = turn(List(4) { command })
        assertEquals(3, starts)
        for (result in results.take(3)) {
            assertTrue(result.error)
            assertEquals("termux_nonzero_exit", result.field("error"))
            assertEquals("7", result.field("exit_code"))
            assertEquals("job 42", result.field("stdout"))
            assertEquals("bad input", result.field("stderr"))
        }
        assertTrue(results.last().content.contains("stopped after three"))
    }

    @Test fun aMissingBroadcastDoesNotReplayTheSameCommand() = runTest {
        val (starts, results) = turn(List(4) { args("true") }) { true }
        assertEquals(1, starts)
        assertEquals(listOf("termux_timeout", "outcome_unknown", "outcome_unknown", "outcome_unknown"),
            results.map { it.field("error") })
        assertTrue(results.all { it.error })
    }

    @Test fun threeDistinctCommandsWithMissingBroadcastsStillLockTheFourthCommand() = runTest {
        val (starts, results) = turn((1..4).map { args("printf 'fixture $it'") }) { true }
        assertEquals(3, starts)
        assertEquals(4, results.size)
        assertTrue(results.take(3).all { it.error && it.field("error") == "termux_timeout" })
        assertTrue(results.last().content.contains("stopped after three"))
    }

    @Test fun aTransportFailureCountsBetweenTwoDifferentShellFailures() = runTest {
        val (starts, results) = turn(listOf("exit 2", "true", "exit 15", "true").map(::args)) { it == 2 }
        assertEquals(3, starts)
        assertEquals(listOf("termux_nonzero_exit", "termux_timeout", "termux_nonzero_exit"),
            results.take(3).map { it.field("error") })
        assertEquals(listOf("2", null, "15"), results.take(3).map { it.field("exit_code") })
        assertTrue(results.last().content.contains("stopped after three"))
    }

    @Test fun invalidArgumentsDoNotLockOutACorrectedCommand() = runTest {
        val (starts, results) = turn(listOf("{}", "{}", "{}", args("printf ready")))
        assertEquals(1, starts)
        assertTrue(results.take(3).all { it.error && it.field("error") == "invalid_arguments" })
        assertEquals("ready", results.last().field("stdout"))
        assertFalse(results.last().error)
    }

    private fun args(command: String) = buildJsonObject { put("command", command); put("cwd", "/") }.toString()
    private fun AgentToolResult.field(name: String) =
        Json.parseToJsonElement(content).jsonObject[name]?.jsonPrimitive?.content

    private fun shell(intent: Intent): Bundle {
        assertEquals(TermuxCommand.BASH, intent.getStringExtra("com.termux.RUN_COMMAND_PATH"))
        val argv = requireNotNull(intent.getStringArrayExtra("com.termux.RUN_COMMAND_ARGUMENTS"))
        val process = ProcessBuilder(listOf("bash") + argv.map { it.replace(TermuxCommand.BASH, "bash") }).start()
        return Bundle().apply {
            putInt("err", Activity.RESULT_OK)
            putString("stdout", process.inputStream.bufferedReader().use { it.readText() })
            putString("stderr", process.errorStream.bufferedReader().use { it.readText() })
            putInt("exitCode", process.waitFor())
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun TestScope.turn(
        args: List<String>,
        dropReply: (Int) -> Boolean = { false },
    ): Pair<Int, List<AgentToolResult>> {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            packageName = TermuxCommand.PACKAGE
            applicationInfo = ApplicationInfo().apply { packageName = TermuxCommand.PACKAGE }
        })
        var starts = 0
        val bridge = TermuxBridge(object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun startForegroundService(service: Intent): ComponentName? {
                starts++
                val bundle = shell(service)
                if (!dropReply(starts)) {
                    val token = service.getParcelableExtra<PendingIntent>("com.termux.RUN_COMMAND_PENDING_INTENT")!!
                    TermuxResultReceiver().onReceive(this, Intent(shadowOf(token).savedIntent).putExtra("result", bundle))
                }
                return service.component
            }
        })
        var step = 0
        val run = AgentLoop(
            requestModel = { _, _, _ ->
                val arguments = args.getOrNull(step++)
                if (arguments == null) AgentResponse(text = "Done") else AgentResponse(toolCalls =
                    listOf(AgentToolCall("cmd-$step", "termux_command", arguments)))
            },
            prepareTool = { call -> bridge.prepare(call, null) { error("No grant") } },
            requestApproval = { true },
        ).run(listOf(AgentMessage.user("Run the commands")), listOf(TermuxBridge.definition))
        return starts to run.messages.flatMap { it.toolResults }
    }
}
