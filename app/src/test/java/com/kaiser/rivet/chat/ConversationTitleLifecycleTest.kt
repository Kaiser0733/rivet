package com.kaiser.rivet.chat

import android.app.Application
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import org.robolectric.Robolectric
import com.kaiser.rivet.agent.RuntimeSnapshot
import com.kaiser.rivet.agent.validatedContext
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.provider.*
import com.kaiser.rivet.storage.AgentSessionPersistence
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class ConversationTitleLifecycleTest {
    private val models = mutableListOf<ChatViewModel>()
    private fun newChatViewModel(app: Application, sessionPersistence: AgentSessionPersistence,
                                 providerSource: ProviderRuntimeSource,
                                 clientFactory: (ProviderConfig, String) -> ProviderClient) =
        ChatViewModel(app, sessionPersistence, providerSource, clientFactory).also { models += it }

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val config = ProviderConfig("p", ProviderType.OpenAi, "Provider",
        "https://example.invalid/v1", "model", ReasoningLevel.High)

    @Before fun setup() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app.deleteDatabase("coding-sessions.db")
        app.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit().clear().commit()
        AgentSessionStore(app).clear()
    }
    @After fun cleanup() = runBlocking {
        models.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
        models.forEach { it.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin() }
        models.clear()
        Dispatchers.resetMain()
    }

    private suspend fun storedConversation(store: CodingSessions, id: String): List<AgentMessage> {
        val messages = store.load(id).messages
        val contexts = messages.mapNotNull { it.validatedContext()?.kind }
        val visible = messages.filter { it.internalContext == null }
        val userTurns = visible.count { it.role == com.kaiser.rivet.agent.AgentRole.User }
        val timeFacts = contexts.count { it == com.kaiser.rivet.agent.TimeContext.KIND }
        assertEquals(1, contexts.count { it == RuntimeSnapshot.KIND })
        assertTrue("Clock data is bounded to at most one observation per admitted turn", timeFacts in 1..userTurns)
        assertTrue(contexts.count { it == com.kaiser.rivet.agent.SkillContext.KIND } <= 1)
        assertTrue("The title must not add a visible or hidden transcript event", contexts.all {
            it == RuntimeSnapshot.KIND || it == com.kaiser.rivet.agent.TimeContext.KIND ||
                it == com.kaiser.rivet.agent.SkillContext.KIND
        })
        assertEquals(messages.size, store.fullEventCount(id))
        return visible
    }

    @Test fun firstSuccessfulTurnTitlesNewConversationWithoutChangingEvents() = runBlocking {
        val requests = mutableListOf<AgentRequest>()
        val store = CodingSessions(app)
        val client = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "ok")
            override suspend fun streamAgent(
                request: AgentRequest,
                onReasoning: (String) -> Unit,
                onDelta: (String) -> Unit,
            ): AgentResponse {
                requests += request
                return when {
                    request.tools.isEmpty() -> AgentResponse("Fix Login Crash", usage = AgentUsage(12, 3))
                    requests.size == 1 -> AgentResponse("Here is the fix.")
                    else -> AgentResponse("You're welcome.")
                }
            }
        }
        val vm = newChatViewModel(app, store,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "key") }, { _, _ -> client })
        withTimeout(5000) { vm.uiState.first { it.ready && !it.projectLoading } }
        val oldId = vm.uiState.value.currentSessionId
        vm.newSession()
        val id = withTimeout(5000) { vm.uiState.first { it.currentSessionId != oldId } }.currentSessionId!!
        assertTrue(vm.send("Fix the login crash"))
        withTimeout(5000) { vm.uiState.first { it.currentSessionTitle == "Fix Login Crash" } }
        assertEquals(2, requests.size)
        assertTrue(requests[1].tools.isEmpty())
        assertEquals(ReasoningLevel.Default, requests[1].reasoning)
        assertEquals(config.model, requests[1].model)
        assertEquals(listOf("Fix the login crash", "Here is the fix."), storedConversation(store, id).map { it.text })
        assertTrue(vm.send("Thanks"))
        withTimeout(5000) { vm.uiState.first { !it.streaming && it.acceptedMessageCount == 2L } }
        assertEquals(3, requests.size)
        assertEquals(AgentMessage.assistant("You're welcome."), storedConversation(store, id).last())
    }

    @Test fun aFollowUpDuringFirstTurnCleanupRunsOnceAndKeepsTheGeneratedTitle() = runBlocking {
        val finishFirst = CompletableDeferred<Unit>()
        val (vm, store) = conversation { request ->
            when {
                request.tools.isEmpty() -> AgentResponse("Fix Login Crash")
                request.messages.last().text == "Fix the login crash" -> {
                    finishFirst.await()
                    AgentResponse("Here is the fix.")
                }
                else -> AgentResponse("You're welcome.")
            }
        }
        val id = vm.uiState.value.currentSessionId!!
        vm.send("Fix the login crash")
        val first = requireNotNull(vm.runRegistry.active.value)
        launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            withTimeout(5_000) {
                first.projection.first { it.turnStartedWallClock == null }
            }
            assertSame("the first turn still owns the slot during cleanup", first, vm.runRegistry.active.value)
            assertTrue(vm.send("Thanks"))
        }
        finishFirst.complete(Unit)

        withTimeout(5_000) {
            vm.uiState.first {
                !it.streaming && it.currentSessionTitle == "Fix Login Crash" &&
                    it.messages.lastOrNull()?.text == "You're welcome."
            }
        }
        assertEquals(listOf("Fix the login crash", "Here is the fix.", "Thanks", "You're welcome."),
            storedConversation(store, id).map { it.text })
    }

    @Test fun queuedFollowUpAcknowledgesTheDraftBeforeItEntersTheTranscript() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val (vm, store) = conversation { request ->
            when {
                request.tools.isEmpty() -> AgentResponse("Fix Login Crash")
                request.messages.last().text == "Fix the login crash" -> {
                    started.complete(Unit)
                    finish.await()
                    AgentResponse("Here is the fix.")
                }
                else -> AgentResponse("You're welcome.")
            }
        }
        val id = requireNotNull(vm.uiState.value.currentSessionId)
        assertTrue(vm.send("Fix the login crash"))
        try {
            withTimeout(10_000) { started.await() }
            assertTrue(vm.send("Thanks"))
            val queued = withTimeout(10_000) { vm.uiState.first { it.composerAckCount == 2L } }
            assertEquals(listOf("Thanks"), store.composerInbox(id).map { it.message.text })
            assertEquals("only the first prompt is visible", 1L, queued.acceptedMessageCount)
        } finally {
            finish.complete(Unit)
        }
        val completed = withTimeout(10_000) { vm.uiState.first {
            !it.streaming && it.messages.lastOrNull()?.text == "You're welcome."
        } }
        assertEquals(2L, completed.acceptedMessageCount)
        assertEquals(2L, completed.composerAckCount)
    }

    private suspend fun conversation(stream: suspend (AgentRequest) -> AgentResponse): Pair<ChatViewModel, CodingSessions> {
        val store = CodingSessions(app)
        val client = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "ok")
            override suspend fun streamAgent(
                request: AgentRequest,
                onReasoning: (String) -> Unit,
                onDelta: (String) -> Unit,
            ) = stream(request)
        }
        val vm = newChatViewModel(app, store,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "key") }, { _, _ -> client })
        withTimeout(15_000) { vm.uiState.first { it.ready && !it.projectLoading } }
        val previous = vm.uiState.value.currentSessionId
        vm.newSession()
        withTimeout(15_000) { vm.uiState.first { it.currentSessionId != previous } }
        return vm to store
    }

    // A title request can fail (timeout, network). The chat must not stay "New session" for
    // good, and a failing turn must not spend a title call: the marker stays pending until a
    // finished turn gets a usable title.
    @Test fun aFailedTitleRequestLeavesTheMarkerForTheNextFinishedTurn() = runBlocking {
        val titleAttempted = CompletableDeferred<Unit>()
        var calls = 0
        val (vm, store) = conversation {
            when (++calls) {
                1 -> AgentResponse("Done")
                2 -> { titleAttempted.complete(Unit); throw ProviderError.Timeout("socket") }
                3 -> AgentResponse("Done")
                else -> AgentResponse("Fix Login Crash")
            }
        }
        val id = vm.uiState.value.currentSessionId!!

        vm.send("Fix the login crash")
        withTimeout(5_000) { vm.uiState.first { !it.streaming && it.acceptedMessageCount == 1L } }
        withTimeout(5_000) { titleAttempted.await() }

        assertEquals("the failed title must not invent a name", "New session", vm.uiState.value.currentSessionTitle)
        assertTrue("the marker stays pending so a later turn can title",
            store.hasPendingAutoTitle(id))

        vm.send("Thanks")
        withTimeout(5_000) { vm.uiState.first { it.currentSessionTitle == "Fix Login Crash" } }
        assertEquals("Fix Login Crash", store.list().first { it.id == id }.title)
        assertFalse("the marker is spent once a title lands", store.hasPendingAutoTitle(id))
    }

    @Test fun manualRenameWinsWhileTitleRequestIsInFlight() = runBlocking {
        val titleStarted = CompletableDeferred<Unit>()
        val titleAnswer = CompletableDeferred<String>()
        var calls = 0
        val (vm, store) = conversation {
            if (++calls == 1) AgentResponse("Done") else {
                titleStarted.complete(Unit)
                AgentResponse(titleAnswer.await())
            }
        }
        vm.send("Fix it")
        withTimeout(5000) { titleStarted.await() }
        delay(50)
        val id = vm.uiState.value.currentSessionId!!
        vm.renameSession(id, "My chosen title")
        withTimeout(5000) { vm.uiState.first { it.currentSessionTitle == "My chosen title" } }
        titleAnswer.complete("Generated Title")
        withTimeout(5000) { vm.uiState.first { it.usage?.titleRequests == 1 } }
        assertEquals("My chosen title", store.load().title)
        assertEquals(2, calls)
    }

    @Test fun titleProviderFailureAndInvalidOutputNeverFailCodingTurn() = runBlocking {
        for (invalid in listOf<String?>(null, "", "{\"title\":\"bad\"}")) {
            // Each case needs its own store. The previous case leaves the auto-title marker
            // pending on its session, and a fresh ChatViewModel retries a pending title at
            // startup (ChatViewModel.kt:311-326), which would spend this case's first provider
            // call and hand the invalid response to the coding turn instead of the title one.
            app.deleteDatabase("coding-sessions.db")
            AgentSessionStore(app).clear()
            val done = CompletableDeferred<Unit>()
            var calls = 0
            val (vm, store) = conversation {
                if (++calls == 1) AgentResponse("Done") else {
                    done.complete(Unit)
                    if (invalid == null) throw ProviderError.Forbidden()
                    AgentResponse(invalid)
                }
            }
            vm.send("Fix it")
            withTimeout(5000) { done.await() }
            delay(50)
            assertNull(vm.uiState.value.error)
            assertEquals("New session", store.load().title)
            val id = requireNotNull(vm.uiState.value.currentSessionId)
            assertEquals(listOf("Fix it", "Done"), storedConversation(store, id).map { it.text })
            assertEquals(2, calls)
        }
    }

    @Test fun cancelledTurnNeverStartsTitleRequestButTheNextCompletedTurnDoes() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var calls = 0
        var titleCalls = 0
        val (vm, store) = conversation { request ->
            val number = ++calls
            if (request.tools.isEmpty()) {
                titleCalls++
                AgentResponse("Fix It")
            } else {
                if (number == 1) { started.complete(Unit); awaitCancellation() }
                AgentResponse("Done")
            }
        }
        vm.send("Fix it")
        withTimeout(5000) { started.await() }
        assertEquals(1, calls)
        val first = requireNotNull(vm.runRegistry.active.value)
        launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            withTimeout(5_000) { first.projection.first { !it.streaming } }
            assertSame("Stop has published, but cleanup still owns the turn", first, vm.runRegistry.active.value)
            assertEquals(0, titleCalls)
            assertTrue(vm.send("Try again"))
        }
        vm.cancel()
        withTimeout(5_000) { vm.uiState.first {
            !it.streaming && it.acceptedMessageCount == 2L && it.currentSessionTitle == "Fix It"
        } }
        assertEquals(3, calls)
        assertEquals(1, titleCalls)
        val persisted = store.load()
        assertEquals("Fix It", persisted.title)
        assertEquals(listOf("Fix it", "Try again", "Done"), storedConversation(store, requireNotNull(persisted.id)).map { it.text })
        assertFalse(store.hasPendingAutoTitle(requireNotNull(persisted.id)))
    }

    @Test fun failedIncompleteOrBlockedToolTurnNeverRequestsTitle() = runBlocking {
        for (mode in 0..2) {
            var calls = 0
            val (vm, store) = conversation {
                calls++
                when (mode) {
                    0 -> throw ProviderError.InvalidResponse("Incomplete stream")
                    1 -> throw ProviderError.IncompleteGeneration("empty")
                    else -> if (calls == 1) AgentResponse(toolCalls = listOf(
                        com.kaiser.rivet.agent.AgentToolCall("blocked", "run_command", "{\"command\":\"echo test\"}")))
                    else throw ProviderError.InvalidResponse("Tool turn failed")
                }
            }
            vm.send("Do it")
            // An empty AgentResponse now enters the bounded empty-response retry policy;
            // that policy is covered by PostToolCompletionTest. This test uses an explicit
            // non-retryable incomplete generation so its real-time wait observes the failed
            // turn immediately. It still must never ask for a title.
            withTimeout(5_000) { vm.uiState.first { !it.streaming && it.acceptedMessageCount == 1L } }
            assertEquals(if (mode == 2) 2 else 1, calls)
            assertEquals("New session", store.load().title)
            assertTrue(vm.uiState.value.error != null)
        }
    }

    @Test fun existingDefaultAndManualTitlesDoNotSpendAuxiliaryTokens() = runBlocking {
        val store = CodingSessions(app)
        val legacy = store.load().id!!
        store.rename(legacy, "New session")
        var calls = 0
        val client = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "ok")
            override suspend fun streamAgent(
                request: AgentRequest,
                onReasoning: (String) -> Unit,
                onDelta: (String) -> Unit,
            ): AgentResponse {
                calls++; return AgentResponse("Done")
            }
        }
        val vm = newChatViewModel(app, store,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "key") }, { _, _ -> client })
        withTimeout(5000) { vm.uiState.first { it.ready && !it.projectLoading } }
        assertEquals(0, calls)
        vm.send("First legacy task")
        withTimeout(5000) { vm.uiState.first { !it.streaming && it.acceptedMessageCount == 1L } }
        assertEquals(1, calls)
        assertEquals("New session", store.load().title)
        vm.newSession()
        withTimeout(5000) { vm.uiState.first { it.currentSessionId != legacy } }
        vm.renameSession(vm.uiState.value.currentSessionId!!, "Manual Title")
        withTimeout(5000) { vm.uiState.first { it.currentSessionTitle == "Manual Title" } }
        vm.send("First manually named task")
        withTimeout(5000) { vm.uiState.first { !it.streaming && it.acceptedMessageCount == 1L } }
        assertEquals(2, calls)
        assertEquals("Manual Title", store.load().title)
    }

    private suspend fun selectFixtureProject(): TestDocumentsProvider {
        val authority = "com.kaiser.rivet.title-project-" + java.util.UUID.randomUUID().toString()
        val documents = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(
            ProviderInfo().apply {
                this.authority = authority; exported = true; grantUriPermissions = true
                readPermission = "android.permission.MANAGE_DOCUMENTS"
                writePermission = "android.permission.MANAGE_DOCUMENTS"
            }).get()
        WorkspaceSelection(app).select(DocumentsContract.buildTreeDocumentUri(authority, "root"),
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        return documents
    }

    @Test fun workspaceGuidanceNeverEntersTheActualTitleRequest() = runBlocking {
        val documents = selectFixtureProject()
        val marker = "PRIVATE_PROJECT_INSTRUCTIONS"
        documents.nodes["instructions"] = TestDocumentsProvider.Node("AGENTS.md", "root", false,
            java.io.File.createTempFile("title-agents", ".test", app.cacheDir).apply { writeText(marker) })
        val requests = mutableListOf<AgentRequest>()
        val (vm, _) = conversation { request ->
            requests += request
            if (requests.size == 1) AgentResponse("Done") else AgentResponse("Fix Login Crash")
        }
        vm.send("Fix the login crash")
        withTimeout(5000) { vm.uiState.first { it.currentSessionTitle == "Fix Login Crash" } }
        assertTrue(requests[0].messages.any { marker in it.text })
        val title = requests[1]
        assertTrue(title.tools.isEmpty())
        assertFalse(title.system.contains(marker))
        assertFalse(title.messages.any { marker in it.text || "content://" in it.text || "TaskState" in it.text ||
            it.internalContext != null || it.transportState != null || it.toolResults.isNotEmpty() })
    }

    @Test fun cancelledPendingToolTurnNeverGeneratesTitleOrExecutesMutation() = runBlocking {
        val documents = selectFixtureProject()
        var calls = 0
        val (vm, store) = conversation {
            calls++
            AgentResponse(toolCalls = listOf(com.kaiser.rivet.agent.AgentToolCall(
                "create", "create_file", "{\"path\":\"disposable.txt\"}")))
        }
        vm.send("Create a disposable file")
        withTimeout(5000) { vm.uiState.first { it.pendingApproval != null } }
        vm.cancel()
        withTimeout(5000) { vm.uiState.first { !it.streaming && it.pendingApproval == null } }
        assertEquals(1, calls)
        assertEquals("New session", store.load().title)
        assertEquals(0, documents.createCalls)
        assertEquals(0, store.usage(vm.uiState.value.currentSessionId!!).titleRequests)
    }

    @Test fun generatedTitlePersistsAcrossSaveAndReloadIntoNewViewModel() = runBlocking {
        val requests = mutableListOf<AgentRequest>()
        val store = CodingSessions(app)
        val client = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "ok")
            override suspend fun streamAgent(
                request: AgentRequest,
                onReasoning: (String) -> Unit,
                onDelta: (String) -> Unit,
            ): AgentResponse {
                requests += request
                return if (requests.size == 1) AgentResponse("Here is the fix.")
                    else AgentResponse("<think>Need a short title</think>\nTitle: Fix Login Crash")
            }
        }
        val vm = newChatViewModel(app, store,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "key") }, { _, _ -> client })
        withTimeout(5000) { vm.uiState.first { it.ready && !it.projectLoading } }
        val oldId = vm.uiState.value.currentSessionId
        vm.newSession()
        val id = withTimeout(5000) { vm.uiState.first { it.currentSessionId != oldId } }.currentSessionId!!
        vm.send("Fix the login crash")
        withTimeout(5000) { vm.uiState.first { it.currentSessionTitle == "Fix Login Crash" } }

        val reloadedStore = CodingSessions(app)
        assertEquals("Fix Login Crash", reloadedStore.load().title)
        assertEquals("Fix Login Crash", reloadedStore.list().first { it.id == id }.title)

        val reloadedVm = newChatViewModel(app, reloadedStore,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "key") }, { _, _ -> client })
        withTimeout(5000) { reloadedVm.uiState.first { it.ready && !it.projectLoading } }
        assertEquals("Fix Login Crash", reloadedVm.uiState.value.currentSessionTitle)
        assertEquals("Fix Login Crash", reloadedVm.uiState.value.sessions.first { it.id == id }.title)
    }

    @Test fun failedFirstTurnStillTitlesSessionWhenRetried() = runBlocking {
        val requests = mutableListOf<AgentRequest>()
        var call = 0
        val (vm, store) = conversation { request ->
            requests += request
            when (++call) {
                1 -> throw ProviderError.InvalidResponse("First turn failed")
                2 -> AgentResponse("Completed without running a command.")
                else -> AgentResponse("Fix Login Crash")
            }
        }
        val id = vm.uiState.value.currentSessionId!!
        vm.send("Fix the login crash")
        withTimeout(5000) { vm.uiState.first { !it.streaming && it.error != null } }
        assertEquals(1, call)
        assertEquals("New session", store.load().title)

        vm.send("Continue")
        withTimeout(5000) { vm.uiState.first { it.currentSessionTitle == "Fix Login Crash" } }
        assertEquals(3, call)
        assertEquals("Fix Login Crash", store.load().title)
        assertEquals("Fix Login Crash", store.list().first { it.id == id }.title)
        assertTrue(requests.last().messages.single().text.startsWith("First user message:\nFix the login crash\n"))
    }


}
