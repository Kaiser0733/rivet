package com.kaiser.rivet.chat

import android.app.Application
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.ContextBudget
import com.kaiser.rivet.agent.GoalCreated
import com.kaiser.rivet.agent.GoalDocument
import com.kaiser.rivet.agent.GoalState
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.agent.MemoryFormat
import com.kaiser.rivet.agent.ProjectStateFiles
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.OpenAiCompatibleClient
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionGoalStore
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString.Companion.encodeUtf8
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class FreshFolderGoalJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
    private val objective = "Finish the archived PUP contrast audit"
    private val calls = CopyOnWriteArrayList<AgentRequest>()
    private lateinit var store: CodingSessions
    private var owner: ChatViewModel? = null

    @Before fun setUp() = runBlocking<Unit> {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        app.getSharedPreferences("workspace", 0).edit().clear().commit()
        app.getSharedPreferences("project_goals", 0).edit().clear().commit()
        store = CodingSessions(app)
    }

    @After fun tearDown() = runBlocking<Unit> {
        try {
            owner?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
            owner?.runRegistry?.scope?.coroutineContext?.get(Job)?.cancelAndJoin()
        } finally { Dispatchers.resetMain() }
    }

    private fun folder(name: String): Uri {
        val authority = "com.kaiser.rivet.freshfolder.$name"
        val info = ProviderInfo().apply {
            this.authority = authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }
        Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(info)
        return DocumentsContract.buildTreeDocumentUri(authority, "root")
    }

    private fun viewModel(): ChatViewModel {
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "fixture-model")
        val vm = ChatViewModel(app, store, ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "local-fixture") },
            { _, _ ->
                object : ProviderClient {
                    override suspend fun listModels(): List<ModelInfo> = emptyList()
                    override suspend fun testConnection() = TestResult(true, "fixture")
                    override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                                     onDelta: (String) -> Unit): AgentResponse {
                        if (request.tools.isNotEmpty()) calls += request
                        return AgentResponse(text = "Fixture reply.")
                    }
                }
            })
        return vm.also { owner = it }
    }

    private suspend fun ChatViewModel.waitFor(predicate: (ChatUiState) -> Boolean): ChatUiState =
        withTimeoutOrNull(30_000) { uiState.first(predicate) } ?: error(uiState.value.let {
            "Chat did not settle: ready=${it.ready}, loading=${it.projectLoading}, " +
                "streaming=${it.streaming}, error=${it.error}, projectError=${it.projectError}"
        })

    private suspend fun ChatViewModel.sendProbe() {
        assertTrue(send("Say hello and stop."))
        val reply = waitFor { !it.streaming &&
            (it.error != null || it.messages.any { row -> row.text == "Fixture reply." }) }
        assertNull(reply.error)
        val request = calls.single()
        val payload = wireBody(request)
        val body = Json.parseToJsonElement(payload).jsonObject
        val stablePrefix = body.getValue("messages").jsonArray.first().toString() + body.getValue("tools")
        println("Folder goal wire: ${payload.encodeToByteArray().size} bytes, " +
            "${ContextBudget.estimateRequestTokens(request)} estimated tokens, " +
            "system + tool schemas ${stablePrefix.encodeUtf8().sha256().hex()}")
        assertFalse(objective in payload)
    }

    private suspend fun wireBody(request: AgentRequest): String = MockWebServer().use { server ->
        server.start()
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            """data: {"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}""" +
                "\n\ndata: [DONE]\n\n"))
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            server.url("/v1").toString(), request.model)
        assertEquals("ok", OpenAiCompatibleClient(config, "fixture").streamAgent(request) {}.text)
        requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)).body.readUtf8()
    }

    @Test fun choosingAnExistingFolderBindsTheNewChatWithoutItsOldGoalCard() = runBlocking {
        val tree = folder("saved")
        val previous = checkNotNull(store.create(tree.toString()).id)
        WorkspaceSelection(app).select(tree, flags)
        SessionGoalStore(app).saveProject(tree.toString(),
            GoalDocument.newGoal(objective, previous).copy(workspaceId = tree.toString(), setOn = "2026-12-10"))
        val original = InternalContext.commandReply("/goal $objective", "Goal set", tree.toString())
            .copy(goalCreated = GoalCreated(objective, 50))
        store.appendCommandReply(previous, original)
        val fresh = checkNotNull(store.create(workspaceId = null).id)
        val vm = viewModel()

        vm.waitFor { it.ready && !it.projectLoading && it.currentSessionId == fresh }
        vm.selectProject(tree, flags)
        val selected = vm.waitFor { !it.projectLoading && it.projectIdentity == tree.toString() }
        assertEquals("Selecting a folder must not select another chat", fresh, selected.currentSessionId)
        assertTrue(selected.messages.isEmpty())
        assertNull(selected.goal)
        assertEquals(0, calls.size)
        assertEquals(tree.toString(), store.load(fresh).workspaceId)
        vm.sendProbe()

        vm.resumeSession(previous)
        val resumed = vm.waitFor { !it.projectLoading && it.currentSessionId == previous && it.goal != null }
        assertEquals(previous, resumed.goal?.sessionId)
        assertEquals("2026-12-10", resumed.goal?.setOn)
        assertEquals(GoalState.Active, resumed.goal?.state)
        assertEquals(listOf(original), resumed.messages)
        assertEquals(1, calls.size)
    }

    @Test fun anUnownedLegacyGoalFileDoesNotStartOrReachTheNewChat() = runBlocking {
        val tree = folder("legacy")
        val fresh = checkNotNull(store.create(workspaceId = tree.toString()).id)
        val workspace = WorkspaceSelection(app).select(tree, flags)
        val files = ProjectStateFiles(workspace)
        val legacy = "# Goal\n$objective\n\n## State\nactive"
        files.write(GoalDocument.PATH, legacy)
        val note = "Loaded the workspace memory fixture."
        files.write(MemoryFormat.PATH, MemoryFormat.render(listOf(note)))
        val vm = viewModel()
        val selected = vm.waitFor { it.ready && !it.projectLoading &&
            it.currentSessionId == fresh && it.projectIdentity == tree.toString() && note in it.memoryLines }
        assertTrue(selected.messages.isEmpty())
        assertNull("Opening the workspace must not claim an ownerless goal", selected.goal)
        assertEquals("Moved Rivet's memory for this project into app storage.", selected.notice)
        assertEquals(0, calls.size)
        assertNull("legacy goal must move out of the workspace", files.read(GoalDocument.PATH))
        assertNull("memory must stay out of the workspace", files.read(MemoryFormat.PATH))
        val migrated = SessionGoalStore(app).loadProject(tree.toString()) { null }
        assertEquals(objective, migrated?.text)
        assertNull(migrated?.sessionId)
        vm.sendProbe()
    }
}
