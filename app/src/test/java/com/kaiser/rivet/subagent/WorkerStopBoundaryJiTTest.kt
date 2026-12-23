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
import com.kaiser.rivet.runtime.ToolchainAvailability
import com.kaiser.rivet.runtime.CheckpointBackend
import com.kaiser.rivet.runtime.RunCheckpointGate
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class WorkerStopBoundaryJiTTest {
    @Test fun stopWhileAnotherWorkerIsAdmittedDoesNotTurnIntoAFailure() = interleave(stop = true)

    @Test fun realWorkspaceRevocationStillFailsWithoutAStop() = interleave(stop = false)

    private fun interleave(stop: Boolean) = runBlocking<Unit> {
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "fixture-model")
        val source = object : ProviderRuntimeSource {
            override suspend fun load() = ProviderRuntimeResult.Ready(config, "fixture")
            override suspend fun loadFor(configId: String) = load()
        }
        val store = WorkerSessionStore.inMemory()
        val gate = RunCheckpointGate(Backend).apply { beginTurn("project", "run", "session") }
        val waiting = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val holdNext = AtomicBoolean(false)
        val admitting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val live = AtomicBoolean(true)
        val calls = AtomicInteger()
        val client = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                calls.incrementAndGet()
                return AgentResponse(text = "Done.")
            }
        }
        val services = RunServices(
            workspaceId = "project", runId = "run", parentSessionId = "session",
            workerStore = store, providerSource = source, clientFactory = { _, _ -> client },
            approvals = AgentApprovalGate(), checkpointGate = gate,
            poolState = { SubagentPoolState(entries = listOf(PoolEntry(config.id, config.model))) },
            coordinatorConfig = { config },
            toolchainAvailability = {
                waiting.complete(Unit)
                kotlinx.coroutines.runBlocking { resume.await() }
                ToolchainAvailability()
            },
            workspaceIsCurrent = {
                if (holdNext.compareAndSet(true, false)) {
                    admitting.complete(Unit)
                    release.await()
                }
                live.get()
            },
        )
        val jobs = SupervisorJob()
        val supervisor = SubagentSupervisor(services, CoroutineScope(jobs + Dispatchers.Default))
        suspend fun spawn(job: String) {
            val accepted = supervisor.validateSpawn("""{"job":"$job","brief":"Read one label."}""")
                as SpawnValidation.Valid
            assertFalse(supervisor.executeSpawn(accepted.brief, accepted.entry, accepted.skill).error)
        }

        try {
            withTimeout(10_000) {
                spawn("One")
                waiting.await()
                val id = supervisor.state.value.single().id
                // Hold the second admission's queue lock. Stop records the owner's decision
                // immediately, but cannot yet cancel the first worker's coroutine.
                holdNext.set(true)
                val other = async { spawn("Two") }
                admitting.await()
                val stopped = if (stop) {
                    async(start = CoroutineStart.UNDISPATCHED) { supervisor.stop(id) }.also { assertFalse(it.isCompleted) }
                } else {
                    live.set(false)
                    null
                }
                resume.complete(Unit)
                val published = supervisor.state.first { rows ->
                    rows.any { it.id == id && it.state != RunPhase.Running }
                }.single { it.id == id }
                assertEquals("No model dispatch after denial", 0, calls.get())
                live.set(true)
                release.complete(Unit)
                other.await()
                stopped?.await()
                supervisor.joinAll()
                assertEquals("Only the second worker may dispatch", 1, calls.get())
                assertEquals(RunPhase.Done, supervisor.state.value.single { it.id != id }.state)
                assertNull(gate.scopeRegistry.scopeOf(id))
                val expected = if (stop) RunPhase.Stopped else RunPhase.Failed
                assertEquals("Honor the actual reason: ${published.error}", expected, published.state)
                assertEquals(expected, store.loadWorker(id)?.state)
                assertEquals(expected, supervisor.state.value.single { it.id == id }.state)
                if (stop) assertNull(published.error) else assertEquals("workspacechanged", published.error)
            }
        } finally {
            resume.complete(Unit)
            release.complete(Unit)
            jobs.cancelAndJoin()
        }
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
