package com.kaiser.rivet.subagent

import com.kaiser.rivet.agent.AgentApprovalGate
import com.kaiser.rivet.agent.AgentResponse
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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
        val twoStarted = CompletableDeferred<Unit>()
        val workerStarts = AtomicInteger(0)
        val client = object : ProviderClient {
            override suspend fun listModels(): List<ModelInfo> = emptyList()
            override suspend fun testConnection() = TestResult(true, "ok")
            override suspend fun streamAgent(
                request: AgentRequest,
                onReasoning: (String) -> Unit,
                onDelta: (String) -> Unit,
            ): AgentResponse {
                if (workerStarts.incrementAndGet() == 2) twoStarted.complete(Unit)
                CompletableDeferred<Unit>().await()
                return AgentResponse("unreachable")
            }
        }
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
        val supervisor = SubagentSupervisor(services, CoroutineScope(SupervisorJob()))

        // Spawn 3 cloud workers: 2 start immediately, 3rd queues behind concurrency cap 2.
        val first = supervisor.validateSpawn("""{"job":"first","brief":"First task"}""") as SpawnValidation.Valid
        val second = supervisor.validateSpawn("""{"job":"second","brief":"Second task"}""") as SpawnValidation.Valid
        val third = supervisor.validateSpawn("""{"job":"third","brief":"Third task"}""") as SpawnValidation.Valid
        supervisor.executeSpawn(first.brief, first.entry, first.skill)
        supervisor.executeSpawn(second.brief, second.entry, second.skill)
        supervisor.executeSpawn(third.brief, third.entry, third.skill)
        withTimeout(5_000) { twoStarted.await() }
        assertTrue(supervisor.state.value.any { it.job == "third" && it.state == RunPhase.Queued })

        // Cancel supervisor: running workers cancel, queued worker MUST NOT be promoted into Running.
        supervisor.cancel()
        withTimeout(5_000) { supervisor.joinAll() }
        delay(100)

        assertEquals("Queued worker must never start during supervisor cancellation", 2, workerStarts.get())
        assertTrue(
            "Queued worker should settle to terminal state on cancel: ${supervisor.state.value.map { it.job to it.state }}",
            supervisor.state.value.all { it.isTerminal },
        )
    }
}
