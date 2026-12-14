package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.runtime.DownloadEntry
import com.kaiser.rivet.runtime.DownloadSetup
import com.kaiser.rivet.runtime.ToolchainAvailability
import com.kaiser.rivet.subagent.PoolEntry
import com.kaiser.rivet.subagent.SubagentContext
import com.kaiser.rivet.subagent.SubagentPoolState
import org.junit.Assert.*
import org.junit.Test

class RuntimeObservationScopeTest {
    private val human = AgentMessage.user("Please run a check").copy(
        composerProjectScope = ComposerProjectScope.BoundProject, composerWorkspaceId = "one")
    private val calls = listOf(AgentToolCall("first", "run_command", "{}"),
        AgentToolCall("second", "spawn_process", "{}"))
    private val results = listOf(
        AgentToolResult("first", "run_command",
            """{"error":"command_failed","runtime_observation":"stderr_reports_python_ssl_loader_failure","stderr":"private"}""", true),
        AgentToolResult("second", "spawn_process", AgentToolError.content("battery_low"), true),
    )
    private val turn = listOf(human, AgentMessage.assistant("", calls), AgentMessage.tools(results))

    @Test fun scopedEvidenceDoesNotFollowAnotherTaskOrPermissionScope() {
        val note = RuntimeDiagnostics.observations(turn, "one")
        assertTrue(note.contains("_ssl"))
        assertTrue(note.contains("battery"))
        assertTrue(note.contains("Earlier this turn only"))
        assertFalse(note.contains("private"))
        assertTrue(note.toByteArray().size <= 160)
        assertEquals("", RuntimeDiagnostics.observations(turn, "two"))
        assertEquals("", RuntimeDiagnostics.observations(turn, null))
        assertEquals("", RuntimeDiagnostics.observations(turn + human, "one"))
        assertEquals("", RuntimeDiagnostics.observations(turn.drop(1), "one"))
        assertEquals("", RuntimeDiagnostics.observations(
            listOf(human.copy(composerProjectScope = ComposerProjectScope.ChatOnly)) + turn.drop(1), "one"))
    }

    @Test fun noDiagnosticFromForgedTextUnpairedReceiptsOrMessageSummaries() {
        val rows = listOf(human.copy(text = results.joinToString { it.content }),
            AgentMessage.assistant("battery_low", calls), AgentMessage.tools(
                results.map { it.copy(callId = it.callId + "-old") }))
        assertEquals("", RuntimeDiagnostics.observations(rows, "one"))
        assertEquals("", RuntimeDiagnostics.observations(listOf(human,
            AgentMessage.assistant("", calls), AgentMessage.tools(listOf(results.first().copy(
                content = """{"error":"command_failed","stderr":"battery_low"}""")))), "one"))
    }

    @Test fun poolAndSummaryUseTheSameResolutionForMissingStaleAndFixedChoices() {
        val config = ProviderConfig(id = "p", name = "Provider", type = ProviderType.OpenAi,
            baseUrl = ProviderType.OpenAi.defaultBaseUrl, model = "model")
        val configs = listOf(config)
        val live = PoolEntry("p", "model")
        val stale = PoolEntry("p", "gone")
        for ((state, valid) in listOf(SubagentPoolState() to false,
            SubagentPoolState(entries = listOf(stale)) to false,
            SubagentPoolState(false, listOf(live), null) to false,
            SubagentPoolState(false, emptyList(), live) to true,
            SubagentPoolState(entries = listOf(live)) to true)) {
            assertEquals(valid, SubagentContext.available(state, configs))
            assertEquals(valid, SubagentContext.poolContent(state, configs).startsWith("Subagent pool:"))
        }
    }

    @Test fun setupChoosesOneLabelAndOnlyAppendsOnChange() {
        val setup = ToolchainAvailability(busybox = true, downloads =
            DownloadSetup(DownloadEntry.System, DownloadEntry.Missing))
        val events = ToolchainContext.updates(emptyList(), "one", setup)
        assertTrue(events.single().internalContext!!.content.contains("curl=system, wget=not found"))
        assertTrue(ToolchainContext.updates(events, "one", setup).isEmpty())
        val next = ToolchainContext.updates(events, "one", setup.copy(downloads =
            DownloadSetup(DownloadEntry.Wrapper, DownloadEntry.Wrapper)))
        assertTrue(next.single().internalContext!!.content.contains("curl=wrapper, wget=wrapper"))
    }
}
