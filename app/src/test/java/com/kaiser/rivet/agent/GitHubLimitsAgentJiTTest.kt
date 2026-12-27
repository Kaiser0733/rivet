package com.kaiser.rivet.agent

import com.kaiser.rivet.runtime.ManagedProcessInfo
import com.kaiser.rivet.runtime.ManagedProcessKind
import com.kaiser.rivet.runtime.ManagedProcessStatus
import com.kaiser.rivet.runtime.RuntimeCommandResult
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubLimitsAgentJiTTest {
    @Test fun listDirectoryDotMeansWorkspaceRoot() = runTest {
        val workspace = AgentToolExecutorTest.FakeWorkspace().apply { directories += "" }
        val executor = AgentToolExecutor(workspace)
        val result = executor.prepare(AgentToolCall("list", "list_directory", """{"path":"."}""")).execute()
        assertFalse("list_directory '.' failed: ${result.content}", result.error)
        assertTrue(result.content, result.content.contains("Main.kt"))
    }

    @Test fun runCommandDotCwdIsAcceptedForShellUser() = runTest {
        var captured: String? = null
        val executor = AgentToolExecutor(
            AgentToolExecutorTest.FakeWorkspace(),
            runShellUserCommand = { _, cwd, _ ->
                captured = cwd
                RuntimeCommandResult(exitCode = 0, stdout = "ok", sync = "ok")
            },
            shellUserReady = { true },
        )
        val result = executor.prepare(AgentToolCall("run", "run_command",
            """{"command":"echo hi","cwd":".","shell_user":true}""")).execute()
        assertFalse("run_command cwd '.' failed: ${result.content}", result.error)
        assertEquals("", captured)
    }

    @Test fun localJobsIncludeActiveJobsFromEarlierTurns() {
        val job = ManagedProcessInfo("job-4", ManagedProcessKind.Background, "orchard", "private label",
            ManagedProcessStatus.Running, Instant.parse("2026-10-01T12:00:00Z").toEpochMilli())
        val facts = RuntimeSnapshot.Facts("orchard", emptyList(), AutonomyMode.Ask, false)
        val rows = listOf(
            AgentMessage.user("Inspect fixture"),
            AgentMessage.assistant("", listOf(AgentToolCall("a", "list_processes", "{}"))),
            AgentMessage.tools(listOf(AgentToolResult("a", "list_processes", """{"processes":[]}"""))),
        )
        val state = RuntimeSnapshot.live(facts, rows, listOf(job), null, "chat")
        assertEquals(listOf("Background Running since 2026-10-01T12:00:00Z"), state.jobs)
    }
}
