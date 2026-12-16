package com.kaiser.rivet.subagent

import com.kaiser.rivet.agent.AgentApprovalGate
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.AgentToolEffect
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.PreparedAgentTool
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubagentEngineTest {
    private enum class ReceiptState { Intact, Missing, Unreadable }

    @Test fun aBilledPlanWorkerReplyWithoutAUsableCallIsNotSentAgain() = runTest {
        val config = cloudConfig("plan", "gpt-6.3-astra").copy(type = ProviderType.ChatGptPlan,
            baseUrl = "https://api.openai.com/v1")
        assertEquals(listOf(AgentUsage(100, 50)), workerMarkupReceipts(config))
    }

    @Test fun theSameMarkupOnACompatibleWorkerKeepsItsRetryBudget() = runTest {
        assertEquals(List(6) { AgentUsage(100, 50) }, workerMarkupReceipts(cloudConfig("byo")))
    }

    private suspend fun workerMarkupReceipts(config: ProviderConfig): List<AgentUsage?> {
        val store = WorkerSessionStore.inMemory()
        val receipts = mutableListOf<AgentUsage?>()
        val services = testServices(store, listOf(config),
            clientFactory = { _, _ -> ControllableClient(responseText = "<|DSML|calls>") },
            onRecordSpend = { _, usage, _ -> receipts += usage })
        val worker = WorkerRecord("test-worker", "test-run", "test-session", "test-workspace",
            "Summarize", "Summarize the notes", configId = config.id, model = config.model,
            state = RunPhase.Running)
        store.saveWorker(worker)
        val result = WorkerRunner(services).run(worker, WorkerBrief(worker.job, worker.brief), config,
            "fixture", null, false, kotlin.coroutines.EmptyCoroutineContext, pauseSignal = { null },
            stoppedByUser = { false }, onUpdate = {})
        assertEquals(RunPhase.Failed, result.state)
        return receipts
    }

    @Test fun workerCannotReplayAnUnrecordedCompletion() = verifyWorkerRecovery(ReceiptState.Intact)

    @Test fun workerCannotActOnResumeWithAMissingPrivateRecord() = verifyWorkerRecovery(ReceiptState.Missing)

    @Test fun workerCannotActOnResumeWithAnUnreadablePrivateRecord() = verifyWorkerRecovery(ReceiptState.Unreadable)

    private fun verifyWorkerRecovery(receiptState: ReceiptState) = runBlocking<Unit> {
        val config = cloudConfig("test")
        val store = WorkerSessionStore.inMemory()
        val journalDirectory = java.nio.file.Files.createTempDirectory("worker-action-fixture").toFile()
        try {
            val fixture = "fixture_effect"
            var proposal = 0
            var sends = 0
            var pausing: RunPauseReason? = null
            var reopening = false
            val runnerServices = RunServices(
                workspaceId = "test-workspace", runId = "test-run", parentSessionId = "test-session",
                workerStore = store, providerSource = FakeProviderSource(listOf(config)),
                clientFactory = { _, _ ->
                    var requests = 0
                    object : ProviderClient {
                        override suspend fun listModels(): List<ModelInfo> = emptyList()
                        override suspend fun testConnection() = TestResult(true, "fixture")
                        override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                            onDelta: (String) -> Unit): AgentResponse =
                            if (requests++ == 0) AgentResponse(toolCalls = buildList {
                                add(AgentToolCall("call-${proposal++}", fixture, "{}"))
                                if (reopening && receiptState != ReceiptState.Intact) {
                                    add(AgentToolCall("new-effect", fixture, """{"fixture":"new mark"}"""))
                                }
                            }) else AgentResponse(text = "Fixture complete")
                    }
                },
                approvals = AgentApprovalGate(),
                checkpointGate = RunCheckpointGate(FakeCheckpointBackend()).apply {
                    beginTurn("test-workspace", "test-run", "test-session")
                },
                extraTools = listOf(AgentToolDefinition(fixture, "Test action", buildJsonObject {})),
                customPrepareTool = { _, call ->
                    PreparedAgentTool(call, null, effect = AgentToolEffect.BrowserAction) {
                        sends++
                        if (sends == 1) {
                            pausing = RunPauseReason.NetworkLost
                            throw kotlinx.coroutines.CancellationException("Test stops after sink")
                        }
                        AgentToolResult(call.id, call.name, "{}")
                    }
                },
                readAutonomyMode = { AutonomyMode.Yolo },
                parentAuthorityIsLive = { true },
                workerJournal = com.kaiser.rivet.agent.RunJournal(
                    com.kaiser.rivet.agent.DirectoryRunStorage(journalDirectory)),
            )
            val runner = WorkerRunner(runnerServices)
            val record = WorkerRecord("worker", "test-run", "test-session", "test-workspace",
                "Run fixture", "Run the test action", configId = config.id, model = config.model,
                state = RunPhase.Running)
            store.saveWorker(record)
            val brief = WorkerBrief(record.job, record.brief)
            suspend fun runWorker(working: WorkerRecord, resuming: Boolean) =
                runner.run(working, brief, config, "fake", null, resuming, kotlin.coroutines.EmptyCoroutineContext,
                    pauseSignal = { pausing }, stoppedByUser = { false }, onUpdate = {})
            val halted = runWorker(record, resuming = false)
            assertEquals(RunPhase.Paused, halted.state)
            assertEquals(1, sends)
            val receiptFile = java.io.File(journalDirectory, ".rivet/runs/worker/run.json")
            when (receiptState) {
                ReceiptState.Intact -> Unit
                ReceiptState.Missing -> receiptFile.delete()
                ReceiptState.Unreadable -> {
                    receiptFile.parentFile.mkdirs()
                    receiptFile.writeText("incomplete fixture record")
                }
            }
            reopening = true
            pausing = null
            runWorker(halted.copy(state = RunPhase.Running, pauseReason = null), resuming = true)
            assertEquals("A restored worker must not repeat or replace an uncertain action", 1, sends)
            val results = store.loadTranscript(record.id).messages.flatMap { it.toolResults }
            assertTrue(results.any { it.callId == "call-1" && it.content.contains("outcome_unknown") })
            if (receiptState != ReceiptState.Intact) {
                assertTrue(results.any { it.callId == "new-effect" && it.content.contains("outcome_unknown") })
            }
        } finally {
            journalDirectory.deleteRecursively()
        }
    }

    @Test fun retryAndReopenDoNotRewriteSentPromptSpan() = runBlocking {
        val config = cloudConfig("prefix")
        val store = WorkerSessionStore.inMemory()
        val requests = mutableListOf<AgentRequest>()
        var terminal = "Fixture terminal revision one"
        var browser = "Fixture preview revision one"
        var pausing: RunPauseReason? = null
        var reads = 0
        val tool = "fixture_read"
        val read = AgentToolCall("read-once", tool, "{}")
        val services = RunServices(
            workspaceId = "test-workspace", runId = "test-run", parentSessionId = "test-session",
            workerStore = store, providerSource = FakeProviderSource(listOf(config)),
            clientFactory = { _, _ ->
                object : ProviderClient {
                    override suspend fun listModels(): List<ModelInfo> = emptyList()
                    override suspend fun testConnection() = TestResult(true, "fixture")
                    override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                                     onDelta: (String) -> Unit): AgentResponse {
                        requests += request
                        return when (requests.size) {
                            1 -> AgentResponse(toolCalls = listOf(read))
                            2 -> {
                                pausing = RunPauseReason.NetworkLost
                                throw kotlinx.coroutines.CancellationException("Pause after request capture")
                            }
                            3 -> AgentResponse(text = "Summary: Read two labels.\nFindings:\n- Two labels.\nOpen questions: none")
                            else -> error("Unexpected provider request")
                        }
                    }
                }
            },
            approvals = AgentApprovalGate(),
            checkpointGate = RunCheckpointGate(FakeCheckpointBackend()),
            extraTools = listOf(AgentToolDefinition(tool, "Read fixture labels", buildJsonObject {})),
            customPrepareTool = { _, call ->
                PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) {
                    reads++
                    terminal = "Fixture terminal revision two"
                    browser = "Fixture preview revision two"
                    AgentToolResult(call.id, call.name, "Two labels")
                }
            },
            terminalStateLine = { terminal },
            browserContextLine = { browser },
        )
        val record = WorkerRecord("worker-prefix", "test-run", "test-session", "test-workspace",
            "Count the labels", "Read the fixture labels", configId = config.id, model = config.model,
            state = RunPhase.Running)
        store.saveWorker(record)
        val brief = WorkerBrief(record.job, record.brief)
        suspend fun runWorker(working: WorkerRecord, resuming: Boolean) =
            WorkerRunner(services).run(working, brief, config, "fixture-key", null, resuming,
                kotlin.coroutines.EmptyCoroutineContext, pauseSignal = { pausing },
                stoppedByUser = { false }, onUpdate = {})

        val paused = runWorker(record, resuming = false)
        assertEquals(RunPhase.Paused, paused.state)
        assertEquals(2, requests.size)
        val result = requests[1].messages.indexOfFirst { message ->
            message.toolResults.any { it.callId == read.id && it.content == "Two labels" }
        }
        assertTrue(result > 0)
        assertEquals(read, requests[1].messages[result - 1].toolCalls.single())

        pausing = null
        terminal = "Fixture terminal revision three"
        browser = "Fixture preview revision three"
        val done = runWorker(paused.copy(state = RunPhase.Running, pauseReason = null), resuming = true)
        assertEquals(RunPhase.Done, done.state)
        assertEquals(3, requests.size)
        assertEquals(1, reads)

        fun wire(request: AgentRequest) = request.messages.flatMap { com.kaiser.rivet.provider.openAiMessages(it) }
        requests.zipWithNext().forEachIndexed { index, (before, after) ->
            assertTrue("Request ${index + 2} changed the already sent system text", before.system == after.system)
            assertEquals(before.tools, after.tools)
            val prefix = wire(before)
            val nextWire = wire(after)
            assertEquals(prefix, nextWire.take(prefix.size))
            val revision = if (index == 0) "two" else "three"
            val appended = nextWire.drop(prefix.size)
            assertEquals(1, appended.count { "Fixture terminal revision $revision" in it.toString() })
            assertEquals(1, appended.count { "Fixture preview revision $revision" in it.toString() })
        }
    }

    private val json = Json { ignoreUnknownKeys = true }

    private class FakeCheckpointBackend : CheckpointBackend {
        override suspend fun beginCheckpoint(workspaceId: String, runId: String?, sessionId: String?): String = "cp-1"
        override suspend fun finishCheckpoint(workspaceId: String, id: String): Boolean = true
        override suspend fun recordCheckpointPost(workspaceId: String, id: String) {}
        override suspend fun checkpointMatchesPost(workspaceId: String, id: String): Boolean = true
        override suspend fun beginRunCheckpoint(
            workspaceId: String,
            runId: String,
            sequence: Int,
            summary: String,
            allowDirty: Boolean,
        ): String? = "b-1"
        override suspend fun finishRunCheckpoint(workspaceId: String, id: String) {}
    }

    private class FakeProviderSource(
        val configsList: List<ProviderConfig>,
        val apiKeys: Map<String, String> = emptyMap(),
    ) : ProviderRuntimeSource {
        override suspend fun load(): ProviderRuntimeResult {
            val cfg = configsList.firstOrNull() ?: return ProviderRuntimeResult.Failure("No configs")
            val key = apiKeys[cfg.id] ?: "fake-key"
            return ProviderRuntimeResult.Ready(cfg, key)
        }
        override suspend fun loadFor(configId: String): ProviderRuntimeResult {
            val cfg = configsList.firstOrNull { it.id == configId } ?: return ProviderRuntimeResult.Failure("Config not found")
            val key = apiKeys[configId] ?: "fake-key"
            return ProviderRuntimeResult.Ready(cfg, key)
        }
        override suspend fun configs(): List<ProviderConfig> = configsList
    }

    private class ControllableClient(
        private val gate: CompletableDeferred<Unit>? = null,
        private val responseText: String = "Summary: Done.\nFindings:\n- complete\nOpen questions: none",
        private val promptTokens: Long = 100L,
        private val completionTokens: Long = 50L,
        private val onStream: () -> Unit = {},
    ) : ProviderClient {
        override suspend fun listModels(): List<ModelInfo> = emptyList()
        override suspend fun testConnection(): TestResult = TestResult(true, "ok")
        override suspend fun streamAgent(
            request: AgentRequest,
            onReasoning: (String) -> Unit,
            onDelta: (String) -> Unit,
        ): AgentResponse {
            onStream()
            gate?.await()
            onDelta(responseText)
            return AgentResponse(
                text = responseText,
                toolCalls = emptyList(),
                usage = AgentUsage(inputTokens = promptTokens, outputTokens = completionTokens),
            )
        }
    }

    private fun cloudConfig(id: String, model: String = "gpt-4o-mini") = ProviderConfig(
        id = id,
        type = ProviderType.OpenAi,
        name = "OpenAI",
        baseUrl = "https://example.com",
        model = model,
    )

    private fun localConfig(id: String, model: String = "qwen-1.7b") = ProviderConfig(
        id = id,
        type = ProviderType.Local,
        name = "On this phone",
        baseUrl = "local://",
        model = model,
    )

    private fun testServices(
        workerStore: WorkerSessionStore,
        configs: List<ProviderConfig>,
        clientFactory: (ProviderConfig, String) -> ProviderClient = { _, _ -> ControllableClient() },
        onRecordSpend: (ProviderConfig, AgentUsage?, Boolean) -> Unit = { _, _, _ -> },
        coordinatorConfig: ProviderConfig? = configs.firstOrNull(),
        extraTools: List<AgentToolDefinition> = emptyList(),
        customPrepareTool: (suspend (String, AgentToolCall) -> PreparedAgentTool?)? = null,
        readAutonomyMode: suspend () -> AutonomyMode = { AutonomyMode.Ask },
    ): RunServices = RunServices(
        workspaceId = "test-workspace",
        runId = "test-run",
        parentSessionId = "test-session",
        workerStore = workerStore,
        providerSource = FakeProviderSource(configs),
        clientFactory = clientFactory,
        approvals = AgentApprovalGate(),
        checkpointGate = RunCheckpointGate(FakeCheckpointBackend()).apply {
            beginTurn("test-workspace", "test-run", "test-session")
        },
        poolState = {
            SubagentPoolState(
                allowAgentChoice = true,
                entries = configs.map { PoolEntry(it.id, it.model) },
            )
        },
        coordinatorConfig = { coordinatorConfig },
        extraTools = extraTools,
        customPrepareTool = customPrepareTool,
        readAutonomyMode = readAutonomyMode,
        recordSpend = onRecordSpend,
    )

    @Test
    fun twoWorkersPlusCoordinatorRunTogetherAndRecordSpend() = runBlocking {
        val config = cloudConfig("c1")
        val store = WorkerSessionStore.inMemory()
        val totalPromptTokens = AtomicLong()
        val totalCompletionTokens = AtomicLong()
        val usageReceipts = AtomicInteger()

        val gate1 = CompletableDeferred<Unit>()
        val gate2 = CompletableDeferred<Unit>()
        val clientIndex = AtomicInteger()

        val services = testServices(
            workerStore = store,
            configs = listOf(config),
            clientFactory = { _, _ ->
                if (clientIndex.incrementAndGet() == 1) {
                    ControllableClient(gate1, promptTokens = 120L, completionTokens = 40L)
                } else {
                    ControllableClient(gate2, promptTokens = 200L, completionTokens = 80L)
                }
            },
            onRecordSpend = { _, usage, _ ->
                if (usage != null) {
                    // These workers can report together on different dispatcher threads.
                    totalPromptTokens.addAndGet(usage.inputTokens ?: 0L)
                    totalCompletionTokens.addAndGet(usage.outputTokens ?: 0L)
                    usageReceipts.incrementAndGet()
                }
            },
        )
        val supervisor = SubagentSupervisor(services, CoroutineScope(SupervisorJob()))

        val v1 = supervisor.validateSpawn("{\"job\": \"job 1\", \"brief\": \"task 1\", \"model\": \"m1\"}") as SpawnValidation.Valid
        val v2 = supervisor.validateSpawn("{\"job\": \"job 2\", \"brief\": \"task 2\", \"model\": \"m1\"}") as SpawnValidation.Valid

        val r1 = supervisor.executeSpawn(v1.brief, v1.entry, v1.skill)
        val r2 = supervisor.executeSpawn(v2.brief, v2.entry, v2.skill)

        val id1 = json.parseToJsonElement(r1.json).jsonObject["worker_id"]?.jsonPrimitive?.content!!
        val id2 = json.parseToJsonElement(r2.json).jsonObject["worker_id"]?.jsonPrimitive?.content!!

        // Both running concurrently
        assertTrue(supervisor.hasLiveWorkers())
        assertTrue(supervisor.hasLiveCloudWorker())

        gate1.complete(Unit)
        gate2.complete(Unit)

        supervisor.joinAll()

        assertFalse(supervisor.hasLiveWorkers())
        assertFalse(supervisor.hasLiveCloudWorker())

        val w1 = store.loadWorker(id1)
        val w2 = store.loadWorker(id2)
        assertNotNull(w1?.envelope)
        assertNotNull(w2?.envelope)
        assertEquals(RunPhase.Done, w1?.state)
        assertEquals(RunPhase.Done, w2?.state)

        assertEquals(2, usageReceipts.get())
        assertEquals(320L, totalPromptTokens.get())
        assertEquals(120L, totalCompletionTokens.get())
    }

    @Test
    fun completionHold_holdsTurnUntilWorkerCompletes() = runBlocking {
        val config = cloudConfig("c1")
        val store = WorkerSessionStore.inMemory()
        val gate = CompletableDeferred<Unit>()

        val services = testServices(
            workerStore = store,
            configs = listOf(config),
            clientFactory = { _, _ -> ControllableClient(gate) },
        )
        val supervisor = SubagentSupervisor(services, CoroutineScope(SupervisorJob()))

        val v1 = supervisor.validateSpawn("{\"job\": \"slow task\", \"brief\": \"take time\", \"model\": \"m1\"}") as SpawnValidation.Valid
        val r1 = supervisor.executeSpawn(v1.brief, v1.entry, v1.skill)
        val id1 = json.parseToJsonElement(r1.json).jsonObject["worker_id"]?.jsonPrimitive?.content!!

        assertTrue(supervisor.hasLiveWorkers())

        gate.complete(Unit)

        supervisor.joinAll()
        val events = supervisor.drainUndeliveredResults("test-workspace")
        assertEquals(1, events.size)
        assertEquals(SubagentContext.RESULT_KIND, events[0].internalContext?.kind)
        assertTrue(events[0].internalContext?.content?.contains(id1) == true)

        assertFalse(supervisor.hasLiveWorkers())
        supervisor.joinAll()
    }

    @Test
    fun pauseAndResume_relaunchPausedFromTranscript() = runBlocking {
        val config = cloudConfig("c1")
        val store = WorkerSessionStore.inMemory()
        val gate1 = CompletableDeferred<Unit>()
        val gate2 = CompletableDeferred<Unit>()
        val firstStarted = CompletableDeferred<Unit>()
        var clientCalls = 0

        val services = testServices(
            workerStore = store,
            configs = listOf(config),
            clientFactory = { _, _ ->
                clientCalls++
                if (clientCalls == 1) {
                    ControllableClient(gate1, onStream = { firstStarted.complete(Unit) })
                } else {
                    ControllableClient(gate2)
                }
            },
        )
        val supervisor = SubagentSupervisor(services, CoroutineScope(SupervisorJob()))

        val v1 = supervisor.validateSpawn("{\"job\": \"long worker\", \"brief\": \"pause me\", \"model\": \"m1\"}") as SpawnValidation.Valid
        val r1 = supervisor.executeSpawn(v1.brief, v1.entry, v1.skill)
        val id1 = json.parseToJsonElement(r1.json).jsonObject["worker_id"]?.jsonPrimitive?.content!!

        // Pause a worker that has actually entered its provider call; pausing the
        // lazy job before it starts would cancel it without a pause record.
        withTimeout(3_000) { firstStarted.await() }
        supervisor.pauseAll(RunPauseReason.NetworkLost)
        withTimeout(3_000) {
            supervisor.state.first { list ->
                list.firstOrNull { it.id == id1 }?.state == RunPhase.Paused
            }
        }

        gate1.complete(Unit)

        // Relaunch paused workers
        supervisor.relaunchPaused("test-run")
        gate2.complete(Unit)

        supervisor.joinAll()

        val wFinished = store.loadWorker(id1)
        assertEquals(RunPhase.Done, wFinished?.state)
    }

    @Test
    fun ownerScopedStop_stopsOnlyTargetWorker() = runBlocking {
        val config = cloudConfig("c1")
        val store = WorkerSessionStore.inMemory()
        val gate1 = CompletableDeferred<Unit>()
        val gate2 = CompletableDeferred<Unit>()
        var clientIndex = 0

        val services = testServices(
            workerStore = store,
            configs = listOf(config),
            clientFactory = { _, _ ->
                clientIndex++
                if (clientIndex == 1) ControllableClient(gate1) else ControllableClient(gate2)
            },
        )
        val supervisor = SubagentSupervisor(services, CoroutineScope(SupervisorJob()))

        val v1 = supervisor.validateSpawn("{\"job\": \"worker 1\", \"brief\": \"brief 1\", \"model\": \"m1\"}") as SpawnValidation.Valid
        val v2 = supervisor.validateSpawn("{\"job\": \"worker 2\", \"brief\": \"brief 2\", \"model\": \"m1\"}") as SpawnValidation.Valid

        val r1 = supervisor.executeSpawn(v1.brief, v1.entry, v1.skill)
        val r2 = supervisor.executeSpawn(v2.brief, v2.entry, v2.skill)

        val id1 = json.parseToJsonElement(r1.json).jsonObject["worker_id"]?.jsonPrimitive?.content!!
        val id2 = json.parseToJsonElement(r2.json).jsonObject["worker_id"]?.jsonPrimitive?.content!!

        // Stop only worker 1
        supervisor.stop(id1)

        withTimeout(3_000) {
            supervisor.state.first { list ->
                val w1 = list.firstOrNull { it.id == id1 }
                w1?.state == RunPhase.Stopped
            }
        }

        // Worker 2 is still running
        val w2Current = supervisor.state.value.first { it.id == id2 }
        assertEquals(RunPhase.Running, w2Current.state)

        gate1.complete(Unit)
        gate2.complete(Unit)

        supervisor.joinAll()

        val w1Final = store.loadWorker(id1)
        val w2Final = store.loadWorker(id2)
        assertEquals(RunPhase.Stopped, w1Final?.state)
        assertEquals(RunPhase.Done, w2Final?.state)
    }

    @Test
    fun restoreAndUndoGuard_hasLiveWorkersReflectsLifecycle() = runBlocking {
        val local = localConfig("l1")
        val cloud = cloudConfig("c1")
        val store = WorkerSessionStore.inMemory()
        val gate = CompletableDeferred<Unit>()

        val services = testServices(
            workerStore = store,
            configs = listOf(local, cloud),
            clientFactory = { _, _ -> ControllableClient(gate) },
            coordinatorConfig = local,
        )
        val supervisor = SubagentSupervisor(services, CoroutineScope(SupervisorJob()))

        assertFalse(supervisor.hasLiveWorkers())
        assertFalse(supervisor.hasLiveCloudWorker())

        // Spawn a cloud worker while coordinator is local
        val v = supervisor.validateSpawn("{\"job\": \"cloud worker\", \"brief\": \"do work\", \"model\": \"m2\"}") as SpawnValidation.Valid
        supervisor.executeSpawn(v.brief, v.entry, v.skill)

        // Live workers active -> restore/undo would be refused
        assertTrue(supervisor.hasLiveWorkers())
        // Live cloud worker active -> triggers pause on connectivity lost even if coordinator is local
        assertTrue(supervisor.hasLiveCloudWorker())

        gate.complete(Unit)
        supervisor.joinAll()

        assertFalse(supervisor.hasLiveWorkers())
        assertFalse(supervisor.hasLiveCloudWorker())
    }

    @Test
    fun workerCannotRunTheShellThroughACustomTool() = runBlocking {
        val config = cloudConfig("c1")
        val store = WorkerSessionStore.inMemory()
        var turn = 0
        val client = object : ProviderClient {
            override suspend fun listModels(): List<ModelInfo> = emptyList()
            override suspend fun testConnection(): TestResult = TestResult(true, "ok")
            override suspend fun streamAgent(
                request: AgentRequest,
                onReasoning: (String) -> Unit,
                onDelta: (String) -> Unit,
            ): AgentResponse {
                turn++
                return if (turn == 1) {
                    AgentResponse(
                        text = "",
                        toolCalls = listOf(
                            AgentToolCall("tc-1", "run_command", """{"command":"pytest -q"}"""),
                        ),
                    )
                } else {
                    AgentResponse(
                        text = "Summary: Tests passed.\nFindings:\n- pytest passed\nOpen questions: none",
                        toolCalls = emptyList(),
                    )
                }
            }
        }
        var executed = false
        val runCommandDef = AgentToolDefinition(
            name = "run_command",
            description = "Run a shell command",
            parameters = buildJsonObject { put("type", "object") },
        )
        val services = testServices(
            workerStore = store,
            configs = listOf(config),
            clientFactory = { _, _ -> client },
            extraTools = listOf(runCommandDef),
            readAutonomyMode = { AutonomyMode.Yolo },
            customPrepareTool = { _, call ->
                if (call.name == "run_command") {
                    PreparedAgentTool(
                        call = call,
                        approval = null,
                        resultContentLimitBytes = 4096,
                        effect = AgentToolEffect.ForegroundCommand,
                    ) {
                        executed = true
                        AgentToolResult(
                            callId = call.id,
                            name = call.name,
                            content = """{"exit_code":0,"sync":"synced"}""",
                            error = false,
                            summary = "Ran pytest -q",
                        )
                    }
                } else null
            },
        )
        val supervisor = SubagentSupervisor(services, CoroutineScope(SupervisorJob()))
        val v = supervisor.validateSpawn("""{"job":"run tests","brief":"run pytest","model":"m1"}""") as SpawnValidation.Valid
        val spawned = supervisor.executeSpawn(v.brief, v.entry, v.skill)
        val workerId = json.parseToJsonElement(spawned.json).jsonObject["worker_id"]?.jsonPrimitive?.content!!

        supervisor.joinAll()

        val worker = store.loadWorker(workerId)!!
        assertEquals(RunPhase.Done, worker.state)
        val envelope = ResultEnvelope.fromJson(worker.envelope!!).jsonObject
        val commands = envelope["verified"]!!.jsonObject["commands"]!!.jsonArray
        assertFalse(executed)
        assertTrue(commands.isEmpty())
        val result = store.loadTranscript(workerId).messages.flatMap { it.toolResults }.single()
        assertTrue(result.error)
        assertTrue(result.content.contains("worker_shell_scope_unavailable"))
    }
}
