package com.kaiser.rivet.agent

import android.app.Application
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ChatUiState
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionGoalStore
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspacePath
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.io.File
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
import org.junit.Assert.assertNotNull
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
class MemoryPrivateStoreJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
    private var owner: ChatViewModel? = null
    private var blocker: File? = null

    @Before fun setup() = runBlocking<Unit> {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        app.getSharedPreferences("workspace", 0).edit().clear().commit()
        app.getSharedPreferences("project_goals", 0).edit().clear().commit()
        File(app.filesDir, "project-state").deleteRecursively()
    }

    @After fun tearDown() = runBlocking<Unit> {
        try {
            blocker?.delete()
            owner?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
            owner?.runRegistry?.scope?.coroutineContext?.get(Job)?.cancelAndJoin()
        } finally { Dispatchers.resetMain() }
    }

    private fun folder(name: String): Uri {
        val authority = "com.kaiser.rivet.memprivate.$name"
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

    private suspend fun workspace(tree: Uri): SafWorkspace = WorkspaceSelection(app).select(tree, flags)

    private suspend fun exists(workspace: SafWorkspace, path: String): Boolean = try {
        workspace.stat(WorkspacePath.parse(path)); true
    } catch (e: WorkspaceFailure) {
        if (e.reason == WorkspaceFailure.Reason.MISSING) false else throw e
    }

    private fun privateMemories(): List<String> = app.filesDir.walkTopDown()
        .filter { it.isFile && it.name == "memory.md" }.map { it.readText() }.toList()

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
                                                     onDelta: (String) -> Unit): AgentResponse =
                        AgentResponse(text = "Fixture reply.")
                }
            })
        return vm.also { owner = it }
    }

    private suspend fun ChatViewModel.waitFor(predicate: (ChatUiState) -> Boolean): ChatUiState =
        withTimeoutOrNull(30_000) { uiState.first(predicate) } ?: error(uiState.value.let {
            "Chat did not settle: ready=${it.ready}, loading=${it.projectLoading}, error=${it.error}"
        })

    @Test fun freshWorkspaceWritesMemoryToAppStorageNotTheWorkspace() = runBlocking {
        val tree = folder("fresh")
        val workspace = workspace(tree)
        val files = ProjectStateFiles(workspace)
        val saved = files.appendMemory(listOf("stack: Kotlin", "tests: Robolectric"))
        assertTrue(saved is MemoryFormat.Append.Saved)
        assertEquals(listOf("stack: Kotlin", "tests: Robolectric"),
            MemoryFormat.facts(ProjectStateFiles(workspace).loadMemory()))
        assertFalse("fresh memory must not be written into the workspace", exists(workspace, MemoryFormat.PATH))
        assertFalse("memory writes must not create .rivet in the workspace", exists(workspace, ".rivet"))
        assertTrue("memory must live in app-private files", privateMemories().any { it.contains("stack: Kotlin") })
    }

    @Test fun legacyWorkspaceMigratesMemoryAndGoalThenRemovesBothFiles() = runBlocking {
        val tree = folder("legacy")
        val workspace = workspace(tree)
        val files = ProjectStateFiles(workspace)
        val legacyMemory = MemoryFormat.render(listOf("legacy fact", "second fact"))
        val goal = GoalDocument.newGoal("ship the login", "s1").withProgress("build green", "s1")
        files.write(MemoryFormat.PATH, legacyMemory)
        files.write(GoalDocument.PATH, GoalDocument.render(goal))
        val beforeInjection = GoalMemoryContext.content(goal, legacyMemory)

        assertEquals(legacyMemory, files.loadMemory())
        assertFalse("legacy memory must be removed after migration", exists(workspace, MemoryFormat.PATH))
        assertFalse("legacy goal must be removed after migration", exists(workspace, GoalDocument.PATH))
        assertFalse(".rivet must be removed when it became empty", exists(workspace, ".rivet"))
        val stored = SessionGoalStore(app).loadProject(tree.toString()) { null }
        assertNotNull("legacy goal must be readable from app storage without the workspace file", stored)
        assertEquals("ship the login", stored!!.text)
        assertEquals("s1", stored.sessionId)
        assertEquals(legacyMemory, ProjectStateFiles(workspace).loadMemory())
        assertEquals(beforeInjection, GoalMemoryContext.content(stored, legacyMemory))
    }

    @Test fun migrationRemovesLegacyFilesWithoutOverwritingAppContentAndRunsOnce() = runBlocking {
        val tree = folder("idempotent")
        val workspace = workspace(tree)
        val files = ProjectStateFiles(workspace)
        val privateMemory = MemoryFormat.render(listOf("private fact"))
        val privateGoal = GoalDocument.newGoal("private goal", "s1")
        files.saveMemory(privateMemory)
        SessionGoalStore(app).saveProject(tree.toString(), privateGoal)
        files.write(MemoryFormat.PATH, MemoryFormat.render(listOf("stale legacy fact")))
        files.write(GoalDocument.PATH, GoalDocument.render(GoalDocument.newGoal("stale legacy goal", "s1")))

        assertEquals(privateMemory, files.loadMemory())
        assertFalse("legacy memory must still be removed when app storage already has content",
            exists(workspace, MemoryFormat.PATH))
        assertFalse("legacy goal must still be removed when app storage already has content",
            exists(workspace, GoalDocument.PATH))
        assertFalse(exists(workspace, ".rivet"))
        assertEquals("private goal", SessionGoalStore(app).loadProject(tree.toString()) { null }?.text)
        val afterFirst = privateMemories()
        assertEquals(listOf(privateMemory), afterFirst)

        assertEquals(privateMemory, ProjectStateFiles(workspace).loadMemory())
        assertEquals("second migration must not change app storage", afterFirst, privateMemories())
        assertEquals("private goal", SessionGoalStore(app).loadProject(tree.toString()) { null }?.text)
    }

    @Test fun twoWorkspacesNeverShareMemoryOrGoals() = runBlocking {
        val treeA = folder("isolation-a")
        val treeB = folder("isolation-b")
        val workspaceA = workspace(treeA)
        val workspaceB = workspace(treeB)
        val filesA = ProjectStateFiles(workspaceA)
        val filesB = ProjectStateFiles(workspaceB)
        filesA.saveMemory(MemoryFormat.render(listOf("FACT-A-ONLY")))
        filesB.saveMemory(MemoryFormat.render(listOf("FACT-B-ONLY")))
        SessionGoalStore(app).saveProject(treeA.toString(), GoalDocument.newGoal("goal A", "sA"))
        SessionGoalStore(app).saveProject(treeB.toString(), GoalDocument.newGoal("goal B", "sB"))

        val memoryA = ProjectStateFiles(workspaceA).loadMemory()
        val memoryB = ProjectStateFiles(workspaceB).loadMemory()
        assertTrue(memoryA.contains("FACT-A-ONLY"))
        assertFalse(memoryA.contains("FACT-B-ONLY"))
        assertTrue(memoryB.contains("FACT-B-ONLY"))
        assertFalse(memoryB.contains("FACT-A-ONLY"))
        assertEquals("goal A", SessionGoalStore(app).loadProject(treeA.toString()) { null }?.text)
        assertEquals("goal B", SessionGoalStore(app).loadProject(treeB.toString()) { null }?.text)
        assertFalse(exists(workspaceA, ".rivet"))
        assertFalse(exists(workspaceB, ".rivet"))
    }

    @Test fun migrationFailureLeavesLegacyFilesAndShowsPlainNotice() = runBlocking {
        val tree = folder("failure")
        val workspace = workspace(tree)
        val files = ProjectStateFiles(workspace)
        files.write(MemoryFormat.PATH, MemoryFormat.render(listOf("legacy fact")))
        files.write(GoalDocument.PATH, GoalDocument.render(GoalDocument.newGoal("legacy goal", "s1")))
        blocker = File(app.filesDir, "project-state").apply { writeText("blocked") }
        val session = checkNotNull(CodingSessions(app).create(workspaceId = tree.toString()).id)
        val vm = viewModel()
        val state = vm.waitFor { it.ready && !it.projectLoading && it.currentSessionId == session &&
            it.projectIdentity == tree.toString() && it.memoryMarkdown.isNotBlank() }

        assertEquals("Rivet couldn't move project memory into app storage. The old files were left in place.",
            state.notice)
        assertTrue(MemoryFormat.facts(state.memoryMarkdown).contains("legacy fact"))
        assertTrue("failed migration must leave legacy memory", exists(workspace, MemoryFormat.PATH))
        assertTrue("failed migration must leave legacy goal", exists(workspace, GoalDocument.PATH))
    }
}
