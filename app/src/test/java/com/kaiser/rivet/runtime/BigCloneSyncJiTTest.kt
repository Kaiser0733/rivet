package com.kaiser.rivet.runtime

import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolExecutor
import com.kaiser.rivet.agent.AgentToolExecutorTest.FakeWorkspace
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BigCloneSyncJiTTest {
    @Test fun syncTimeoutWithExitZeroReportsCompletedAndDeferredNotFailed() = runTest {
        val executor = AgentToolExecutor(
            FakeWorkspace(),
            runCommand = { _, _, _ ->
                RuntimeCommandResult(
                    exitCode = 0,
                    stdout = "Cloning into 'repo'... done.",
                    stderr = "",
                    cwd = "",
                    sync = "deferred",
                    error = "sync_timeout",
                )
            },
        )
        val result = executor.prepare(AgentToolCall("c1", "run_command", """{"command":"git clone repo"}""")).execute()
        assertFalse(result.content, result.error)
        assertFalse(result.summary, result.summary.contains("failed", ignoreCase = true))
        val json = JSONObject(result.content)
        assertEquals(0, json.getInt("exit_code"))
        assertEquals("deferred", json.getString("sync"))
        assertTrue(result.content, json.optString("sync_warning").isNotBlank())
    }

    @Test fun boundedCommandSyncReturnsQuicklyEvenIfSyncIgnoresCancellation() = runBlocking {
        val started = System.currentTimeMillis()
        val result = boundedCommandSync(150L) {
            withContext(NonCancellable) {
                delay(5_000L)
            }
            MirrorSyncResult(MirrorSync.Ok)
        }
        val elapsed = System.currentTimeMillis() - started
        assertEquals("sync_timeout", result.failure)
        assertEquals(MirrorSync.Deferred, result.state)
        assertTrue("boundedCommandSync blocked for ${elapsed}ms", elapsed < 2_500L)
    }

    @Test fun nonzeroExitStillMarksCommandFailedWhenSyncTimesOut() = runTest {
        val executor = AgentToolExecutor(
            FakeWorkspace(),
            runCommand = { _, _, _ ->
                RuntimeCommandResult(
                    exitCode = 128,
                    stdout = "",
                    stderr = "fatal: repository not found",
                    cwd = "",
                    sync = "deferred",
                    error = "sync_timeout",
                )
            },
        )
        val result = executor.prepare(AgentToolCall("c2", "run_command", """{"command":"git clone bad"}""")).execute()
        assertTrue(result.content, result.error)
        assertEquals(128, JSONObject(result.content).getInt("exit_code"))
    }
}
