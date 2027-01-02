package com.kaiser.rivet.subagent

import com.kaiser.rivet.agent.AgentApprovalGate
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.RunPauseReason
import com.kaiser.rivet.agent.RunPhase
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.runtime.CheckpointBackend
import com.kaiser.rivet.runtime.RunCheckpointGate
import com.kaiser.rivet.workspace.WorkspacePath
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubagentCancelCleanupJiTTest {
    private class FakeCheckpointBackend : CheckpointBackend {
        override suspend fun beginCheckpoint(workspaceId: String, runId: String?, sessionId: String?) = "cp-1"
        override suspend fun finishCheckpoint(workspaceId: String, id: String) = true
        override suspend fun recordCheckpointPost(workspaceId: String, id: String) {}
        override suspend fun checkpointMatchesPost(workspaceId: String, id: String) = true
        override suspend fun beginRunCheckpoint(
            workspaceId: String,
            runId: String,
            sequence: Int,
            summary: String,
            allowDirty: Boolean,
        ): String? = "b-1"
        override suspend fun finishRunCheckpoint(workspaceId: String, id: String) {}
    }

    // #13: Cancelling a supervisor must close admission and never promote queued workers during teardown.
    @Test fun cancelClosesAdmissionAndNeverPromotesQueuedWorkers() = runBlocking {
        val cloud = ProviderConfig("cloud-1", ProviderType.OpenAi, "Cloud", "https://example.invalid/v1", "gpt-4o-mini")
        val firstStarted = CompletableDeferred<Unit>()
        val workerStarts = AtomicInteger(0)
        val client = object : ProviderClient {
            override suspend fun listModels(): List<ModelInfo> = emptyList()
            override suspend fun testConnection() = TestResult(true, "ok")
            override suspend fun streamAgent(
                request: AgentRequest,
                onReasoning: (String) -> Unit,
                onDelta: (String) -> Unit,
            ): AgentResponse {
                if (workerStarts.incrementAndGet() == 1) firstStarted.complete(Unit)
                CompletableDeferred<Unit>().await()
                return AgentResponse("unreachable")
            }
        }
        val sharedScope = listOf(WorkspacePath.parse("src/A.kt"))
        val store = WorkerSessionStore.inMemory()
        val services = RunServices(
            workspaceId = "ws",
            runId = "run-1",
            parentSessionId = "session-1",
            workerStore = store,
            providerSource = object : ProviderRuntimeSource {
                override suspend fun load() = ProviderRuntimeResult.Ready(cloud, "key")
                override suspend fun loadFor(configId: String) = ProviderRuntimeResult.Ready(cloud, "key")
                override suspend fun configs() = listOf(cloud)
            },
            clientFactory = { _, _ -> client },
            approvals = AgentApprovalGate(),
            checkpointGate = RunCheckpointGate(FakeCheckpointBackend()),
            poolState = { SubagentPoolState(allowAgentChoice = true, entries = listOf(PoolEntry(cloud.id, cloud.model))) },
            coordinatorConfig = { cloud },
            skills = { null },
        )
        val pin = requireNotNull(services.providerSource.composerRoutePin(cloud))
        val w1 = WorkerRecord(
            id = "w-1", runId = "run-1", parentSessionId = "session-1", workspaceId = "ws",
            job = "first", brief = "First task", configId = cloud.id, model = cloud.model,
            modelLabel = "OpenAI", writeScope = sharedScope, state = RunPhase.Paused,
            pauseReason = RunPauseReason.User, createdAt = 1L,
        )
        val w2 = WorkerRecord(
            id = "w-2", runId = "run-1", parentSessionId = "session-1", workspaceId = "ws",
            job = "second", brief = "Second task", configId = cloud.id, model = cloud.model,
            modelLabel = "OpenAI", writeScope = sharedScope, state = RunPhase.Paused,
            pauseReason = RunPauseReason.User, createdAt = 2L,
        )
        assertTrue(services.routes.verify(w1, pin, fresh = true))
        assertTrue(services.routes.verify(w2, pin, fresh = true))
        store.saveWorker(w1)
        store.saveWorker(w2)
        services.checkpointGate.beginTurn("ws", "run-1", "session-1")
        val supervisor = SubagentSupervisor(services, CoroutineScope(SupervisorJob()))

        // Relaunch two paused workers with overlapping writeScope: w-1 starts Running, w-2 queues in `queue`.
        supervisor.relaunchPaused("run-1")
        withTimeout(5_000) { firstStarted.await() }
        assertTrue(supervisor.state.value.any { it.id == "w-2" && it.state == RunPhase.Queued })

        // Cancel supervisor: running worker cancels, queued w-2 MUST NOT be promoted into Running.
        supervisor.cancel()
        withTimeout(5_000) { supervisor.joinAll() }
        delay(100)

        assertEquals("Queued worker must never start during supervisor cancellation", 1, workerStarts.get())
        assertTrue(
            "Queued worker should settle to terminal state on cancel: ${supervisor.state.value.map { it.job to it.state }}",
            supervisor.state.value.all { it.isTerminal },
        )
        val lateSpawn = supervisor.validateSpawn("""{"job":"late","brief":"Late task"}""") as SpawnValidation.Valid
        val lateResult = supervisor.executeSpawn(lateSpawn.brief, lateSpawn.entry, lateSpawn.skill)
        assertTrue("Cancelled supervisor must refuse new spawns", lateResult.error)
    }
}
