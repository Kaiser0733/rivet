package com.kaiser.rivet.chat

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.RunPhase
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.ProviderStore
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.storage.SubagentPoolStore
import com.kaiser.rivet.subagent.PoolEntry
import com.kaiser.rivet.subagent.SubagentPoolState
import com.kaiser.rivet.subagent.WorkerRecord
import com.kaiser.rivet.subagent.WorkerSessionStore
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class AuditCoordinatorStabilityJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val models = mutableListOf<ChatViewModel>()

    @Before fun setup() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app.deleteDatabase("coding-sessions.db")
        app.deleteDatabase("worker-sessions.db")
        app.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit().clear().commit()
        AgentSessionStore(app).clear()
    }

    @After fun cleanup() = runBlocking {
        models.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
        models.map { it.runRegistry }.distinct().forEach { it.scope.coroutineContext[Job]?.cancelAndJoin() }
        models.clear()
        Dispatchers.resetMain()
    }

    private suspend fun await(vm: ChatViewModel, predicate: (ChatUiState) -> Boolean): ChatUiState =
        withTimeout(15_000) { vm.uiState.first(predicate) }

    private suspend fun registerProject(authority: String): Pair<android.net.Uri, TestDocumentsProvider> {
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "root")
        val provider = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(
            ProviderInfo().apply {
                this.authority = authority
                exported = true
                grantUriPermissions = true
                readPermission = "android.permission.MANAGE_DOCUMENTS"
                writePermission = readPermission
            },
        ).get()
        WorkspaceSelection(app).select(
            tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
        )
        return tree to provider
    }

    // #2: Reopening chat A while B also ran must not falsely mark A's live pending tool interrupted.
    @Test fun recreatingViewModelWhileAnotherChatIsNewestLiveRunDoesNotCorruptPendingToolOfSelectedChat() = runBlocking<Unit> {
        val (tree, _) = registerProject("com.kaiser.rivet.audit2-recreate")
        val sessions = CodingSessions(app)
        val chatA = requireNotNull(sessions.create(tree.toString()).id)
        val chatB = requireNotNull(sessions.create(null).id)
        sessions.clearAutoTitle(chatA)
        sessions.clearAutoTitle(chatB)
        sessions.select(chatA)

        val releaseB = CompletableDeferred<Unit>()
        val startedB = CompletableDeferred<Unit>()
        val config = ProviderConfig("p", ProviderType.OpenAi, "Test", "https://example.invalid/v1", "m")
        val source = ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "key") }
        val client = object : ProviderClient {
            override suspend fun listModels(): List<ModelInfo> = emptyList()
            override suspend fun testConnection() = TestResult(true, "ok")
            override suspend fun streamAgent(
                request: AgentRequest,
                onReasoning: (String) -> Unit,
                onDelta: (String) -> Unit,
            ): AgentResponse {
                val prompt = request.messages.lastOrNull { it.role == AgentRole.User }?.text.orEmpty()
                if (prompt == "Task B") {
                    startedB.complete(Unit)
                    releaseB.await()
                    return AgentResponse(text = "Done B")
                }
                return if (request.messages.none { it.role == AgentRole.Tool }) {
                    AgentResponse(toolCalls = listOf(AgentToolCall("create-a", "create_file", """{"path":"A.kt"}""")))
                } else {
                    AgentResponse(text = "Done A")
                }
            }
        }

        val registry = SessionRunRegistry(app)
        val firstVm = ChatViewModel(app, sessions, source, { _, _ -> client }, runRegistry = registry)
            .also { models += it }
        await(firstVm) { it.ready && !it.projectLoading && it.currentSessionId == chatA }

        // Start chat A and hold it at pending tool approval (assistant tool_call is persisted in SQLite).
        assertTrue(firstVm.send("Task A"))
        val approval = await(firstVm) { it.pendingApproval?.call?.id == "create-a" }.pendingApproval!!

        // Switch to chat B and start B so runRegistry.lastRun points to B.
        firstVm.resumeSession(chatB)
        await(firstVm) { it.currentSessionId == chatB }
        assertTrue(firstVm.send("Task B"))
        withTimeout(5_000) { startedB.await() }

        // Switch back to A so SQLite active_session is A while B remains lastRun.
        firstVm.resumeSession(chatA)
        await(firstVm) { it.currentSessionId == chatA }

        // Recreate ChatViewModel sharing the same process registry.
        firstVm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
        val recreated = ChatViewModel(app, sessions, source, { _, _ -> client }, runRegistry = registry)
            .also { models += it }
        await(recreated) { it.ready && it.currentSessionId == chatA && it.pendingApproval != null }

        // Approving A's live tool call must persist cleanly without "Session event prefix changed".
        recreated.approve(approval.approvalToken)
        val doneA = await(recreated) { !it.streaming && it.currentSessionId == chatA }
        assertNull("Live chat A must not fail after recreation: ${doneA.error}", doneA.error)
        assertEquals("Done A", doneA.messages.lastOrNull()?.text)
        val storedA = sessions.load(chatA)
        assertFalse(storedA.interrupted)
        assertTrue(storedA.messages.flatMap { it.toolResults }.none { "\"interrupted\"" in it.content })

        releaseB.complete(Unit)
        withTimeout(5_000) { registry.activeRuns.first { chatB !in it } }
    }

    // #2: Deleting chat C while falling back to live chat A (not lastRun) must not repair A.
    @Test fun deletingAnotherChatFallingBackToLiveChatWithPendingToolDoesNotRepairIt() = runBlocking<Unit> {
        val (tree, _) = registerProject("com.kaiser.rivet.audit2-delete")
        val sessions = CodingSessions(app)
        val chatA = requireNotNull(sessions.create(tree.toString()).id)
        val chatB = requireNotNull(sessions.create(null).id)
        val chatC = requireNotNull(sessions.create(null).id)
        listOf(chatA, chatB, chatC).forEach { sessions.clearAutoTitle(it) }
        sessions.select(chatA)

        val releaseB = CompletableDeferred<Unit>()
        val startedB = CompletableDeferred<Unit>()
        val config = ProviderConfig("p", ProviderType.OpenAi, "Test", "https://example.invalid/v1", "m")
        val source = ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "key") }
        val client = object : ProviderClient {
            override suspend fun listModels(): List<ModelInfo> = emptyList()
            override suspend fun testConnection() = TestResult(true, "ok")
            override suspend fun streamAgent(
                request: AgentRequest,
                onReasoning: (String) -> Unit,
                onDelta: (String) -> Unit,
            ): AgentResponse {
                val prompt = request.messages.lastOrNull { it.role == AgentRole.User }?.text.orEmpty()
                if (prompt == "Task B") {
                    startedB.complete(Unit)
                    releaseB.await()
                    return AgentResponse(text = "Done B")
                }
                return if (request.messages.none { it.role == AgentRole.Tool }) {
                    AgentResponse(toolCalls = listOf(AgentToolCall("create-a", "create_file", """{"path":"A.kt"}""")))
                } else {
                    AgentResponse(text = "Done A")
                }
            }
        }

        val registry = SessionRunRegistry(app)
        val vm = ChatViewModel(app, sessions, source, { _, _ -> client }, runRegistry = registry)
            .also { models += it }
        await(vm) { it.ready && !it.projectLoading && it.currentSessionId == chatA }

        // Start B first, then start A so A has the newest updated_at? No: we want B to be lastRun
        // AND A to have higher updated_at than B so deleting active C falls back to A.
        assertTrue(vm.send("Task A"))
        val approval = await(vm) { it.pendingApproval?.call?.id == "create-a" }.pendingApproval!!

        vm.resumeSession(chatB)
        await(vm) { it.currentSessionId == chatB }
        assertTrue(vm.send("Task B"))
        withTimeout(5_000) { startedB.await() }

        // Bump A's updated_at above B so delete(chatC) falls back to chatA while lastRun is chatB.
        sessions.withAlarmDatabase { db ->
            db.execSQL("UPDATE sessions SET updated_at=? WHERE id=?", arrayOf(System.currentTimeMillis() + 60_000L, chatA))
        }
        vm.resumeSession(chatC)
        await(vm) { it.currentSessionId == chatC }

        vm.deleteSession(chatC)
        await(vm) { it.currentSessionId == chatA }

        vm.approve(approval.approvalToken)
        val doneA = await(vm) { !it.streaming && it.currentSessionId == chatA }
        assertNull("Fallback to live chat A after deleting C must not corrupt A: ${doneA.error}", doneA.error)
        assertEquals("Done A", doneA.messages.lastOrNull()?.text)

        releaseB.complete(Unit)
        withTimeout(5_000) { registry.activeRuns.first { chatB !in it } }
    }

    // #6: Stopping a queued local turn must clear interrupted status durably before reopening.
    @Test fun stoppingQueuedLocalTurnClearsInterruptedFlagAfterReopen() = runBlocking<Unit> {
        val sessions = CodingSessions(app)
        val first = requireNotNull(sessions.load().id)
        val other = requireNotNull(sessions.create(null).id)
        sessions.clearAutoTitle(first)
        sessions.clearAutoTitle(other)
        sessions.select(first)

        val release = CompletableDeferred<Unit>()
        val entered = Channel<Unit>(Channel.UNLIMITED)
        val config = ProviderConfig("local", ProviderType.Local, "Local", "local://test", "local-test")
        val source = ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "") }
        val provider = object : ProviderClient {
            override suspend fun listModels(): List<ModelInfo> = emptyList()
            override suspend fun testConnection() = TestResult(true, "ok")
            override suspend fun streamAgent(
                request: AgentRequest,
                onReasoning: (String) -> Unit,
                onDelta: (String) -> Unit,
            ): AgentResponse {
                entered.trySend(Unit)
                if (request.messages.any { it.text == "First local" }) release.await()
                return AgentResponse(text = "Done")
            }
        }

        val vm = ChatViewModel(app, sessions, source, { _, _ -> provider }).also { models += it }
        await(vm) { it.ready && it.currentSessionId == first }
        assertTrue(vm.send("First local"))
        withTimeout(5_000) { entered.receive() }

        vm.resumeSession(other)
        await(vm) { it.currentSessionId == other }
        assertTrue(vm.send("Second local"))
        await(vm) { it.activity == "Waiting for the local model…" }
        // Wait until the background persist in enqueueLocalTurn wrote the user bubble.
        withTimeout(5_000) {
            while (sessions.recent(other).none { it.text == "Second local" }) delay(10)
        }

        vm.stop()
        await(vm) { !it.streaming && it.notice == "Stopped before the queued turn started." }
        delay(100)

        val reopened = CodingSessions(app).load(other)
        assertTrue("Queued prompt should remain in transcript", reopened.messages.any { it.text == "Second local" })
        assertFalse("Stopped queued local turn must not reopen as interrupted", reopened.interrupted)

        release.complete(Unit)
        withTimeout(5_000) { vm.runRegistry.activeRuns.first { first !in it } }
    }

    // #7: Worker records must survive if database deletion fails or is blocked.
    @Test fun failedSessionDeleteDoesNotDeleteWorkerRecords() = runBlocking {
        val sessions = CodingSessions(app)
        val victim = requireNotNull(sessions.create(null).id)
        val workerStore = WorkerSessionStore.inMemory()
        val worker = WorkerRecord(
            id = "w-keep", runId = "run-1", parentSessionId = victim, workspaceId = "tree",
            job = "Inspect", brief = "Inspect", configId = "p", model = "m", state = RunPhase.Done,
        )
        workerStore.saveWorker(worker)

        val config = ProviderConfig("p", ProviderType.OpenAi, "Test", "https://example.invalid/v1", "m")
        val vm = ChatViewModel(
            app = app,
            sessionPersistence = sessions,
            providerSource = ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "key") },
            clientFactory = { _, _ ->
                object : ProviderClient {
                    override suspend fun listModels() = emptyList<ModelInfo>()
                    override suspend fun testConnection() = TestResult(true, "ok")
                    override suspend fun streamAgent(r: AgentRequest, onR: (String) -> Unit, onD: (String) -> Unit) =
                        AgentResponse("ok")
                }
            },
            workerStore = workerStore,
        ).also { models += it }
        await(vm) { it.ready && it.currentSessionId == victim }

        // Abort SQLite deletion of sessions via trigger.
        sessions.withAlarmDatabase { db ->
            db.execSQL(
                "CREATE TRIGGER abort_session_delete BEFORE DELETE ON sessions " +
                    "WHEN OLD.id = '$victim' BEGIN SELECT RAISE(ABORT, 'delete blocked'); END",
            )
        }
        try {
            vm.deleteSession(victim)
            await(vm) { it.error != null }
            assertTrue("Session survived aborted delete", sessions.list().any { it.id == victim })
            assertNotNull(
                "Worker record must survive when session deletion fails",
                workerStore.loadWorker(worker.id),
            )
        } finally {
            sessions.withAlarmDatabase { db -> db.execSQL("DROP TRIGGER IF EXISTS abort_session_delete") }
        }
    }

    // #11 (coordinator half): Initial turn uses single-pass directory enumeration instead of 4x per-candidate probes.
    @Test fun coordinatorBoundsProjectInstructionQueriesBeforeFirstModelRequest() = runBlocking {
        val (tree, docs) = registerProject("com.kaiser.rivet.audit11-coord")
        docs.nodes["agents"] = TestDocumentsProvider.Node(
            "AGENTS.md", "root", false,
            File.createTempFile("agents", ".md", app.cacheDir).apply { writeText("Keep answers brief.") },
        )
        val sessions = CodingSessions(app)
        val id = requireNotNull(sessions.create(tree.toString()).id)
        sessions.clearAutoTitle(id)

        val queriesAtFirstRequest = AtomicInteger(-1)
        val config = ProviderConfig("p", ProviderType.OpenAi, "Test", "https://example.invalid/v1", "m")
        val client = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "ok")
            override suspend fun streamAgent(
                request: AgentRequest,
                onReasoning: (String) -> Unit,
                onDelta: (String) -> Unit,
            ): AgentResponse {
                queriesAtFirstRequest.compareAndSet(-1, docs.childQueries)
                return AgentResponse("Brief reply")
            }
        }

        val vm = ChatViewModel(
            app, sessions,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "key") },
            { _, _ -> client },
        ).also { models += it }
        await(vm) { it.ready && !it.projectLoading && it.projectIdentity == tree.toString() }

        docs.childQueries = 0
        assertTrue(vm.send("Hello project"))
        await(vm) { !it.streaming && it.messages.lastOrNull()?.text == "Brief reply" }

        // Single-pass directory enumeration reduces the two root instruction passes from 8 child queries
        // down to 2 (plus 2 project state checks = 4 total, versus 10 before the fix).
        assertTrue(
            "Expected at most 4 root child queries before first request (was 10 before #11), got ${queriesAtFirstRequest.get()}",
            queriesAtFirstRequest.get() in 1..4,
        )
    }

    // #14: Background subagent workers must survive ViewModelStore clear while process lives.
    @Test fun liveSubagentSurvivesViewModelStoreClearAndDeliversCompletionNotice() = runBlocking {
        val (tree, _) = registerProject("com.kaiser.rivet.audit14-worker")
        val coordinator = ProviderConfig("coord", ProviderType.OpenAi, "Coord", "https://coord.invalid/v1", "m-coord")
        val worker = ProviderConfig("work", ProviderType.OpenAi, "Work", "https://work.invalid/v1", "m-work")
        ProviderStore(app).save(worker)
        SubagentPoolStore(app).save(SubagentPoolState(entries = listOf(PoolEntry(worker.id, worker.model))))

        val runtime = object : ProviderRuntimeSource {
            override suspend fun load() = ProviderRuntimeResult.Ready(coordinator, "key")
            override suspend fun loadFor(configId: String) = ProviderRuntimeResult.Ready(worker, "key")
            override suspend fun configs() = listOf(coordinator, worker)
        }
        val workerStarted = CompletableDeferred<Unit>()
        val releaseWorker = CompletableDeferred<Unit>()
        var coordCalls = 0
        val coordClient = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "ok")
            override suspend fun streamAgent(r: AgentRequest, onR: (String) -> Unit, onD: (String) -> Unit): AgentResponse {
                return if (++coordCalls == 1) {
                    AgentResponse(toolCalls = listOf(AgentToolCall(
                        "spawn-1", "spawn_subagent",
                        """{"job":"audit","brief":"Audit module","model":"m1"}""",
                    )))
                } else AgentResponse("Coordinator done")
            }
        }
        val workerClient = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "ok")
            override suspend fun streamAgent(r: AgentRequest, onR: (String) -> Unit, onD: (String) -> Unit): AgentResponse {
                workerStarted.complete(Unit)
                releaseWorker.await()
                return AgentResponse("Worker completed after recreate")
            }
        }

        val sessions = CodingSessions(app)
        val id = requireNotNull(sessions.create(tree.toString()).id)
        sessions.clearAutoTitle(id)
        val registry = SessionRunRegistry(app)

        val firstVm = ChatViewModel(
            app = app,
            sessionPersistence = sessions,
            providerSource = runtime,
            clientFactory = { cfg, _ -> if (cfg.id == worker.id) workerClient else coordClient },
            runRegistry = registry,
        ).also { models += it }

        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = firstVm as T
        }
        assertSame(firstVm, ViewModelProvider(store, factory)[ChatViewModel::class.java])

        await(firstVm) { it.ready && !it.projectLoading && it.currentSessionId == id }
        assertTrue(firstVm.send("Spawn worker"))
        val approval = await(firstVm) { it.pendingApproval?.call?.id == "spawn-1" }.pendingApproval!!
        firstVm.approve(approval.approvalToken)
        withTimeout(10_000) { workerStarted.await() }
        await(firstVm) { !it.streaming && it.messages.any { m -> m.text == "Coordinator done" } }

        // Clear the ViewModelStore (activity/screen teardown while process stays alive).
        store.clear()

        // Recreate ChatViewModel sharing the process registry, then let the worker finish.
        val recreated = ChatViewModel(
            app = app,
            sessionPersistence = sessions,
            providerSource = runtime,
            clientFactory = { cfg, _ -> if (cfg.id == worker.id) workerClient else coordClient },
            runRegistry = registry,
        ).also { models += it }
        await(recreated) { it.ready && it.currentSessionId == id }
        releaseWorker.complete(Unit)

        val updated = await(recreated) { state ->
            state.messages.any { it.internalContext?.content.orEmpty().contains("Subagent · audit") }
        }
        assertTrue(
            "Worker must finish with Done state rather than being cancelled on ViewModel clear",
            recreated.subagents.value.any { it.state == RunPhase.Done } &&
                updated.messages.any { it.internalContext?.content.orEmpty().contains("Worker completed after recreate") ||
                    it.internalContext?.content.orEmpty().contains("Subagent · audit") },
        )
        assertTrue(
            "Worker record should be Done, not Lost/Failed",
            recreated.subagents.value.none { it.state == RunPhase.Failed },
        )
    }

    // #13 (coordinator half): Stop with an uncooperative worker must not hang indefinitely in cleanup.
    @Test fun stopWithUncooperativeWorkerReleasesRunSlotWithinBoundedCleanupTime() = runBlocking<Unit> {
        val (tree, _) = registerProject("com.kaiser.rivet.audit13-stop")
        val coordinator = ProviderConfig("coord", ProviderType.OpenAi, "Coord", "https://coord.invalid/v1", "m-coord")
        val worker = ProviderConfig("work", ProviderType.OpenAi, "Work", "https://work.invalid/v1", "m-work")
        ProviderStore(app).save(worker)
        SubagentPoolStore(app).save(SubagentPoolState(entries = listOf(PoolEntry(worker.id, worker.model))))

        val runtime = object : ProviderRuntimeSource {
            override suspend fun load() = ProviderRuntimeResult.Ready(coordinator, "key")
            override suspend fun loadFor(configId: String) = ProviderRuntimeResult.Ready(worker, "key")
            override suspend fun configs() = listOf(coordinator, worker)
        }
        val workerStarted = CompletableDeferred<Unit>()
        val unstickWorker = CountDownLatch(1)
        val coordHolding = CompletableDeferred<Unit>()
        var coordCalls = 0
        val coordClient = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "ok")
            override suspend fun streamAgent(r: AgentRequest, onR: (String) -> Unit, onD: (String) -> Unit): AgentResponse {
                return if (++coordCalls == 1) {
                    AgentResponse(toolCalls = listOf(AgentToolCall(
                        "spawn-stuck", "spawn_subagent",
                        """{"job":"stuck","brief":"Hold","model":"m1"}""",
                    )))
                } else {
                    coordHolding.await()
                    AgentResponse("unreachable")
                }
            }
        }
        val workerClient = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "ok")
            override suspend fun streamAgent(r: AgentRequest, onR: (String) -> Unit, onD: (String) -> Unit): AgentResponse {
                workerStarted.complete(Unit)
                // Simulate a worker stuck in non-cancellable I/O.
                withContext(NonCancellable + Dispatchers.IO) {
                    unstickWorker.await(15, TimeUnit.SECONDS)
                }
                return AgentResponse("late")
            }
        }

        val sessions = CodingSessions(app)
        val id = requireNotNull(sessions.create(tree.toString()).id)
        sessions.clearAutoTitle(id)
        val vm = ChatViewModel(
            app, sessions, runtime,
            { cfg, _ -> if (cfg.id == worker.id) workerClient else coordClient },
        ).also { models += it }

        try {
            await(vm) { it.ready && !it.projectLoading && it.currentSessionId == id }
            assertTrue(vm.send("Spawn stuck worker"))
            val approval = await(vm) { it.pendingApproval?.call?.id == "spawn-stuck" }.pendingApproval!!
            vm.approve(approval.approvalToken)
            withTimeout(10_000) { workerStarted.await() }

            vm.stop()
            // Before #13 fix, unconditional supervisor.joinAll() hangs until unstickWorker releases (15s).
            withTimeout(5_500) {
                vm.runRegistry.activeRuns.first { id !in it }
            }
        } finally {
            unstickWorker.countDown()
            coordHolding.complete(Unit)
        }
    }

    // #20 (streaming half): Offscreen active chat coalesces streaming preview snapshots and flushes on reattach.
    @Test fun offscreenStreamingCoalescesIntermediateSnapshotsAndFlushesOnReattach() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        try {
            val sessions = CodingSessions(app)
            val chatA = requireNotNull(sessions.create(null).id)
            val chatB = requireNotNull(sessions.create(null).id)
            sessions.clearAutoTitle(chatA)
            sessions.clearAutoTitle(chatB)
            sessions.select(chatA)

            val switchedToB = CompletableDeferred<Unit>()
            val chunksSent = CompletableDeferred<Unit>()
            val finishStream = CompletableDeferred<Unit>()
            val config = ProviderConfig("p", ProviderType.OpenAi, "Test", "https://example.invalid/v1", "m")
            val client = object : ProviderClient {
                override suspend fun listModels() = emptyList<ModelInfo>()
                override suspend fun testConnection() = TestResult(true, "ok")
                override suspend fun streamAgent(
                    request: AgentRequest,
                    onReasoning: (String) -> Unit,
                    onDelta: (String) -> Unit,
                ): AgentResponse {
                    onDelta("start ")
                    switchedToB.await()
                    repeat(5) { i ->
                        delay(95)
                        onReasoning("think-$i ")
                        onDelta("chunk-$i ")
                    }
                    chunksSent.complete(Unit)
                    finishStream.await()
                    return AgentResponse("start chunk-0 chunk-1 chunk-2 chunk-3 chunk-4 ")
                }
            }

            val vm = ChatViewModel(
                app, sessions,
                ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "key") },
                { _, _ -> client },
            ).also { models += it }

            await(vm) { it.ready && it.currentSessionId == chatA }
            assertTrue(vm.send("Stream while offscreen"))
            await(vm) { it.streamingText == "start " }
            val ownerA = requireNotNull(vm.runRegistry.activeRuns.value[chatA])

            // Switch to chat B so chat A is offscreen.
            vm.resumeSession(chatB)
            await(vm) { it.currentSessionId == chatB }

            var offscreenTextUpdates = 0
            var offscreenReasoningUpdates = 0
            val collector = launch(main) {
                var lastText = ownerA.value.streamingText
                var lastReasoning = ownerA.value.streamingReasoning
                ownerA.projection.collect { state ->
                    if (state.streamingText != lastText) {
                        offscreenTextUpdates++
                        lastText = state.streamingText
                    }
                    if (state.streamingReasoning != lastReasoning) {
                        offscreenReasoningUpdates++
                        lastReasoning = state.streamingReasoning
                    }
                }
            }

            switchedToB.complete(Unit)
            withTimeout(10_000) { chunksSent.await() }
            delay(50)
            collector.cancelAndJoin()

            assertEquals("Offscreen chat must not copy/publish intermediate streamingText", 0, offscreenTextUpdates)
            assertEquals("Offscreen chat must not copy/publish intermediate streamingReasoning", 0, offscreenReasoningUpdates)

            // Reattaching to chat A must immediately flush the accumulated preview.
            vm.resumeSession(chatA)
            val reattached = await(vm) { it.currentSessionId == chatA && "chunk-4" in it.streamingText }
            assertTrue("Reattached chat A should immediately show accumulated reasoning", "think-4" in reattached.streamingReasoning)

            finishStream.complete(Unit)
            val done = await(vm) { it.currentSessionId == chatA && !it.streaming }
            assertEquals("start chunk-0 chunk-1 chunk-2 chunk-3 chunk-4 ", done.messages.lastOrNull()?.text)
        } finally {
            models.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
            models.map { it.runRegistry }.distinct().forEach { it.scope.coroutineContext[Job]?.cancelAndJoin() }
            models.clear()
            Dispatchers.resetMain()
            main.close()
        }
    }
}
