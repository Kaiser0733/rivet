package com.kaiser.rivet.agent

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.TestDocumentsProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import com.kaiser.rivet.storage.SessionGoalStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class ProjectStateFilesTest {
    private lateinit var provider: TestDocumentsProvider
    private lateinit var workspace: SafWorkspace
    private val tree = DocumentsContract.buildTreeDocumentUri("com.kaiser.rivet.testdocs", "root")
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    @Before fun setup() {
        File(RuntimeEnvironment.getApplication().filesDir, "project-state").deleteRecursively()
        val info = ProviderInfo().apply {
            authority = tree.authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }
        provider = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(info).get()
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        resolver.takePersistableUriPermission(tree, flags)
        workspace = SafWorkspace(resolver, tree, RuntimeEnvironment.getApplication())
    }

    @Test fun projectGoalAndMemoryUseAppStorageAndLeaveWorkspaceClean() = runBlocking {
        val files = ProjectStateFiles(workspace)
        val goal = GoalDocument.newGoal("ship login", "s1").withProgress("build green", "s1")
        files.write(GoalDocument.PATH, GoalDocument.render(goal))
        val owner = SessionGoalStore(RuntimeEnvironment.getApplication())
        assertEquals(goal, owner.loadProject(tree.toString(), files::loadLegacyGoal))
        files.write(GoalDocument.PATH, GoalDocument.render(GoalDocument.newGoal("external edit", "s1")))
        files.saveMemory(MemoryFormat.render(listOf("stack: Kotlin", "gotcha: generated/ is off limits")))

        val reloaded = ProjectStateFiles(workspace)
        assertEquals(goal, SessionGoalStore(RuntimeEnvironment.getApplication())
            .loadProject(tree.toString(), reloaded::loadLegacyGoal))
        assertEquals(2, MemoryFormat.lineCount(reloaded.loadMemory()))
        assertNull(reloaded.read(MemoryFormat.PATH))
        assertNull(reloaded.read(GoalDocument.PATH))

        val edited = MemoryFormat.render(listOf("stack: Kotlin", "gotcha: generated/ is off limits",
            "convention: use spaces"))
        reloaded.saveMemory(edited)
        assertEquals(3, MemoryFormat.lineCount(ProjectStateFiles(workspace).loadMemory()))
        assertNull(reloaded.read(MemoryFormat.PATH))
    }

    @Test fun aLegacyGoalWithoutSessionBelongsToTheReadingSession() = runBlocking {
        RuntimeEnvironment.getApplication().getSharedPreferences("project_goals", 0).edit().clear().commit()
        val files = ProjectStateFiles(workspace)
        files.write(GoalDocument.PATH, "# Goal\nShip the docs\n\n## State\nactive")
        val loaded = SessionGoalStore(RuntimeEnvironment.getApplication())
            .loadProject(tree.toString()) { files.loadLegacyGoal("session-a") }
        assertEquals("session-a", loaded?.sessionId)
        assertNotNull(loaded?.ownedBy("session-a"))
    }

    @Test fun corruptStoredProjectGoalFallsBackToTheMarkdownFile() = runBlocking {
        RuntimeEnvironment.getApplication().getSharedPreferences("project_goals", 0).edit()
            .putString(tree.toString(), "{not json").commit()
        val files = ProjectStateFiles(workspace)
        files.write(GoalDocument.PATH, "# Goal\nShip the docs\n\n## State\nactive")
        val loaded = SessionGoalStore(RuntimeEnvironment.getApplication())
            .loadProject(tree.toString(), files::loadLegacyGoal)
        assertNotNull(loaded)
        assertEquals("Ship the docs", loaded?.text)
    }

    @Test fun aLegacyWorkspaceRunJournalIsImportedAndTheMirrorRemoved() = runBlocking {
        val files = ProjectStateFiles(workspace)
        var run = RunMachine.begin("run-1", workspace.tree.toString(), "Build the feature",
            now = 1, sessionId = "chat")
        run = RunMachine.start(run, now = 2)
        run = RunMachine.step(run, "read the fixture", now = 3)
        val legacy = kotlinx.serialization.json.Json { encodeDefaults = true }
            .encodeToString(RunRecord.serializer(), run)
        files.write("${RunJournal.ROOT}/run-1/run.json", legacy)
        val privateDir = File(RuntimeEnvironment.getApplication().filesDir,
            "run-journal-import-${System.nanoTime()}")
        try {
            val recovered = RunJournal(DirectoryRunStorage(privateDir), ProjectRunStorage(files))
                .recoverLatest("chat")
            assertNotNull(recovered)
            assertEquals(RunPauseReason.Interrupted, recovered!!.pause)
            assertEquals(1, recovered.lastCompletedStep)
            assertTrue(File(privateDir, "${RunJournal.ROOT}/run-1/run.json").isFile)
            assertNull(files.read("${RunJournal.ROOT}/run-1/run.json"))
        } finally {
            privateDir.deleteRecursively()
        }
    }

    @Test fun memoryRefusalAndForgetDoNotTouchTheOriginalFile() = runBlocking {
        val files = ProjectStateFiles(workspace)
        files.saveMemory(MemoryFormat.render(listOf("stack: Kotlin", "gotcha: one")))
        val before = files.loadMemory()
        val refused = MemoryFormat.append(before, "password = supersecret123")
        assertTrue(refused is MemoryFormat.Append.Refused)
        assertEquals(before, files.loadMemory())
        val forgotten = MemoryFormat.forget(before, 1)
        assertFalse(MemoryFormat.facts(forgotten).contains("gotcha: one"))
    }
}
