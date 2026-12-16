package com.kaiser.rivet.subagent

import com.kaiser.rivet.agent.AgentApprovalGate
import com.kaiser.rivet.agent.RunPauseReason
import com.kaiser.rivet.agent.RunPhase
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.runtime.CheckpointBackend
import com.kaiser.rivet.runtime.RunCheckpointGate
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class WorkerHandoffJiTTest {
    @Test fun stopBeforeFirstDispatchReleasesTheAssignment() = interrupt(RunPhase.Stopped)
    @Test fun pauseBeforeFirstDispatchReleasesTheAssignment() = interrupt(RunPhase.Paused)

    // The test scheduler holds the new worker until the supervisor's next suspension.
    private fun interrupt(expected: RunPhase) = runTest {
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "fixture-model")
        val source = object : ProviderRuntimeSource {
            override suspend fun load() = ProviderRuntimeResult.Ready(config, "fixture")
            override suspend fun loadFor(configId: String) = load()
        }
        val store = WorkerSessionStore.inMemory()
        val gate = RunCheckpointGate(Backend).apply { beginTurn("project", "run", "session") }
        var clients = 0
        val services = RunServices(
            workspaceId = "project", runId = "run", parentSessionId = "session",
            workerStore = store, providerSource = source,
            clientFactory = { _, _ -> clients++; error("The worker has not started") },
            approvals = AgentApprovalGate(), checkpointGate = gate,
            poolState = { SubagentPoolState(entries = listOf(PoolEntry(config.id, config.model))) },
            coordinatorConfig = { config },
        )
        val supervisor = SubagentSupervisor(services, this)
        val approved = supervisor.validateSpawn("""{"job":"Review","brief":"Read one label."}""")
            as SpawnValidation.Valid
        assertFalse(supervisor.executeSpawn(approved.brief, approved.entry, approved.skill).error)
        val id = supervisor.state.value.single().id
        if (expected == RunPhase.Stopped) supervisor.stop(id) else supervisor.pauseAll(RunPauseReason.User)
        supervisor.joinAll()
        assertEquals(0, clients)
        assertEquals("Honor the owner's decision before dispatch", expected, store.loadWorker(id)?.state)
        assertEquals(expected, supervisor.state.value.single().state)
        assertNull(gate.scopeRegistry.scopeOf(id))
    }

    private object Backend : CheckpointBackend {
        override suspend fun beginCheckpoint(workspaceId: String, runId: String?, sessionId: String?) = "check"
        override suspend fun finishCheckpoint(workspaceId: String, id: String) = true
        override suspend fun recordCheckpointPost(workspaceId: String, id: String) {}
        override suspend fun checkpointMatchesPost(workspaceId: String, id: String) = true
        override suspend fun beginRunCheckpoint(workspaceId: String, runId: String, sequence: Int,
                                                summary: String, allowDirty: Boolean) = "ok"
        override suspend fun finishRunCheckpoint(workspaceId: String, id: String) {}
    }
}
