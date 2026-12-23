package com.kaiser.rivet.chat

import android.app.Application
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolExecutor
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
import com.kaiser.rivet.storage.SubagentPoolStore
import com.kaiser.rivet.subagent.SubagentPoolState
import com.kaiser.rivet.ui.provider.SettingsSection
import com.kaiser.rivet.ui.provider.title
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspacePath
import com.kaiser.rivet.workspace.WorkspaceSelection
import com.kaiser.rivet.workspace.WorkspaceText
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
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
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class MemoryRemovalJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
    private val calls = CopyOnWriteArrayList<AgentRequest>()
    private var owner: ChatViewModel? = null

    @Before fun setup() = runBlocking<Unit> {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        wipeAppState()
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        SubagentPoolStore(app).save(SubagentPoolState())
    }

    private fun wipeAppState() {
        val root = app.dataDir ?: app.filesDir.parentFile ?: return
        File(root, "shared_prefs").listFiles()?.forEach { file ->
            if (file.name.endsWith(".xml")) {
                app.getSharedPreferences(file.name.removeSuffix(".xml"), 0).edit().clear().commit()
            }
        }
        listOf("shared_prefs", "databases", "files", "cache", "no_backup").forEach { name ->
            File(root, name).listFiles()?.forEach { it.deleteRecursively() }
        }
    }

    @After fun tearDown() = runBlocking<Unit> {
        try {
            owner?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
            owner?.runRegistry?.scope?.coroutineContext?.get(Job)?.cancelAndJoin()
        } finally { Dispatchers.resetMain() }
    }

    private fun folder(name: String): Uri {
        val authority = "com.kaiser.rivet.memremove.$name"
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

    private suspend fun exists(workspace: SafWorkspace, path: String): Boolean = try {
        workspace.stat(WorkspacePath.parse(path)); true
    } catch (e: WorkspaceFailure) {
        if (e.reason == WorkspaceFailure.Reason.MISSING) false else throw e
    }

    private suspend fun ChatViewModel.waitFor(predicate: (ChatUiState) -> Boolean): ChatUiState =
        withTimeoutOrNull(30_000) { uiState.first(predicate) } ?: error("Chat did not settle: ${uiState.value}")

    private fun viewModel(): ChatViewModel {
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "fixture-model")
        val vm = ChatViewModel(app, CodingSessions(app),
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "local-fixture") },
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

    private suspend fun sendAndBody(message: String, tree: Uri, session: String): Pair<AgentRequest, String> {
        val vm = viewModel()
        vm.waitFor { it.ready && !it.projectLoading && it.currentSessionId == session &&
            it.projectIdentity == tree.toString() }
        assertTrue(vm.send(message))
        val done = vm.waitFor { !it.streaming && (it.error != null ||
            it.messages.any { row -> row.text == "Fixture reply." }) }
        assertEquals(null, done.error)
        val request = calls.single()
        return request to wireBody(request)
    }

    @Test fun rememberToolAndSettingsMemoryAreGone() {
        val names = AgentToolExecutor.definitions.map { it.name }
        assertFalse("remember tool must not be offered: $names", "remember" in names)
        val titles = SettingsSection.entries.map { it.title() }
        assertTrue("Settings must have no project memory section: $titles",
            titles.none { it.contains("project memory", ignoreCase = true) || it == "Memory & compaction" })
        assertTrue("Settings must not offer a memory editor: $titles",
            titles.none { it.contains("Edit project memory", ignoreCase = true) })
        assertTrue("Compaction section must remain: $titles", "Compaction" in titles)
    }

    @Test fun legacyMemoryAndGoalFilesStayUnchangedAndInjectNothing() = runBlocking {
        val tree = folder("legacy")
        WorkspaceSelection(app).select(tree, flags)
        val session = checkNotNull(CodingSessions(app).create(workspaceId = tree.toString()).id)
        val workspace = WorkspaceSelection(app).openTree(tree)
        val legacyMemory = "# Project memory\n\n- LEGACY-MEMORY-FACT-ONLY\n"
        val legacyGoal = "# Goal\nLegacy goal stays in the folder\n\n## State\nactive\n"
        val files = ProjectStateFiles(workspace)
        files.write(".rivet/memory.md", legacyMemory)
        files.write(".rivet/goal.md", legacyGoal)

        val (request, body) = sendAndBody("Say hello and stop.", tree, session)

        assertTrue("remember tool in request: ${request.tools.map { it.name }}",
            request.tools.none { it.name == "remember" })
        assertFalse("memory fact was injected into the turn", "LEGACY-MEMORY-FACT-ONLY" in body)
        assertFalse("memory block was injected into the turn", "Project memory (durable facts" in body)
        assertFalse("legacy memory/goal context was injected", "LEGACY-MEMORY" in body || "Legacy goal stays" in body)
        assertTrue(".rivet directory must remain", exists(workspace, ".rivet"))
        assertEquals("legacy memory must be byte-identical", WorkspaceText.sha256(legacyMemory.toByteArray()),
            workspace.readTextFile(WorkspacePath.parse(".rivet/memory.md")).sha256)
        assertEquals("legacy memory text must be untouched", legacyMemory,
            workspace.readTextFile(WorkspacePath.parse(".rivet/memory.md")).text)
        assertEquals("legacy goal text must be untouched", legacyGoal,
            workspace.readTextFile(WorkspacePath.parse(".rivet/goal.md")).text)
    }

    @Test fun freshFolderCreatesNoRivetDirectoryAndInjectsNoMemory() = runBlocking {
        val tree = folder("fresh")
        WorkspaceSelection(app).select(tree, flags)
        val session = checkNotNull(CodingSessions(app).create(workspaceId = tree.toString()).id)
        val workspace = WorkspaceSelection(app).openTree(tree)
        val (request, body) = sendAndBody("Say hello and stop.", tree, session)
        assertTrue(request.tools.none { it.name == "remember" })
        assertFalse(exists(workspace, ".rivet"))
        assertFalse("Project memory" in body)
        assertFalse("goal_memory" in body)
    }
}
