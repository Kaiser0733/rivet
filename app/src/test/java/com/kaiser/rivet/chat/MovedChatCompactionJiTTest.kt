package com.kaiser.rivet.chat

import android.app.Application
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.viewModelScope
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
import com.kaiser.rivet.agent.GoalMemoryContext
import com.kaiser.rivet.agent.GoalTool
import com.kaiser.rivet.agent.TaskCheckpoint
import com.kaiser.rivet.agent.validatedContext
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.LimitKind
import com.kaiser.rivet.provider.ModelContextLimit
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderError
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.provider.openAiMessages
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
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
import java.io.File

/** The real composer, SAF binding, session database, context planner and slash entry. No network. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class MovedChatCompactionJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
    private val models = mutableListOf<ChatViewModel>()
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
        val file = File.createTempFile("guide", ".md", app.cacheDir).apply { writeText("$name-guide") }
        provider.nodes["instructions"] = TestDocumentsProvider.Node("AGENTS.md", "root", false, file)
        return DocumentsContract.buildTreeDocumentUri(info.authority, "root")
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

    private suspend fun ChatViewModel.move(folder: Uri) {
        moveConversationProject(folder, flags, id)
        withTimeout(15_000) { uiState.first { !it.projectLoading && it.currentSessionWorkspaceId == folder.toString() } }
    }

    private suspend fun moved(limit: Int = 128_000, legacy: Boolean = false): ChatViewModel {
        val source = folder("violet")
        WorkspaceSelection(app).select(source, flags)
        config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture", endpoint, "fixture",
            modelContextLimit = ModelContextLimit("fixture", endpoint, limit, inputLimitKind = LimitKind.InputOnly))
        id = requireNotNull(store.create(source.toString()).id)
        store.rename(id, "Fixture")
        fun oldPrompt(text: String) = if (legacy) AgentMessage.user(text) else AgentMessage.user(text).copy(
            composerProjectScope = ComposerProjectScope.BoundProject, composerWorkspaceId = source.toString())
        val old = listOf(oldPrompt("violet-earlier"), AgentMessage.assistant("violet-earlier-answer"))
        val tail = GoalMemoryContext.updates(emptyList(), source.toString(), null, "- violet-memory") +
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
