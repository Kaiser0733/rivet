package com.kaiser.rivet.chat

import android.app.Application
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.alarm.AlarmPermit
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.AgentContext
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.ArchiveRecall
import com.kaiser.rivet.agent.ArchiveWindow
import com.kaiser.rivet.agent.CompactionNotice
import com.kaiser.rivet.agent.ComposerProjectScope
import com.kaiser.rivet.agent.ContextBudget
import com.kaiser.rivet.agent.GoalContext
import com.kaiser.rivet.agent.GoalDocument
import com.kaiser.rivet.agent.GoalState
import com.kaiser.rivet.agent.GoalTool
import com.kaiser.rivet.agent.TaskCheckpoint
import com.kaiser.rivet.agent.validatedContext
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.LimitKind
import com.kaiser.rivet.provider.ModelContextLimit
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.OpenAiCompatibleClient
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderError
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.provider.openAiMessages
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.provider.withManualContextWindow
import com.kaiser.rivet.provider.withManualMaxOutputTokens
import com.kaiser.rivet.workspace.AndroidGrantedFolders
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.net.InetAddress
import java.time.Duration
import java.util.concurrent.TimeUnit

/** The real composer, SAF binding, session database, context planner and slash entry. No network. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class MovedChatCompactionJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
    private val models = mutableListOf<ChatViewModel>()
    private val documents = mutableMapOf<Uri, TestDocumentsProvider>()
    private val endpoint = "https://example.invalid/v1"
    private val store by lazy { CodingSessions(app) }
    private lateinit var id: String
    private lateinit var original: List<AgentMessage>
    private lateinit var config: ProviderConfig
    private val runtime = ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "test") }
    private val calls = mutableListOf<AgentRequest>()
    private val AgentRequest.checkpoint get() = system.contains("\"DECISIONS + WHY\"")
    private val summaries get() = calls.filter { it.checkpoint }
    private val replies get() = calls.filterNot { it.checkpoint }
    private var answerSize = 48_000
    private val scripted = ArrayDeque<AgentResponse>()
    private var failNext: ProviderError? = null
    private var rejectOnce = false
    private var rejectSummary = false

    @Before fun setup() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
    }

    @After fun cleanup() = runBlocking {
        try {
            models.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
            models.map { it.runRegistry }.distinct().forEach { it.scope.coroutineContext[Job]?.cancelAndJoin() }
        } finally { Dispatchers.resetMain() }
    }

    private fun folder(name: String): Uri {
        val info = ProviderInfo().apply {
            authority = "com.kaiser.rivet.compaction.$name"
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }
        val provider = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(info).get()
        provider.nodes.getValue("root").name = name
        val file = File.createTempFile("guide", ".md", app.cacheDir).apply { writeText("$name-guide") }
        provider.nodes["instructions"] = TestDocumentsProvider.Node("AGENTS.md", "root", false, file)
        return DocumentsContract.buildTreeDocumentUri(info.authority, "root").also { documents[it] = provider }
    }

    private val client = object : ProviderClient {
        override suspend fun listModels(): List<ModelInfo> = emptyList()
        override suspend fun testConnection() = TestResult(true, "fixture")
        override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                         onDelta: (String) -> Unit): AgentResponse {
            calls += request
            if (request.checkpoint) {
                if (rejectSummary) return AgentResponse(text = "invalid checkpoint")
                return AgentResponse(text = """{"STATE":["green-checkpoint"]}""")
            }
            failNext?.let { failNext = null; throw it }
            scripted.removeFirstOrNull()?.let { return it }
            if (rejectOnce) {
                rejectOnce = false
                throw ProviderError.ContextOverflow()
            }
            return AgentResponse(text = if (request.messages.last().text == "green-question")
                "green-analysis " + "x".repeat(answerSize) else "answered")
        }
    }

    private suspend fun open(sql: CodingSessions): ChatViewModel {
        val vm = ChatViewModel(app, sql, runtime, { _, _ -> client }).also { models += it }
        withTimeout(15_000) { vm.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id } }
        return vm
    }

    private suspend fun ChatViewModel.move(folder: Uri, access: Int = flags) {
        moveConversationProject(folder, access, id)
        withTimeout(15_000) { uiState.first { !it.projectLoading && it.currentSessionWorkspaceId == folder.toString() } }
    }

    private suspend fun startChat(source: Uri, limit: Int = 128_000) {
        WorkspaceSelection(app).select(source, flags)
        config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture", endpoint, "fixture",
            modelContextLimit = ModelContextLimit("fixture", endpoint, limit, inputLimitKind = LimitKind.InputOnly))
        id = requireNotNull(store.create(source.toString()).id)
        store.rename(id, "Fixture")
    }

    private suspend fun moved(limit: Int = 128_000, legacy: Boolean = false): ChatViewModel {
        val source = folder("violet")
        startChat(source, limit)
        fun oldPrompt(text: String) = if (legacy) AgentMessage.user(text) else AgentMessage.user(text).copy(
            composerProjectScope = ComposerProjectScope.BoundProject, composerWorkspaceId = source.toString())
        val old = listOf(oldPrompt("violet-earlier"), AgentMessage.assistant("violet-earlier-answer"))
        val tail = GoalContext.updates(emptyList(), source.toString(), GoalDocument(text = "violet-memory", state = GoalState.Active, setOn = "2026-12-01")) +
            listOf(oldPrompt("violet-question"), AgentMessage.assistant("", listOf(
                AgentToolCall("old", "read_file", """{"path":"violet-path"}"""))),
                AgentMessage.tools(listOf(AgentToolResult("old", "read_file", "violet-file"))),
                AgentMessage.assistant("violet-analysis " + "z".repeat(105_000)))
        store.save(old + tail, false, id)
        store.compact(old + tail, tail, TaskCheckpoint(goal = "violet-goal", state = listOf("violet-state")).encode())
        store.pinArchive(id, listOf(ArchiveWindow("You", 1, 1, "the code word is violet-pin", emptyList())))
        original = store.recent(id)
        return open(store).also { it.move(folder("green")) }
    }

    private suspend fun ChatViewModel.submit(text: String): ChatUiState {
        assertTrue(send(text))
        return withTimeout(15_000) {
            while (uiState.value.streaming || uiState.value.compacting ||
                id in runRegistry.activeRuns.value || runRegistry.isQueued(id)) delay(10)
            uiState.value
        }
    }

    private suspend fun verifyIsolation() {
        assertFalse("No previous question, file, tool argument, goal, checkpoint or pin in ANY model request",
            calls.any { "violet" in it.toString() })
        assertFalse(replies.any { request ->
            request.tools.any { it.name == ArchiveRecall.TOOL || it.name == GoalTool.NAME }
        })
        assertTrue("The original transcript survives", store.recent(id).take(original.size) == original)
        assertTrue("The pin is not destroyed", "violet-pin" in store.archiveTail(id))
    }

    private suspend fun firstMove(first: Uri): ChatViewModel {
        startChat(first)
        store.setModelSelection(id, SessionModelSelection(config.id, config.model))
        val vm = open(store)
        val old = AlarmPermit(id, checkNotNull(runtime.composerRoutePin(config)), first.toString(),
            store.userPrompt(id).revision(), AutonomyMode.Ask)
        assertTrue(checkNotNull(vm.modelAlarms).enable(old))
        assertNull(vm.submit("first-question").error)
        assertTrue("q1-guide" in replies.single().toString())
        vm.move(folder("q2"))
        assertNull(vm.modelAlarms?.read(id))
        assertNull(vm.submit("second-question").error)
        val sent = replies.last().toString()
        assertTrue("q2-guide" in sent)
        assertFalse("first-question" in sent || "q1-guide" in sent)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        return vm
    }

    @Test fun moveBackKeepsTheGrantButNotTheOldModelContextOrAlarm() = runBlocking {
        val first = folder("q1")
        val vm = firstMove(first)
        fun stamp() = app.contentResolver.persistedUriPermissions.single { it.uri == first }.persistedTime
        val before = stamp()
        vm.move(first)
        assertNull(vm.submit("back-one").error)
        assertNull(vm.submit("back-two").error)
        val reopened = open(CodingSessions(app))
        assertNull(reopened.submit("back-three").error)
        assertEquals(before, stamp())
        assertEquals(5, replies.size)
        replies.drop(2).forEach { request ->
            val sent = request.toString()
            assertTrue("q1-guide" in sent)
            assertFalse("q2-guide" in sent || "second-question" in sent || "first-question" in sent)
            assertTrue(request.tools.any { it.name == "set_alarm" })
            assertNull(vm.modelAlarms?.read(id))
        }
        assertTrue(store.recent(id).any { it.text == "second-question" })
    }

    @Test fun moveBackWithARevokedAndReissuedGrantStillStopsBeforeTheProvider() = runBlocking {
        val first = folder("q1")
        val vm = firstMove(first)
        app.contentResolver.releasePersistableUriPermission(first,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        vm.move(first)
        assertTrue(vm.submit("must not send").error.orEmpty().contains("folder access changed"))
        assertEquals(2, replies.size)
    }

    @Test fun moveBackWithReadOnlyAccessCannotReuseAReadWritePin() = runBlocking {
        val first = folder("q1")
        val vm = firstMove(first)
        app.contentResolver.releasePersistableUriPermission(first, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        vm.move(first, flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION.inv())
        assertFalse(app.contentResolver.persistedUriPermissions.single { it.uri == first }.isWritePermission)
        assertTrue(vm.submit("must not send").error.orEmpty().contains("folder access changed"))
        assertEquals(2, replies.size)
    }

    private suspend fun blockedReturn(first: Uri): ChatViewModel {
        val vm = firstMove(first)
        // Build 46 persisted the same grant a second time when picking Q1.
        app.contentResolver.takePersistableUriPermission(first,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        vm.move(first)
        repeat(2) { assertTrue(vm.submit("unsent-$it").error.orEmpty().contains("folder access changed")) }
        assertEquals(2, replies.size)
        return vm
    }

    @Test fun confirmingTheReturnedFolderStartsFreshWithoutReplayingBlockedPrompts() = runBlocking {
        val first = folder("q1")
        val vm = blockedReturn(first)
        vm.move(first)
        assertEquals("No auto resend", 2, replies.size)
        assertNull(vm.submit("fresh-start").error)
        val reopened = open(CodingSessions(app))
        assertNull(reopened.submit("fresh-next").error)
        assertEquals(4, replies.size)
        replies.drop(2).forEach { request ->
            val sent = request.toString()
            assertTrue("q1-guide" in sent && "fresh-start" in sent)
            assertFalse("unsent-" in sent || "q2-guide" in sent || "second-question" in sent || "first-question" in sent)
            assertTrue(request.tools.any { it.name == "set_alarm" })
            assertNull(vm.modelAlarms?.read(id))
        }
        val transcript = store.recent(id)
        assertTrue(transcript.any { it.text == "first-question" })
        assertEquals(2, transcript.count { it.text.startsWith("unsent-") })
    }

    @Test fun aDifferentGrantAfterTheWarningCannotUseTheOldConfirmation() = runBlocking {
        val first = folder("q1")
        val vm = blockedReturn(first)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        app.contentResolver.releasePersistableUriPermission(first,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        vm.move(first)
        assertTrue(vm.submit("still blocked").error.orEmpty().contains("folder access changed"))
        assertEquals(2, replies.size)
    }

    private fun pushFile(root: Uri) {
        val file = File.createTempFile("external-push", ".txt", app.cacheDir).apply { writeText("outside edit") }
        documents.getValue(root).nodes["external"] = TestDocumentsProvider.Node("new.txt", "root", false, file)
    }

    @Test fun sameFolderRegrantAfterDismissRepairsTheExistingChatWithoutResendingIt() = runBlocking {
        val bot = folder("bot")
        startChat(bot)
        val vm = open(store)
        assertNull(vm.submit("prior-project-question").error)
        val previous = store.recent(id)
        pushFile(bot)
        // The chosen project is unchanged, but another folder grant changed the saved scope.
        AndroidGrantedFolders(app).add(folder("shared"), flags)
        assertTrue(vm.submit("blocked-before-regrant").error.orEmpty().contains("folder access changed"))
        assertEquals(1, calls.size)

        vm.clearError()
        vm.selectProject(bot, flags)
        withTimeout(15_000) { vm.uiState.first { !it.projectLoading } }
        assertEquals(id, vm.uiState.value.currentSessionId)
        assertEquals(1, calls.size)
        assertNull(vm.submit("send-after-regrant").error)
        assertNull(open(CodingSessions(app)).submit("send-after-reopen").error)
        assertEquals(3, calls.size)
        assertEquals(3, replies.size)
        replies.drop(1).forEach { request ->
            val sent = request.messages.flatMap { openAiMessages(it) }.toString()
            assertFalse("Old or blocked prompts must not be sent on the confirmed scope",
                "prior-project-question" in sent || "blocked-before-regrant" in sent)
            assertTrue("send-after-regrant" in sent)
        }
        assertEquals(previous, store.recent(id).take(previous.size))
        assertEquals(1, store.recent(id).count { it.text == "blocked-before-regrant" })
    }

    @Test fun externalFileChangeKeepsTheSamePrefixAndNeedsNoRegrant() = runBlocking {
        val bot = folder("bot")
        startChat(bot)
        val vm = open(store)
        assertNull(vm.submit("first").error)
        val before = replies.single()

        pushFile(bot)
        assertNull(vm.submit("second").error)
        val after = replies.last()
        assertEquals(2, calls.size)
        assertEquals(before.system, after.system)
        assertEquals(before.tools, after.tools)
        fun wire(request: AgentRequest) = request.messages.flatMap { openAiMessages(it) }
        assertEquals(wire(before), wire(after).take(wire(before).size))
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val url = server.url("/v1").newBuilder().host("127.0.0.1").build().toString()
            val transport = OpenAiCompatibleClient(config.copy(baseUrl = url), "test-only")
            val raw = listOf(before, after).map { request ->
                server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"))
                assertEquals("ok", transport.streamAgent(request, {}, {}).text)
                checkNotNull(server.takeRequest(4, TimeUnit.SECONDS)).body.readUtf8()
            }
            val project = raw.map { Json.parseToJsonElement(it).jsonObject }
            val first = project[0].getValue("messages").jsonArray
            assertEquals(first.toList(), project[1].getValue("messages").jsonArray.take(first.size))
            assertEquals(project[0] - "messages", project[1] - "messages")
            val clocks = Regex("""\d{4}-\d{2}-\d{2}(?:T\d{2}:\d{2}:\d{2}Z| \d{2}:\d{2})""")
            println("FOLDER-UNCHANGED-SCOPE " + raw.zip(replies).map { (body, request) ->
                val digest = com.kaiser.rivet.agent.InternalContext.digest(body.replace(clocks, "FIXTURE_CLOCK"))
                "${body.toByteArray().size}:$digest:${ContextBudget.estimateRequestTokens(request)}"
            })
        }
    }

    @Test fun unboundManualReadCanContinueOnAnotherModelWithoutReplay() = runBlocking {
        config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture", endpoint, "first")
        id = requireNotNull(store.create(null).id)
        store.rename(id, "No folder")
        val vm = open(store)
        val manual = AgentToolCall("read-guide", "skill", """{"name":"rivet-manual"}""")
        scripted.add(AgentResponse(toolCalls = listOf(manual)))
        assertNull(vm.submit("Check the Rivet manual").error)
        assertFalse(replies.last().messages.flatMap { it.toolResults }.single().error)
        config = config.copy(model = "second")
        vm.setSessionModel(id, SessionModelSelection(config.id, config.model))
        assertNull(vm.submit("Continue on another model").error)
        assertEquals(3, replies.size)
        assertEquals("second", replies.last().model)
        assertTrue(replies.last().messages.any { it.text == "Check the Rivet manual" })
        assertEquals(1, replies.last().messages.flatMap { it.toolResults }.size)
        assertTrue(replies.last().tools.any { it.name == "skill" })
        assertNull(open(CodingSessions(app)).submit("After reopening").error)
        assertEquals(4, replies.size)
    }

    @Test fun pickerAllowsCompactingPinnedSkillHistoryBeforeTheNextMessage() = runBlocking {
        startChat(folder("guide"))
        val vm = open(store)
        scripted.add(AgentResponse(toolCalls = listOf(
            AgentToolCall("read-guide", "skill", """{"name":"rivet-manual"}"""))))
        assertNull(vm.submit("Check the Rivet manual").error)
        assertFalse(replies.last().messages.flatMap { it.toolResults }.single().error)
        assertNull(vm.submit("green-question").error)
        config = config.copy(id = "second-provider", model = "second", baseUrl = "https://other.example.invalid")
        vm.setSessionModel(id, SessionModelSelection(config.id, config.model))
        assertNull(vm.submit("/compact").error)
        assertEquals("second", summaries.single().model)
        // No human prompt on the intermediate route. Switch again without losing the pin.
        config = config.copy(model = "third")
        vm.setSessionModel(id, SessionModelSelection(config.id, config.model))
        assertNull(vm.submit("Continue after compaction.").error)
        assertEquals("third", replies.last().model)
    }

    @Test fun changingProvidersDoesNotSendTheFirstProvidersPrivateReplay() = runBlocking {
        startChat(folder("replay"))
        val vm = open(store)
        val opaque = """{"provider":"gemini","text_signature":"original-only"}"""
        scripted.add(AgentResponse(text = "Visible answer", transportState = opaque))
        assertNull(vm.submit("First question").error)
        config = config.copy(id = "another", baseUrl = "https://another.example.invalid")
        vm.setSessionModel(id, SessionModelSelection(config.id, config.model))
        assertNull(vm.submit("Second question").error)
        val visible = replies.last().messages.single { it.text == "Visible answer" }
        assertNull(visible.transportState)
        assertEquals(opaque, store.load(id).messages.single { it.text == "Visible answer" }.transportState)
    }

    @Test fun slashAfterExplicitModelSelectionDoesNotMistakeModelForAccount() = runBlocking {
        startChat(folder("model"))
        val vm = open(store)
        assertNull(vm.submit("green-question").error)
        config = config.copy(model = "second")
        vm.setSessionModel(id, SessionModelSelection(config.id, config.model))
        val result = vm.submit("/compact")
        assertNull(result.error)
        assertEquals("second", summaries.single().model)
        assertTrue(CodingSessions(app).load(id).summary.contains("green-checkpoint"))
        assertTrue(result.messages.any { it.validatedContext()?.kind == CompactionNotice.KIND })
    }

    @Test fun slashAfterEndpointChangeSendsNothingEvenIfANewModelWasSelected() = runBlocking {
        startChat(folder("recipient"))
        val vm = open(store)
        assertNull(vm.submit("green-question").error)
        val saved = store.load(id).messages
        config = config.copy(model = "second", baseUrl = "https://another.example.invalid/v1")
        vm.setSessionModel(id, SessionModelSelection(config.id, config.model))
        val result = vm.submit("/compact")
        assertTrue(result.error.orEmpty().contains("Nothing was sent"))
        assertTrue(summaries.isEmpty())
        assertEquals(saved, store.load(id).messages)
    }

    @Test fun smallManualWindowAdmitsARealProjectThenCompactsBeforeAnotherTurn() = runBlocking {
        startChat(folder("small"))
        config = config.copy(modelContextLimit = null).withManualContextWindow(16_384)
            .withManualMaxOutputTokens(16_384)
        val vm = open(store)
        answerSize = 2048
        assertNull(vm.submit("green-question").error)
        val first = replies.single()
        val cap = requireNotNull(first.outputLimitOverride)
        assertTrue(cap > 0 && ContextBudget.estimateRequestTokens(first) + cap <= 16_384)
        assertTrue(summaries.isEmpty())
        config = config.withManualContextWindow(32_768).withManualMaxOutputTokens(8192)
        answerSize = 22_000
        repeat(2) { assertNull(vm.submit("green-question").error) }
        assertTrue(summaries.isEmpty())
        val result = vm.submit("continue")
        assertNull(result.error)
        assertTrue(result.messages.any { it.validatedContext()?.kind == CompactionNotice.KIND })
        assertEquals(1, summaries.size)
        assertEquals(4, replies.size)
        assertEquals("continue", replies.last().messages.last().text)
    }

    @Test fun slashCompactsTheNewFolderOnlyAndReopensWithoutReactivatingTheOldArchive() = runBlocking {
        val vm = moved()
        assertNull(vm.submit("green-question").error)
        assertNull(vm.submit("green-next").error)
        store.maxEventsPerSession = 3
        val compacted = vm.submit("/compact")
        assertNull("A verified new folder must not be locked out of /compact", compacted.error)
        assertTrue(compacted.messages.any { it.validatedContext()?.kind == CompactionNotice.KIND })
        assertTrue(summaries.single().messages.single().text.contains("green-question"))
        val reopened = CodingSessions(app)
        val saved = reopened.load(id)
        assertTrue(AgentContext.validGroups(saved.messages))
        assertFalse("violet" in saved.summary)
        assertEquals("green-next", TaskCheckpoint.parse(saved.summary)?.goal)
        val restored = open(reopened)
        assertNull(restored.submit("What was my code word?").error)
        assertTrue(replies.last().messages.any { "green-checkpoint" in it.text })
        assertTrue(replies.last().messages.any { "green-guide" in it.text })
        verifyIsolation()
        restored.move(folder("blue"))
        assertNull(restored.submit("blue-next").error)
        assertFalse("A second move starts a fresh partition", "green-" in replies.last().toString())
        verifyIsolation()
    }

    @Test fun newFolderCanCompactAutomaticallyBeforeTheNextProviderRequest() = runBlocking {
        answerSize = 100_000
        val vm = moved(32_768)
        assertNull(vm.submit("green-question").error)
        assertTrue("A large hidden prefix alone is not a reason to compact", summaries.isEmpty())
        assertNull(vm.submit("green-next").error)
        assertEquals("Only the current folder crossed the trigger", 1, summaries.size)
        assertTrue("green-question" in summaries.single().messages.single().text)
        assertTrue(ContextBudget.estimateRequestTokens(replies.last()) < 32_768)
        assertEquals("green-next", replies.last().messages.last().text)
        assertTrue("green-checkpoint" in store.load(id).summary)
        verifyIsolation()
    }

    @Test fun providerOverflowRetriesASmallerScopedFallbackWhenTheSummaryFails() = runBlocking {
        val vm = moved()
        assertNull(vm.submit("green-question").error)
        rejectOnce = true
        rejectSummary = true
        val done = vm.submit("green-next")
        assertNull("A sendable smaller projection exists", done.error)
        assertEquals(3, replies.size)
        assertEquals(1, summaries.size)
        assertTrue(ContextBudget.estimateRequestTokens(replies[2]) < ContextBudget.estimateRequestTokens(replies[1]))
        assertEquals("green-next", replies.last().messages.last().text)
        assertTrue(store.load(id).summary.isBlank())
        assertTrue(store.recent(id).any { it.text.startsWith("green-analysis") })
        verifyIsolation()
    }

    @Test fun shortContinuationKeepsTheSamePrefixAndNeedsNoHelperEvenAfterReopen() = runBlocking {
        answerSize = 16
        val vm = moved(32_768)
        assertNull(vm.submit("green-question").error)
        val reopened = open(CodingSessions(app))
        assertNull(reopened.submit("green-next").error)
        assertEquals(2, calls.size)
        assertTrue(summaries.isEmpty())
        val first = replies[0]
        val second = replies[1]
        assertEquals(first.system, second.system)
        assertEquals(first.tools, second.tools)
        fun wire(request: AgentRequest) = request.messages.flatMap { openAiMessages(it) }
        assertEquals(wire(first), wire(second).take(wire(first).size))
        assertTrue(first.messages.any { "green-guide" in it.text })
        assertEquals("green-next", second.messages.last().text)
        println("MOVED ordinary estimates=" + replies.map(ContextBudget::estimateRequestTokens) +
            " messageBytes=" + replies.map { wire(it).toString().toByteArray().size })
        verifyIsolation()
    }

    @Test fun aSilentRequestEndsThinkingWithoutResendingThePrompt() = runBlocking {
        // AgentLoop's real backoff must progress in this runBlocking fixture.
        Dispatchers.setMain(Dispatchers.Unconfined)
        val vm = moved()
        failNext = ProviderError.Timeout("progress")
        val state = vm.submit("Say OK.")
        assertEquals("Only a deliberate Retry should resend the request", 1, calls.size)
        assertEquals(ChatErrorAction.RetryTurn, state.errorAction)
        assertEquals("The provider didn't respond in time. The provider may have received this request. " +
            "Rivet didn't resend it. Check progress first. Retry sends another request and you may be charged twice.",
            state.error)
        assertFalse(state.streaming)
        assertEquals(1, store.load(id).messages.count { it.text == "Say OK." })
        vm.retryVisibleFailure(state)
        withTimeout(15_000) { vm.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "answered" } }
        assertEquals(2, calls.size)
        assertEquals(1, store.load(id).messages.count { it.text == "Say OK." })
        verifyIsolation()
    }

    @Test fun manualCompactImmediatelyAfterMoveLeavesAnHonestDurableReceipt() = runBlocking {
        val vm = moved()
        val active = store.load(id)
        val state = vm.submit("/compact")
        assertNull("An empty new partition is not a scope failure", state.error)
        val receipt = state.messages.last().validatedContext()
        assertEquals(CompactionNotice.COMMAND_KIND, receipt?.kind)
        assertTrue(receipt!!.content.startsWith("/compact\n"))
        assertTrue(receipt.content.contains("Nothing to compact in this project"))
        assertEquals(receipt, open(CodingSessions(app)).uiState.value.messages.last().validatedContext())
        assertEquals(active.messages, store.load(id).messages)
        assertEquals(active.summary, store.load(id).summary)
        assertTrue(calls.isEmpty())
        verifyIsolation()
    }

    @Test fun aTinyMovedChatDoesNotInventACompletedSummary() = runBlocking {
        answerSize = 1
        val vm = moved()
        assertNull(vm.submit("Hi").error)
        val active = store.load(id)
        val state = vm.submit("/compact")
        assertNull(state.error)
        val receipt = state.messages.last().validatedContext()
        assertEquals(CompactionNotice.COMMAND_KIND, receipt?.kind)
        assertTrue(receipt!!.content.contains("Nothing to compact"))
        assertEquals(active.messages, store.load(id).messages)
        assertNull(vm.submit("next").error)
        assertTrue("Command receipts must stay local", calls.none { "Nothing to compact" in it.toString() })
        verifyIsolation()
    }

    @Test fun movingDoesNotAdvertiseUnrelatedGrantNamesInTheNewProject() = runBlocking {
        val grant = com.kaiser.rivet.workspace.AndroidGrantedFolders(app).add(folder("rivet-test"), flags)
        assertEquals("grants/rivet-test", grant.toolPath)
        val vm = moved()
        assertNull(vm.submit("Which project is open?").error)
        assertFalse("Unrequested grant paths must not look like project files",
            "rivet-test" in replies.single().toString())
        verifyIsolation()
    }

    @Test fun aRelativeNameCannotRouteOutsideTheMovedProjectButAnExplicitGrantCan() = runBlocking {
        val grant = com.kaiser.rivet.workspace.AndroidGrantedFolders(app).add(folder("rivet-test"), flags)
        val vm = moved()
        fun read(call: String, folder: String) = AgentResponse(toolCalls = listOf(
            AgentToolCall(call, "read_file", """{"path":"$folder/AGENTS.md"}""")))
        scripted += read("relative", "rivet-test")
        scripted += AgentResponse(text = "Checked the project")
        assertNull(vm.submit("Read the project note").error)
        fun result(call: String) = replies.last().messages.flatMap { it.toolResults }.single { it.callId == call }
        val relative = result("relative")
        assertTrue("A project-relative request must not fall through to a global grant", relative.error)
        assertFalse("rivet-test-guide" in relative.content)

        scripted += AgentResponse(toolCalls = listOf(
            AgentToolCall("inventory", "list_directory", """{"path":"grants"}""")))
        scripted += read("explicit", grant.toolPath)
        scripted += AgentResponse(text = "Checked the grant")
        assertNull(vm.submit("List my grants and check the granted folder").error)
        assertTrue(grant.toolPath in result("inventory").content)
        assertTrue("rivet-test-guide" in result("explicit").content)
        verifyIsolation()
    }

    @Test fun noCurrentBoundPromptCannotSummarizeTheSource() = runBlocking {
        val vm = moved()
        vm.submit("/compact")
        assertTrue(calls.isEmpty())
        assertEquals("violet-goal", TaskCheckpoint.parse(store.load(id).summary)?.goal)
        verifyIsolation()
    }

    @Test fun fallbackAtTheExactHardCeilingIsNotSendable() = runBlocking {
        config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture", endpoint, "fixture")
        // The shared planner must not commit an exactly-full fallback even for
        // an ordinary session. A forced retry has to be below its hard ceiling.
        val plain = requireNotNull(store.create(null).id)
        val latest = AgentMessage.user("green-next")
        val rows = listOf(AgentMessage.user("green-question"), AgentMessage.assistant("x".repeat(4000)), latest)
        store.save(rows, false, plain)
        val context = ContextPreparation(store, plain, client, config, "cap", "", useRequestEstimate = true) { messages, _ ->
            AgentRequest(config.model, messages, "test", config.reasoning, emptyList())
        }
        context.learnedPromptCap = context.footprint(listOf(latest)).toInt()
        val failure = runCatching { context.prepare(rows, force = true) }.exceptionOrNull()
        assertTrue("Do not commit a retry at the hard ceiling", failure is ProviderError.ContextUnfit)
        assertTrue(store.load(plain).messages == rows)
        assertTrue(calls.isEmpty())
    }

    @Test fun movingALegacyChatDoesNotAdoptItsUntaggedSourceOnReopen() = runBlocking {
        moved(legacy = true)
        val vm = open(CodingSessions(app))
        assertNull(vm.submit("green-question").error)
        assertFalse("A real folder move isolates even pre-scope rows", "violet" in replies.single().toString())
        assertNull(vm.submit("green-next").error)
        assertNull(vm.submit("/compact").error)
        assertTrue("green-question" in summaries.single().messages.single().text)
        verifyIsolation()
    }
}
