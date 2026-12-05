package com.kaiser.rivet.runtime

import com.kaiser.rivet.agent.AgentToolEffect
import com.kaiser.rivet.agent.CommandWorktreeBudget
import com.kaiser.rivet.agent.withProjectDeadline
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolExecutor
import com.kaiser.rivet.agent.SafAgentWorkspace
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.WorkspaceText
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspacePath
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class WorkspaceMirrorTest {
    private lateinit var provider: TestDocumentsProvider
    private lateinit var workspace: SafWorkspace
    private lateinit var app: Context
    private lateinit var files: File
    private val tree = DocumentsContract.buildTreeDocumentUri("com.kaiser.rivet.mirrortest", "root")

    @Before fun setup() {
        val base = RuntimeEnvironment.getApplication()
        files = Files.createTempDirectory(base.cacheDir.toPath(), "mirror-fixture").toFile()
        app = object : ContextWrapper(base) { override fun getFilesDir(): File = files }
        val info = ProviderInfo().apply {
            authority = tree.authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }
        provider = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(info).get()
        val resolver = base.contentResolver
        resolver.takePersistableUriPermission(tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        workspace = SafWorkspace(resolver, tree)
    }

    @After fun cleanup() { files.deleteRecursively() }

    private fun path(value: String) = WorkspacePath.parse(value)

    @Test fun commandReportsRefusedLargeReplacementEvenAfterExitZero() = runBlocking {
        val selection = com.kaiser.rivet.workspace.WorkspaceSelection(app)
        selection.select(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        val entry = workspace.createFile(path("archive.bin"))
        val original = ByteArray(9 * 1024 * 1024) { 42 }
        val document = provider.nodes.getValue(entry.documentId).bytes
        document.writeBytes(original)
        val runtime = RuntimeController(app, selection)
        runtime.commandProcess = object : CommandProcess() {
            override suspend fun run(command: String, cwd: String, environment: Array<String>, timeoutMs: Long?,
                onOutput: ((String, String) -> Unit)?, memoryCapBytes: Long?,
                onChunk: ((Boolean, ByteArray, Int) -> Unit)?, onStarted: () -> Unit): CommandOutput {
                File(cwd, "archive.bin").writeText("Replacement")
                return CommandOutput(0, "Written to the shell worktree", "", false, false, false)
            }
        }
        val executor = AgentToolExecutor(SafAgentWorkspace(workspace), runCommand = runtime::runCommand)
        val result = executor.prepare(AgentToolCall("replace", "run_command", """{"command":"replace archive.bin"}""")).execute()
        assertArrayEquals(original, document.readBytes())
        assertTrue(result.content, result.error)
        assertTrue(result.content.contains("\"error\":\"replace_too_large\""))
        assertTrue(result.content.contains("\"sync_path\":\"archive.bin\""))
        assertTrue(result.content.contains("\"exit_code\":0"))
    }

    @Test fun foregroundTimeoutStopsTheProcessWithoutHoldingTerminalAdmission() = runBlocking {
        val selection = com.kaiser.rivet.workspace.WorkspaceSelection(app)
        selection.select(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        val registry = ManagedProcesses()
        registry.onForegroundServiceStarted(true)
        val runtime = RuntimeController(app, selection, registry)
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        var starts = 0
        runtime.commandProcess = object : CommandProcess() {
            override suspend fun run(command: String, cwd: String, environment: Array<String>, timeoutMs: Long?,
                onOutput: ((String, String) -> Unit)?, memoryCapBytes: Long?,
                onChunk: ((Boolean, ByteArray, Int) -> Unit)?, onStarted: () -> Unit): CommandOutput {
                starts++
                onStarted()
                onChunk?.invoke(false, "partial".toByteArray(), 7)
                started.complete(Unit)
                try {
                    if (timeoutMs == null) kotlinx.coroutines.awaitCancellation()
                    delay(timeoutMs)
                    return CommandOutput(0, "partial", "", false, false, true)
                } finally {
                    stopped.complete(Unit)
                }
            }
        }
        val shell = Job()
        val command = async { runtime.runCommand("fake command", "", 1_000L) }
        try {
            withTimeout(3_000) { started.await() }
            val terminal = withTimeout(750) { runtime.openTerminal(shell) }
            assertNull(terminal.error)
            val launch = withTimeout(3_000) { command.await() }
            assertNull(launch.processId)
            assertTrue(launch.timedOut)
            assertTrue(stopped.isCompleted)
            assertEquals("partial", launch.stdout)
            val entries = registry.processes.value
            assertFalse(entries.any { it.kind == ManagedProcessKind.Background })
            val entry = entries.single { it.commandForDisplay == "fake command" }
            assertEquals(ManagedProcessKind.Command, entry.kind)
            assertEquals(ManagedProcessStatus.Failed, entry.status)
            assertEquals(1, starts)
        } finally {
            shell.cancel()
        }
    }

    @Test fun foregroundCommandSyncsItsOwnProjectAfterViewingAnother() = runBlocking {
        val selection = com.kaiser.rivet.workspace.WorkspaceSelection(app)
        selection.select(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        val runtime = RuntimeController(app, selection)
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        runtime.commandProcess = object : CommandProcess() {
            override suspend fun run(command: String, cwd: String, environment: Array<String>, timeoutMs: Long?,
                onOutput: ((String, String) -> Unit)?, memoryCapBytes: Long?,
                onChunk: ((Boolean, ByteArray, Int) -> Unit)?, onStarted: () -> Unit): CommandOutput {
                started.complete(Unit)
                finish.await()
                File(cwd, "from-command.txt").writeText("hello")
                return CommandOutput(0, "", "", false, false, false)
            }
        }
        val command = async {
            withContext(TurnRunContext("session-a", tree.toString())) {
                runtime.runCommand("fake command", "", 30_000L)
            }
        }
        try {
            withTimeout(3_000) { started.await() }
            val other = DocumentsContract.buildTreeDocumentUri(tree.authority, "other-project")
            app.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit()
                .putString("tree", other.toString()).commit()
            finish.complete(Unit)
            val result = withTimeout(10_000) { command.await() }
            assertNotEquals("pending", result.sync)
            assertTrue(provider.nodes.values.any { it.name == "from-command.txt" })
        } finally {
            finish.complete(Unit)
            app.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit()
                .putString("tree", tree.toString()).commit()
        }
    }

    private fun mirror() = WorkspaceMirror(app, workspace) { true }

    @Test fun wideMirrorSnapshotsUseOneChildQueryPerDirectoryPass() = runBlocking {
        val directory = workspace.createDirectory(path("many"))
        val bytes = File(files, "fixture.txt").apply { writeText("fixture") }
        repeat(512) { index ->
            provider.nodes["fixture-$index"] = TestDocumentsProvider.Node("$index.txt", directory.documentId, false, bytes)
        }
        provider.childQueries = 0
        val mirror = mirror()
        mirror.prepare()
        mirror.prepare()

        assertEquals(512, File(mirror.worktree, "many").list()?.size)
        assertTrue("${provider.childQueries} child queries for one directory and its root", provider.childQueries <= 6)
    }

    @Test fun runCheckpointWalkReleasesGlobalRuntimeOperations() = runBlocking {
        val runtime = RuntimeController(app)
        var inspected = false
        provider.afterChildQuery = {
            inspected = true
            assertFalse("SAF cursor must not hold the global operations mutex", runtime.isOperationsLocked())
        }
        runtime.beginRunCheckpoint(tree.toString(), "lock-test", 0, "Before turn")
        assertTrue(inspected)
    }

    @Test fun postCheckpointDoesNotListUntouchedDirectoryTrees() = runBlocking {
        repeat(25) { index ->
            val parent = provider.createDocument("root", DocumentsContract.Document.MIME_TYPE_DIR, "other-$index")
            val document = provider.createDocument(parent, "text/plain", "original.txt")
            provider.nodes.getValue(document).bytes.writeText("before")
        }
        val gate = RunCheckpointGate(RuntimeController(app)).apply { beginTurn(tree.toString(), null, "fixture") }
        val call = AgentToolCall("create", "create_file", """{"path":"added.txt","content":"proof"}""")
        assertNull(gate.beforeMutation(call = call))
        source("added.txt", "proof".toByteArray())
        val before = provider.childQueries
        gate.afterMutation(call = call, result = com.kaiser.rivet.agent.AgentToolResult(
            call.id, call.name, """{"path":"added.txt"}"""))
        assertTrue("post checkpoint issued ${provider.childQueries - before} directory queries",
            provider.childQueries - before <= 3)
        val checkpoint = gate.finishTurnCheckpoint() as TurnCheckpointOutcome.Finished
        assertTrue(checkpoint.hasChanges)
    }

    @Test fun savedCreationKeepsUndoWhenTheProviderFailsAfterMutation() = runBlocking {
        source("original.txt", "keep".toByteArray())
        val selection = com.kaiser.rivet.workspace.WorkspaceSelection(app)
        selection.select(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        val runtime = RuntimeController(app, selection)
        val gate = RunCheckpointGate(runtime).apply { beginTurn(tree.toString(), null, "creation") }
        val call = AgentToolCall("create", "create_file", """{"path":"notes/new.txt","content":"saved"}""")
        assertNull(gate.beforeMutation(call = call))
        val result = AgentToolExecutor(SafAgentWorkspace(workspace)).prepare(call).execute()
        assertFalse(result.content, result.error)
        gate.afterMutation(call = call, result = result)

        provider.afterChildQuery = { throw java.io.IOException("Provider disconnected after the write") }
        try {
            assertTrue((gate.finishTurnCheckpoint() as TurnCheckpointOutcome.Finished).hasChanges)
        } finally {
            provider.afterChildQuery = null
        }
        val checkpoint = requireNotNull(runtime.latestCheckpoint())
        assertEquals(setOf("notes/new.txt"), checkpoint.after.orEmpty().filterValues { !it.directory }.keys -
            checkpoint.before.keys)
        assertEquals(MirrorSync.Ok, runtime.undoLastCheckpoint().state)
        assertFalse(provider.nodes.values.any { it.name == "new.txt" || it.name == "notes" })
        assertEquals("keep", String(bytes("original.txt")))
    }

    @Test fun warmMirrorOnlyReadsTheChangedDocumentAsTheTreeGrows() = runBlocking {
        val reads = java.util.concurrent.atomic.AtomicInteger()
        provider.beforeOpenDocument = { _, mode -> if (mode == "r") reads.incrementAndGet() }
        val edited = provider.createDocument("root", "text/plain", "edited.txt")
        val changed = provider.nodes.getValue(edited).bytes
        changed.writeText("original")
        var previous = 1
        for (size in listOf(100, 5_100)) {
            for (index in previous until size) {
                val id = provider.createDocument("root", "text/plain", "fixture-$index.txt")
                provider.nodes.getValue(id).bytes.writeText("fixture")
            }
            mirror().prepare()
            reads.set(0)
            changed.writeText("changed at $size")
            val reopened = mirror().prepare()
            assertFalse(reopened.dirty)
            assertEquals("changed at $size", File(reopened.worktree, "edited.txt").readText())
            assertEquals("$size entries", 2, reads.get())
            previous = size
        }
    }

    @Test fun coldMirrorReadsEachDocumentOnce() = runBlocking {
        repeat(100) { index ->
            val id = provider.createDocument("root", "text/plain", "fixture-$index.txt")
            provider.nodes.getValue(id).bytes.writeText("fixture $index")
        }
        val reads = java.util.concurrent.atomic.AtomicInteger()
        provider.beforeOpenDocument = { _, mode -> if (mode == "r") reads.incrementAndGet() }
        val ready = mirror().prepare()
        assertFalse(ready.dirty)
        assertEquals(100, reads.get())
    }

    @Test fun firstCreateWithARunDoesNotReadUntouchedSafDocuments() = runBlocking {
        val selection = com.kaiser.rivet.workspace.WorkspaceSelection(app)
        selection.select(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        repeat(5_100) { index ->
            val id = provider.createDocument("root", "text/plain", "fixture-$index.txt")
            provider.nodes.getValue(id).bytes.writeText("fixture $index")
        }
        val runtimeContext = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
        }
        val runtime = RuntimeController(runtimeContext, selection)
        val gate = RunCheckpointGate(runtime)
        val identity = tree.toString()
        val executor = AgentToolExecutor(SafAgentWorkspace(workspace))
        gate.startRun(identity, "run", "Create a note", resuming = false, deferCheckpoint = true)
        gate.beginTurn(identity, "run", "session")

        var reads = 0
        provider.beforeOpenDocument = { _, mode ->
            if (mode == "r") {
                reads++
                Thread.sleep(5)
            }
        }
        val call = AgentToolCall("create", "create_file", """{"path":"note.txt","content":"new note"}""")
        withTimeout(120_000) {
            assertNull(gate.beforeMutation(call = call))
            assertEquals("The checkpoint must leave unrelated SAF content alone", 0, reads)
            val result = executor.prepare(call).execute()
            assertFalse(result.content, result.error)
            gate.afterMutation(call = call, result = result)
            val readsAfterFirstCreate = reads
            val second = AgentToolCall("second", "create_file", """{"path":"second.txt","content":"another note"}""")
            assertNull(gate.beforeMutation(call = second))
            assertEquals("A later create must not reread the first file", readsAfterFirstCreate, reads)
            val secondResult = executor.prepare(second).execute()
            assertFalse(secondResult.content, secondResult.error)
            gate.afterMutation(call = second, result = secondResult)
            assertTrue((gate.finishTurnCheckpoint() as TurnCheckpointOutcome.Finished).hasChanges)
            gate.finishRunCheckpoint()
            assertEquals(setOf("note.txt", "second.txt"), runtime.runCheckpointHistory(workspaceId = identity)
                .single().after.orEmpty().keys)
            assertEquals(MirrorSync.Ok, runtime.undoLastCheckpoint().state)
            assertFalse(provider.nodes.values.any { it.name == "note.txt" })
        }
    }

    @Test fun turnUndoDoesNotWaitForTheRunArchiveAndRestoreKeepsUnrelatedFiles() = runBlocking {
        val selection = com.kaiser.rivet.workspace.WorkspaceSelection(app)
        selection.select(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        source("empty.txt", ByteArray(0))
        val runtime = RuntimeController(app, selection)
        val identity = tree.toString()
        val gate = RunCheckpointGate(runtime)
        gate.startRun(identity, "run", "Change two files", resuming = false, deferCheckpoint = true)
        gate.beginTurn(identity, "run", "session")
        val executor = AgentToolExecutor(SafAgentWorkspace(workspace))
        val calls = listOf(
            AgentToolCall("create", "create_file", """{"path":"note.txt","content":"note"}"""),
            AgentToolCall("delete", "delete_path", """{"path":"empty.txt"}"""),
        )
        for (call in calls) {
            assertNull(gate.beforeMutation(call = call))
            val result = executor.prepare(call).execute()
            assertFalse(result.content, result.error)
            gate.afterMutation(call = call, result = result)
        }
        val archiveLock = RuntimeController::class.java.getDeclaredMethod("archiveLock", String::class.java)
            .apply { isAccessible = true }.invoke(runtime, identity) as kotlinx.coroutines.sync.Mutex
        assertTrue(gate.canUndoDelete("empty.txt"))
        archiveLock.lock()
        try {
            val outcome = kotlinx.coroutines.withTimeoutOrNull(2_000) { gate.finishTurnCheckpoint() }
            assertTrue(outcome is TurnCheckpointOutcome.Finished && outcome.hasChanges)
        } finally {
            archiveLock.unlock()
        }
        gate.finishRunCheckpoint()
        source("unrelated.txt", "Keep me".toByteArray())
        val checkpoint = runtime.runCheckpointHistory(workspaceId = identity).single()
        assertEquals(setOf("empty.txt", "note.txt"), runtime.restoreRunCheckpoint(checkpoint).restored.toSet())
        assertEquals(0, bytes("empty.txt").size)
        assertEquals("Keep me", String(bytes("unrelated.txt")))
        assertFalse(provider.nodes.values.any { it.name == "note.txt" })
    }

    @Test fun coldLargeCommandWaitsForOnePreparationAndRuns() = runBlocking {
        val runtime = commandFixtureRuntime()
        repeat(5_100) { index ->
            val id = provider.createDocument("root", "text/plain", "fixture-$index.txt")
            provider.nodes.getValue(id).bytes.writeText("fixture $index")
        }
        val opens = java.util.concurrent.atomic.AtomicInteger()
        provider.beforeOpenDocument = { _, mode ->
            if (mode == "r") {
                opens.incrementAndGet()
                Thread.sleep(10)
            }
        }
        val executed = java.util.concurrent.atomic.AtomicInteger()
        runtime.commandProcess = testCommandProcess { cwd ->
            assertTrue(File(cwd, "fixture-5099.txt").isFile)
            executed.incrementAndGet()
        }
        val call = AgentToolCall("run", "run_command", """{"command":"true","timeout_ms":2000}""")
        val result = withTimeout(180_000) {
            withContext(TurnRunContext("cold-command", tree.toString()) + CommandWorktreeBudget) {
                call.withProjectDeadline(AgentToolEffect.ForegroundCommand) {
                    runtime.runCommand("true", "", 2_000)
                }
            }
        }

        assertNull(result.error)
        assertEquals(0, result.exitCode)
        assertEquals(1, executed.get())
        assertEquals("Each SAF document should be opened once", 5_100, opens.get())
    }

    @Test fun cancellingACommandWaitKeepsTheProjectCopyForTheNextCaller() = runBlocking {
        val runtime = commandFixtureRuntime()
        repeat(20) { index ->
            val id = provider.createDocument("root", "text/plain", "fixture-$index.txt")
            provider.nodes.getValue(id).bytes.writeText("fixture $index")
        }
        val firstOpen = CompletableDeferred<Unit>()
        val copyingAfterCancellation = CompletableDeferred<Unit>()
        val releaseOpen = java.util.concurrent.CountDownLatch(1)
        val opens = java.util.concurrent.atomic.AtomicInteger()
        provider.beforeOpenDocument = { _, mode ->
            if (mode == "r") {
                when (opens.incrementAndGet()) {
                    1 -> {
                        firstOpen.complete(Unit)
                        assertTrue(releaseOpen.await(10, java.util.concurrent.TimeUnit.SECONDS))
                    }
                    10 -> copyingAfterCancellation.complete(Unit)
                }
                Thread.sleep(10)
            }
        }
        val executed = java.util.concurrent.atomic.AtomicInteger()
        runtime.commandProcess = testCommandProcess { executed.incrementAndGet() }

        val abandoned = async { runtime.runCommand("true", "", 2_000) }
        try {
            withTimeout(10_000) { firstOpen.await() }
            abandoned.cancelAndJoin()
        } finally {
            releaseOpen.countDown()
        }
        withTimeout(10_000) { copyingAfterCancellation.await() }
        val result = withTimeout(10_000) { runtime.runCommand("true", "", 2_000) }

        assertNull(result.error)
        assertEquals(1, executed.get())
        assertEquals(20, opens.get())
    }

    private suspend fun commandFixtureRuntime(): RuntimeController {
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
        }
        val selection = com.kaiser.rivet.workspace.WorkspaceSelection(context)
        selection.select(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        return RuntimeController(context, selection)
    }

    private fun testCommandProcess(execute: (String) -> Unit): CommandProcess = object : CommandProcess() {
        override suspend fun run(command: String, cwd: String, environment: Array<String>, timeoutMs: Long?,
            onOutput: ((String, String) -> Unit)?, memoryCapBytes: Long?,
            onChunk: ((Boolean, ByteArray, Int) -> Unit)?, onStarted: () -> Unit): CommandOutput {
            onStarted()
            execute(cwd)
            return CommandOutput(0, "ran", "", false, false, false)
        }
    }

    @Test fun retainedLargeCommandRebuildsUnreadableSafIndexAndRuns() = runBlocking {
        val runtime = commandFixtureRuntime()
        val documents = List(5_100) { index ->
            val id = provider.createDocument("root", "text/plain", "fixture-$index.txt")
            provider.nodes.getValue(id).bytes.apply { writeText("fixture $index") }
        }
        val installed = WorkspaceMirror(app, workspace) { true }.prepare()
        val fingerprints = installed.worktree.parentFile!!.parentFile!!.resolve("saf-fingerprints.json")
        assertTrue(fingerprints.isFile)
        fingerprints.writeText("{")
        documents.first().writeText("updated 0")
        documents.take(5_000).forEach { assertTrue(it.setLastModified(0L)) }

        val opens = java.util.concurrent.atomic.AtomicInteger()
        val distinct = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        provider.beforeOpenDocument = { id, mode ->
            if (mode == "r") {
                opens.incrementAndGet()
                distinct.add(id)
                Thread.sleep(10)
            }
        }
        val executed = java.util.concurrent.atomic.AtomicInteger()
        runtime.commandProcess = testCommandProcess { cwd ->
            assertEquals("updated 0", File(cwd, "fixture-0.txt").readText())
            executed.incrementAndGet()
        }
        val call = AgentToolCall("run", "run_command", """{"command":"ls","timeout_ms":2000}""")
        val result = withTimeout(180_000) {
            withContext(TurnRunContext("retained-command", tree.toString()) + CommandWorktreeBudget) {
                call.withProjectDeadline(AgentToolEffect.ForegroundCommand) {
                    runtime.runCommand("ls", "", 2_000)
                }
            }
        }

        assertNull(result.error)
        assertEquals(0, result.exitCode)
        assertEquals("ran", result.stdout)
        assertEquals("no_changes", result.sync)
        assertEquals(1, executed.get())
        assertEquals(5_100, distinct.size)
        assertTrue("Unexpected repeated SAF opens: ${opens.get()}", opens.get() in 5_100..5_103)
        assertTrue(fingerprints.readText().contains("fixture-5099.txt"))
    }

    @Test fun interruptedWarmValidationPersistsCompletedFingerprints() = runBlocking {
        repeat(12) { source("file-$it.txt", "fixture $it".toByteArray()) }
        val installed = WorkspaceMirror(app, workspace) { true }.prepare()
        val fingerprints = installed.worktree.parentFile!!.parentFile!!.resolve("saf-fingerprints.json")
        fingerprints.writeText("{")

        val opens = mutableListOf<String>()
        provider.beforeOpenDocument = { id, mode ->
            if (mode == "r") {
                if (opens.size == 6) throw kotlinx.coroutines.CancellationException("Interrupted validation")
                opens += id
            }
        }
        val interrupted = runCatching { WorkspaceMirror(app, workspace) { true }.prepare() }
        assertTrue(interrupted.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        val completed = opens.toSet()
        opens.clear()

        provider.beforeOpenDocument = { id, mode -> if (mode == "r") opens += id }
        assertFalse(WorkspaceMirror(app, workspace) { true }.prepare().dirty)
        assertEquals(6, opens.size)
        assertTrue(completed.intersect(opens.toSet()).isEmpty())
    }

    @Test fun interruptedColdMirrorReusesCompletedSafCopies() = runBlocking {
        repeat(12) { source("file-$it.txt", "fixture $it".toByteArray()) }
        val mirror = WorkspaceMirror(app, workspace) { true }
        val read = mutableListOf<String>()
        provider.beforeOpenDocument = { id, mode ->
            if (mode == "r") {
                if (read.size == 6) throw kotlinx.coroutines.CancellationException("Interrupted preparation")
                read += id
            }
        }
        val failure = runCatching { mirror.prepare() }.exceptionOrNull()
        assertTrue(failure is kotlinx.coroutines.CancellationException)
        val first = read.toSet()
        read.clear()
        provider.beforeOpenDocument = { id, mode -> if (mode == "r") read += id }
        assertFalse(mirror.prepare().dirty)
        assertEquals(6, read.size)
        assertTrue(first.intersect(read.toSet()).isEmpty())
    }

    @Test fun largeProjectCanCreateEditAndRunWithUndo() = runBlocking {
        val selection = com.kaiser.rivet.workspace.WorkspaceSelection(app)
        selection.select(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        repeat(5_100) { index ->
            val id = provider.createDocument("root", "text/plain", "fixture-$index.txt")
            provider.nodes.getValue(id).bytes.writeText("fixture $index")
        }
        var reads = 0
        provider.beforeOpenDocument = { _, mode ->
            if (mode == "r" && reads++ < 5_100) Thread.sleep(2)
        }
        val runtime = RuntimeController(app, selection)
        runtime.commandProcess = object : CommandProcess() {
            override suspend fun run(command: String, cwd: String, environment: Array<String>, timeoutMs: Long?,
                onOutput: ((String, String) -> Unit)?, memoryCapBytes: Long?,
                onChunk: ((Boolean, ByteArray, Int) -> Unit)?, onStarted: () -> Unit): CommandOutput {
                File(cwd, "ran.txt").writeText(File(cwd, "note.txt").readText())
                return CommandOutput(0, "Copied note.txt", "", false, false, false)
            }
        }
        val checkpoints = RunCheckpointGate(runtime).apply { beginTurn(tree.toString(), null, "large") }
        val executor = AgentToolExecutor(SafAgentWorkspace(workspace), runCommand = { command, cwd, timeout ->
            runtime.runCheckpointedCommand(command, cwd, timeout, checkpoints.commandCheckpointId())
        })
        val originalHash = WorkspaceText.sha256("first".toByteArray())
        val calls = listOf(
            AgentToolCall("create", "create_file", """{"path":"note.txt","content":"first"}"""),
            AgentToolCall("edit", "write_file",
                """{"path":"note.txt","content":"edited","expected_sha256":"$originalHash"}"""),
            AgentToolCall("run", "run_command", """{"command":"cp note.txt ran.txt","timeout_ms":30000}"""),
        )
        val failures = mutableListOf<String>()
        var next = 0
        val loop = AgentLoop(
            requestModel = { messages, _, _ ->
                messages.last().toolResults.filter { it.error }.forEach { failures += it.content }
                val call = calls.getOrNull(next++)
                if (call != null && failures.isEmpty()) AgentResponse(toolCalls = listOf(call))
                else AgentResponse(text = "Finished")
            },
            prepareTool = executor::prepare,
            requestApproval = { true },
            beforeMutation = { checkpoints.beforeMutation(call = it) },
            afterMutation = { call, result -> checkpoints.afterMutation(call = call, result = result) },
        )
        withTimeout(120_000) {
            withContext(TurnRunContext("large", tree.toString()) + com.kaiser.rivet.agent.CommandWorktreeBudget) {
                loop.run(listOf(AgentMessage.user("Create, edit, and copy the note")), emptyList())
            }
            assertTrue(failures.toString(), failures.isEmpty())
            assertEquals("edited", String(bytes("note.txt")))
            assertEquals("edited", String(bytes("ran.txt")))
            val sealed = checkpoints.finishTurnCheckpoint()
            assertTrue(sealed.toString(), sealed is TurnCheckpointOutcome.Finished && sealed.hasChanges)
            assertEquals(MirrorSync.Ok, runtime.undoLastCheckpoint().state)
            assertFalse(provider.nodes.values.any { it.name == "note.txt" || it.name == "ran.txt" })
            assertEquals("fixture 5099", String(bytes("fixture-5099.txt")))
        }
    }

    private suspend fun source(value: String, bytes: ByteArray) {
        val entry = workspace.createFile(path(value))
        provider.nodes[entry.documentId]!!.bytes.writeBytes(bytes)
    }
    private suspend fun overwriteSource(value: String, bytes: ByteArray) {
        val entry = workspace.stat(path(value))
        val current = workspace.copyFileTo(path(value), ByteArrayOutputStream())
        workspace.writeFileFrom(path(value), java.io.ByteArrayInputStream(bytes),
            current.sha256, entry.documentId)
    }
    private suspend fun bytes(value: String): ByteArray {
        val output = ByteArrayOutputStream()
        workspace.copyFileTo(path(value), output)
        return output.toByteArray()
    }

    @Test fun materializesTextBinaryNestedUnicodeAndEmptyFiles() = runBlocking {
        workspace.createDirectory(path("src"))
        workspace.createDirectory(path("src/δ"))
        source("src/δ/name.ts", "const n = 'δ';\n".toByteArray())
        source("src/icon.png", byteArrayOf(0, 0xFF.toByte(), 0x80.toByte(), 1))
        source("empty", byteArrayOf())

        val ready = mirror().prepare()

        assertFalse(ready.dirty)
        assertArrayEquals("const n = 'δ';\n".toByteArray(), File(ready.worktree, "src/δ/name.ts").readBytes())
        assertArrayEquals(byteArrayOf(0, 0xFF.toByte(), 0x80.toByte(), 1), File(ready.worktree, "src/icon.png").readBytes())
        assertEquals(0, File(ready.worktree, "empty").length())
    }

    @Test fun createdModifiedAndDeletedMirrorFilesSyncToSaf() = runBlocking {
        workspace.createDirectory(path("src"))
        source("src/old.txt", "old".toByteArray())
        source("remove.txt", "remove".toByteArray())
        val mirror = mirror()
        val root = mirror.prepare().worktree
        File(root, "src/old.txt").writeText("new")
        File(root, "remove.txt").delete()
        File(root, "src/nested").mkdir()
        File(root, "src/nested/new.bin").writeBytes(byteArrayOf(0, 1, 2, 0xFF.toByte()))

        assertEquals(MirrorSync.Ok, mirror.sync().state)
        assertArrayEquals("new".toByteArray(), bytes("src/old.txt"))
        assertArrayEquals(byteArrayOf(0, 1, 2, 0xFF.toByte()), bytes("src/nested/new.bin"))
        assertFalse(workspace.listDirectory(WorkspacePath.ROOT).any { it.path.value == "remove.txt" })
        assertFalse(mirror.hasLocalChanges())
    }

    @Test fun checkpointUndoRestoresBinaryAndDeletedFilesThroughSafSync() = runBlocking {
        val original = byteArrayOf(0, 1, 2, 0xFF.toByte())
        source("asset.bin", original)
        source("delete.txt", "keep".toByteArray())
        val mirror = mirror()
        val root = mirror.prepare().worktree
        val store = TurnCheckpoint(File(files, "checkpoints"), tree.toString())
        val id = store.begin(root)
        File(root, "asset.bin").writeBytes(byteArrayOf(8, 9))
        File(root, "delete.txt").delete()
        assertEquals(MirrorSync.Ok, mirror.sync().state)
        assertTrue(store.finish(id, mirror.prepare().worktree))

        val stage = store.stageUndo(store.latest()!!, mirror.prepare().worktree)
        mirror.installCheckpoint(stage)
        assertEquals(MirrorSync.Ok, mirror.sync().state)
        assertArrayEquals(original, bytes("asset.bin"))
        assertArrayEquals("keep".toByteArray(), bytes("delete.txt"))
    }

    @Test fun checkpointUndoRefusesExternalEditAfterAgentTurn() = runBlocking {
        source("file.txt", "before".toByteArray())
        val mirror = mirror()
        val root = mirror.prepare().worktree
        val store = TurnCheckpoint(File(files, "checkpoints"), tree.toString())
        val id = store.begin(root)
        File(root, "file.txt").writeText("agent")
        assertEquals(MirrorSync.Ok, mirror.sync().state)
        store.finish(id, mirror.prepare().worktree)
        provider.nodes.values.first { it.name == "file.txt" }.bytes.writeText("external")

        try { store.stageUndo(store.latest()!!, mirror.prepare().worktree); fail("Expected conflict") }
        catch (error: CheckpointFailure) { assertEquals("undo_conflict", error.code) }
        assertArrayEquals("external".toByteArray(), bytes("file.txt"))
    }

    @Test fun externalChangeConflictsAndPreservesBothCopies() = runBlocking {
        source("file.txt", "base".toByteArray())
        val mirror = mirror()
        val local = File(mirror.prepare().worktree, "file.txt")
        local.writeText("mirror work")
        provider.nodes.values.first { it.name == "file.txt" }.bytes.writeText("outside work")

        val result = mirror.sync()

        assertEquals(MirrorSync.Conflict, result.state)
        assertEquals("file.txt", result.path)
        assertArrayEquals("outside work".toByteArray(), bytes("file.txt"))
        assertEquals("mirror work", local.readText())
        // F12: the blocked path must not mark the whole tree dirty, or reads stop too.
        assertFalse(mirror.hasLocalChanges())
        // ...and the next prepare() must not reload SAF over the blocked local copy.
        val ready = mirror.prepare()
        assertEquals("mirror work", File(ready.worktree, "file.txt").readText())
        assertEquals(MirrorSync.Conflict, mirror.sync().state)
        assertArrayEquals("outside work".toByteArray(), bytes("file.txt"))
        assertEquals("mirror work", local.readText())
    }

    @Test fun retryResumesAfterProviderFailureWithoutOverwritingExternalChanges() = runBlocking {
        source("a.txt", "before a".toByteArray())
        source("b.txt", "before b".toByteArray())
        val mirror = mirror()
        val root = mirror.prepare().worktree
        File(root, "a.txt").writeText("after a")
        File(root, "b.txt").writeText("after b")
        provider.rejectWriteOnceFor = "b.txt"

        assertEquals(MirrorSync.Failed, mirror.sync().state)
        assertEquals("after a", String(bytes("a.txt")))
        assertEquals("before b", String(bytes("b.txt")))

        assertEquals(MirrorSync.Ok, mirror.sync().state)
        assertEquals("after a", String(bytes("a.txt")))
        assertEquals("after b", String(bytes("b.txt")))
        assertFalse(mirror.hasLocalChanges())
    }

    @Test fun createdEmptySafFileResumesAfterWriteFailureAndProcessReconstruction() = runBlocking {
        provider.renameSupported = false
        val first = mirror()
        File(first.prepare().worktree, "new.txt").writeText("target content")
        provider.rejectWriteOnceFor = "new.txt"

        assertEquals(MirrorSync.Failed, first.sync().state)
        assertEquals(2, provider.createCalls)
        assertArrayEquals(byteArrayOf(), bytes("new.txt"))
        assertTrue(files.walkTopDown().any { it.name == "partial-create.json" })

        val restored = mirror()
        assertTrue(restored.prepare().dirty)
        assertEquals(MirrorSync.Ok, restored.sync().state)
        assertEquals(2, provider.createCalls)
        assertEquals("target content", String(bytes("new.txt")))
        assertFalse(restored.hasLocalChanges())
        assertFalse(files.walkTopDown().any { it.name == "partial-create.json" })
        provider.nodes.values.first { it.name == "new.txt" }.bytes.writeText("outside later")
        assertFalse(mirror().prepare().dirty)
        assertEquals("outside later", File(restored.worktree, "new.txt").readText())
    }

    @Test fun createdEmptySafFileResumesInSameProcess() = runBlocking {
        provider.renameSupported = false
        val mirror = mirror()
        File(mirror.prepare().worktree, "new.txt").writeText("target")
        provider.rejectWriteOnceFor = "new.txt"

        assertEquals(MirrorSync.Failed, mirror.sync().state)
        assertEquals(MirrorSync.Ok, mirror.sync().state)
        assertEquals(2, provider.createCalls)
        assertEquals("target", String(bytes("new.txt")))
    }

    @Test fun partialCreateReceiptCannotOverwriteChangedOrReplacedSafFile() = runBlocking {
        provider.renameSupported = false
        val mirror = mirror()
        File(mirror.prepare().worktree, "new.txt").writeText("target content")
        provider.rejectWriteOnceFor = "new.txt"
        assertEquals(MirrorSync.Failed, mirror.sync().state)
        provider.nodes.values.first { it.name == "new.txt" }.bytes.writeText("external")

        assertEquals(MirrorSync.Conflict, mirror().sync().state)
        assertEquals("external", String(bytes("new.txt")))
        assertFalse(files.walkTopDown().any { it.name == "partial-create.json" })

        workspace.delete(path("new.txt"))
        workspace.createFile(path("new.txt"))
        assertEquals(MirrorSync.Conflict, mirror().sync().state)
        assertEquals(3, provider.createCalls)
    }

    @Test fun partialCreateReceiptRejectsChangedLocalTarget() = runBlocking {
        provider.renameSupported = false
        val mirror = mirror()
        val local = File(mirror.prepare().worktree, "new.txt")
        local.writeText("first target")
        provider.rejectWriteOnceFor = "new.txt"
        assertEquals(MirrorSync.Failed, mirror.sync().state)
        local.writeText("later target")

        assertEquals(MirrorSync.Conflict, mirror().sync().state)
        assertArrayEquals(byteArrayOf(), bytes("new.txt"))
        assertEquals(2, provider.createCalls)
        assertFalse(files.walkTopDown().any { it.name == "partial-create.json" })
    }

    @Test fun partialCreateReceiptRejectsDirectReplacementWithSameEmptyBytes() = runBlocking {
        provider.renameSupported = false
        val mirror = mirror()
        File(mirror.prepare().worktree, "new.txt").writeText("target")
        provider.rejectWriteOnceFor = "new.txt"
        assertEquals(MirrorSync.Failed, mirror.sync().state)
        val original = workspace.stat(path("new.txt"))
        workspace.delete(path("new.txt"))
        val replacement = workspace.createFile(path("new.txt"))
        assertFalse(original.documentId == replacement.documentId)

        assertEquals(MirrorSync.Conflict, mirror().sync().state)
        assertArrayEquals(byteArrayOf(), bytes("new.txt"))
    }

    @Test fun replacementBetweenReceiptCheckAndWriteCannotReceiveMirrorContent() = runBlocking {
        provider.renameSupported = false
        val mirror = mirror()
        File(mirror.prepare().worktree, "new.txt").writeText("target")
        provider.rejectWriteOnceFor = "new.txt"
        assertEquals(MirrorSync.Failed, mirror.sync().state)
        val previous = provider.nodes.entries.single { it.value.name == "new.txt" }
        var replaced = false
        provider.beforeOpenDocument = { documentId, _ ->
            if (documentId == previous.key) {
                provider.beforeOpenDocument = null
                // After the snapshot reads the original, the receipt check sees
                // its ID in the cursor. Replace it before the write resolves again.
                provider.afterChildQuery = {
                    provider.afterChildQuery = null
                    provider.nodes.remove(previous.key)?.bytes?.delete()
                    provider.createDocument("root", "application/octet-stream", "new.txt")
                    replaced = true
                }
            }
        }

        val result = mirror.sync()

        assertTrue(replaced)
        assertEquals(MirrorSync.Conflict, result.state)
        assertArrayEquals(byteArrayOf(), bytes("new.txt"))
    }

    @Test fun cleanMirrorRefreshesExternalChangesAndDirtyMirrorSurvivesRestart() = runBlocking {
        source("file.txt", "base".toByteArray())
        val mirror = mirror()
        val local = File(mirror.prepare().worktree, "file.txt")
        provider.nodes.values.first { it.name == "file.txt" }.bytes.writeText("outside")
        assertFalse(mirror.prepare().dirty)
        assertEquals("outside", local.readText())
        local.writeText("unsynced")
        assertTrue(mirror().prepare().dirty)
        assertEquals("unsynced", local.readText())
    }

    @Test fun refusedPublishLeavesNoEmptyDestinationOrReceiptAndCanRetry() = runBlocking {
        provider.rejectRename = true
        val mirror = mirror()
        val root = mirror.prepare().worktree
        File(root, "review.md").writeText("review")

        val failed = mirror.sync()
        assertEquals(MirrorSync.Failed, failed.state)
        assertEquals("review.md", failed.path)
        assertTrue(workspace.listDirectory(WorkspacePath.ROOT).isEmpty())
        assertFalse(files.walkTopDown().any { it.name == "partial-create.json" })
        assertEquals("review", File(root, "review.md").readText())

        provider.rejectRename = false
        assertEquals(MirrorSync.Ok, mirror().sync().state)
        assertEquals("review", String(bytes("review.md")))
        assertEquals(listOf("review.md"), workspace.listDirectory(WorkspacePath.ROOT).map { it.path.value })
    }

    @Test fun localSymlinkIsNeverFollowedIntoSaf() = runBlocking {
        val mirror = mirror()
        val root = mirror.prepare().worktree
        val outside = File(files, "outside-secret").apply { writeText("secret") }
        Files.createSymbolicLink(File(root, "link").toPath(), outside.toPath())

        val result = mirror.sync()

        // F11: the link is skipped and named, never followed into the project.
        assertTrue(result.skipped.contains("link"))
        assertTrue(workspace.listDirectory(WorkspacePath.ROOT).isEmpty())
        assertEquals("secret", outside.readText())
    }

    @Test fun deselectedWorkspaceCannotReceiveMirrorChanges() = runBlocking {
        source("file.txt", "base".toByteArray())
        var selected = true
        val mirror = WorkspaceMirror(app, workspace) { selected }
        File(mirror.prepare().worktree, "file.txt").writeText("old workspace edit")
        selected = false

        try { mirror.sync(); fail("Expected workspace change") }
        catch (error: MirrorFailure) { assertEquals("workspace_changed", error.code) }
        assertArrayEquals("base".toByteArray(), bytes("file.txt"))
        assertEquals("old workspace edit", File(mirror.worktree, "file.txt").readText())
    }

    @Test fun discardReloadsNewerSafWithoutWritingPendingBytesAndPreservesCheckpointHistory() = runBlocking {
        source("file.txt", "base".toByteArray())
        val mirror = mirror()
        val root = mirror.prepare().worktree
        val store = TurnCheckpoint(File(files, "checkpoints"), tree.toString())
        val previousId = store.begin(root)
        File(root, "file.txt").writeText("previous saved change")
        assertEquals(MirrorSync.Ok, mirror.sync().state)
        assertTrue(store.finish(previousId, mirror.prepare().worktree))
        val pendingId = store.begin(root)
        File(root, "file.txt").writeText("pending unsaved change")
        File(root, "unsaved.txt").writeText("only private")
        provider.nodes.values.first { it.name == "file.txt" }.bytes.writeText("newer external change")
        assertEquals(MirrorSync.Conflict, mirror.sync().state)
        val originalCheckpointFiles = File(files, "checkpoints").walkTopDown().filter { it.isFile }
            .associate { it.relativeTo(files).path to it.readBytes().toList() }

        val ready = mirror.discardPendingChanges()

        assertFalse(ready.dirty)
        assertFalse(mirror.hasLocalChanges())
        assertEquals("newer external change", File(ready.worktree, "file.txt").readText())
        // F12 syncs what is not blocked, so the unconflicted new file is already in the
        // project; only the blocked file keeps its pending bytes out of SAF.
        assertEquals("only private", File(ready.worktree, "unsaved.txt").readText())
        assertEquals("newer external change", String(bytes("file.txt")))
        assertEquals(listOf("file.txt", "unsaved.txt"),
            workspace.listDirectory(WorkspacePath.ROOT).map { it.path.value }.sorted())
        assertEquals(originalCheckpointFiles, File(files, "checkpoints").walkTopDown().filter { it.isFile }
            .associate { it.relativeTo(files).path to it.readBytes().toList() })
        assertEquals(previousId, store.latest()!!.id)
        assertFalse(store.latest()!!.undone)
        assertFalse(java.io.File(files, "checkpoints").walkTopDown().any {
            it.name == "checkpoint.json" && it.readText().contains("\"id\":\"$pendingId\"") && it.readText().contains("\"complete\":true")
        })
        assertEquals(MirrorSync.NoChanges, mirror().sync().state)
        val snapshot = workspace.readTextFile(path("file.txt"))
        workspace.writeTextFile(path("file.txt"), "new edit", snapshot.sha256)
        assertEquals("new edit", File(mirror.prepare().worktree, "file.txt").readText())
    }

    @Test fun discardAbandonsPartialCreateReceiptButKeepsProviderCreatedFile() = runBlocking {
        provider.renameSupported = false
        val mirror = mirror()
        File(mirror.prepare().worktree, "new.txt").writeText("pending target")
        provider.rejectWriteOnceFor = "new.txt"
        assertEquals(MirrorSync.Failed, mirror.sync().state)
        assertTrue(files.walkTopDown().any { it.name == "partial-create.json" })
        val calls = provider.createCalls

        mirror.discardPendingChanges()

        assertEquals(calls, provider.createCalls)
        assertArrayEquals(byteArrayOf(), bytes("new.txt"))
        assertEquals("", File(mirror.worktree, "new.txt").readText())
        assertFalse(mirror.hasLocalChanges())
        assertFalse(files.walkTopDown().any { it.name == "partial-create.json" })
    }

    @Test fun discardProviderFailureKeepsPendingCopyAndExternalBytesForRetry() = runBlocking {
        source("file.txt", "base".toByteArray())
        val mirror = mirror()
        File(mirror.prepare().worktree, "file.txt").writeText("pending")
        provider.nodes.values.first { it.name == "file.txt" }.bytes.writeText("external")
        provider.rejectRead = true
        try { mirror.discardPendingChanges(); fail("Expected failure") } catch (_: MirrorFailure) { }
        assertEquals("pending", File(mirror.worktree, "file.txt").readText())
        assertEquals("external", provider.nodes.values.first { it.name == "file.txt" }.bytes.readText())
        provider.rejectRead = false
        assertTrue(mirror.hasLocalChanges())
        mirror.discardPendingChanges()
        assertFalse(mirror.hasLocalChanges())
        assertEquals("external", String(bytes("file.txt")))
    }

    @Test fun runtimeDiscardChecksExactSelectionAndUnblocksCommandsAndSafTools() = runBlocking {
        source("file.txt", "base".toByteArray())
        val runtimeContext = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
        }
        val selection = com.kaiser.rivet.workspace.WorkspaceSelection(runtimeContext)
        runtimeContext.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit()
            .putString("tree", tree.toString()).commit()
        val mirror = mirror()
        File(mirror.prepare().worktree, "file.txt").writeText("pending")
        val newer = "newer external".toByteArray()
        provider.nodes.values.first { it.name == "file.txt" }.bytes.writeBytes(newer)
        val runtime = RuntimeController(runtimeContext, selection)
        // A pending same-path edit is a warning, not a command gate.
        assertNull(runtime.commandBlocker())
        assertEquals(MirrorSync.Conflict, runtime.retryPendingChanges(tree.toString())!!.state)

        val otherTree = DocumentsContract.buildTreeDocumentUri(tree.authority!!, "other")
        provider.nodes["other"] = TestDocumentsProvider.Node("other", null, true,
            File.createTempFile("other-root", ".test", files))
        runtimeContext.contentResolver.takePersistableUriPermission(otherTree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val otherWorkspace = SafWorkspace(runtimeContext.contentResolver, otherTree)
        val otherMirror = WorkspaceMirror(runtimeContext, otherWorkspace) { true }
        File(otherMirror.prepare().worktree, "other-pending.txt").writeText("keep this private work")
        runtimeContext.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit()
            .putString("tree", otherTree.toString()).commit()
        try { runtime.discardPendingChanges(tree.toString()); fail("Expected mismatch") }
        catch (error: MirrorFailure) { assertEquals("workspace_changed", error.code) }
        assertEquals("pending", File(mirror.worktree, "file.txt").readText())
        assertEquals(otherTree.toString(), runtime.currentIdentity())
        runtimeContext.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit()
            .putString("tree", tree.toString()).commit()
        provider.afterChildQuery = {
            provider.afterChildQuery = null
            runtimeContext.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit()
                .putString("tree", otherTree.toString()).commit()
        }
        try { runtime.discardPendingChanges(tree.toString()); fail("Expected change during refresh") }
        catch (error: MirrorFailure) { assertEquals("workspace_changed", error.code) }
        assertEquals("pending", File(mirror.worktree, "file.txt").readText())
        assertArrayEquals(newer, bytes("file.txt"))
        assertEquals(otherTree.toString(), runtime.currentIdentity())
        assertEquals("keep this private work", File(otherMirror.worktree, "other-pending.txt").readText())
        runtimeContext.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit()
            .putString("tree", tree.toString()).commit()
        runtime.discardPendingChanges(tree.toString())
        assertNull(runtime.commandBlocker())
        assertArrayEquals(newer, bytes("file.txt"))
        val tools = com.kaiser.rivet.agent.SafAgentWorkspace(workspace)
        val read = tools.read("file.txt")
        assertEquals("newer external", read.text)
        assertEquals(1, tools.search("file.txt", "newer").filesScanned)
        tools.write("file.txt", "valid edit", read.sha256)
        assertEquals("valid edit", String(bytes("file.txt")))
        val checkpoint = runtime.beginCheckpoint(tree.toString())
        assertFalse(runtime.finishCheckpoint(tree.toString(), checkpoint))
        assertNull(runtime.latestCheckpoint())
        assertEquals("keep this private work", File(otherMirror.worktree, "other-pending.txt").readText())
        assertTrue(otherMirror.hasLocalChanges())
    }

    @Test fun cancelledDiscardRetainsPendingCopyAndCanRetryAfterReconstruction() = runBlocking {
        source("file.txt", "base".toByteArray())
        val mirror = mirror()
        File(mirror.prepare().worktree, "file.txt").writeText("pending")
        val gate = CountDownLatch(1)
        val started = CountDownLatch(1)
        provider.blockNextRead = gate
        provider.readStarted = started
        val running = launch { mirror.discardPendingChanges() }
        assertTrue(withContext(Dispatchers.IO) { started.await(5, TimeUnit.SECONDS) })
        running.cancelAndJoin()
        assertEquals("pending", File(mirror.worktree, "file.txt").readText())
        assertEquals("base", String(bytes("file.txt")))
        val restored = mirror()
        assertTrue(restored.prepare().dirty)
        restored.discardPendingChanges()
        assertFalse(restored.hasLocalChanges())
        assertEquals("base", File(restored.worktree, "file.txt").readText())
    }

    @Test fun deselectedWorkspaceCannotDiscardItsPendingCopy() = runBlocking {
        source("file.txt", "base".toByteArray())
        var selected = true
        val mirror = WorkspaceMirror(app, workspace) { selected }
        File(mirror.prepare().worktree, "file.txt").writeText("pending")
        selected = false
        try { mirror.discardPendingChanges(); fail("Expected workspace change") }
        catch (error: MirrorFailure) { assertEquals("workspace_changed", error.code) }
        assertEquals("pending", File(mirror.worktree, "file.txt").readText())
        assertEquals("base", String(bytes("file.txt")))
    }

    @Test fun interruptedDiscardSwapRecoversOnlyTheAuthorizedPreviousCopy() = runBlocking {
        source("file.txt", "base".toByteArray())
        val mirror = mirror()
        val current = mirror.prepare().worktree.parentFile!!
        val base = current.parentFile!!
        Files.move(current.toPath(), File(base, "previous").toPath())
        File(base, "previous/worktree/file.txt").writeText("abandoned pending")
        current.mkdir()
        File(current, "worktree").mkdir()
        File(current, "worktree/file.txt").writeText("base")
        File(base, "previous/baseline.json").copyTo(File(current, "baseline.json"))
        File(current, "discard-previous").writeText(tree.toString())
        // Simulate process death after cleanup had already removed old metadata.
        File(base, "previous/baseline.json").delete()

        assertFalse(mirror().prepare().dirty)
        assertFalse(File(base, "previous").exists())
        assertFalse(File(current, "discard-previous").exists())
        assertEquals("base", String(bytes("file.txt")))
    }

    @Test fun interruptedDiscardBeforeInstallationRestoresThePendingCopy() = runBlocking {
        source("file.txt", "base".toByteArray())
        val first = mirror()
        val current = first.prepare().worktree.parentFile!!
        File(first.worktree, "file.txt").writeText("pending")
        Files.move(current.toPath(), File(current.parentFile, "previous").toPath())
        val stage = File(current.parentFile, "staging").apply { mkdir() }
        File(stage, "discard-previous").writeText(tree.toString())
        val restored = mirror()
        assertTrue(restored.prepare().dirty)
        assertEquals("pending", File(restored.worktree, "file.txt").readText())
        assertEquals("base", String(bytes("file.txt")))
        assertFalse(stage.exists())
    }

    @Test fun dirtyPreviousWithoutInstalledDiscardAuthorityIsPreserved() = runBlocking {
        source("file.txt", "base".toByteArray())
        val first = mirror()
        val current = first.prepare().worktree.parentFile!!
        val previous = File(current.parentFile, "previous")
        current.copyRecursively(previous)
        File(previous, "worktree/file.txt").writeText("unapproved pending")
        try { mirror().prepare(); fail("Expected preservation") }
        catch (error: MirrorFailure) { assertEquals("previous_dirty", error.code) }
        assertEquals("unapproved pending", File(previous, "worktree/file.txt").readText())
        assertEquals("base", String(bytes("file.txt")))
    }

    @Test fun discardDoesNotFollowSubstitutedPrivateDirectories() = runBlocking {
        source("file.txt", "base".toByteArray())
        val first = mirror()
        val root = first.prepare().worktree
        val outside = File(files, "outside").apply { mkdir() }
        File(outside, "keep.txt").writeText("must survive")
        Files.move(root.toPath(), File(root.parentFile, "saved-worktree").toPath())
        Files.createSymbolicLink(root.toPath(), outside.toPath())
        try { first.discardPendingChanges(); fail("Expected unsafe entry") }
        catch (error: MirrorFailure) { assertEquals("unsafe_entry", error.code) }
        assertEquals("must survive", File(outside, "keep.txt").readText())
        assertEquals("base", String(bytes("file.txt")))
    }

    @Test fun cancelledMaterializationLeavesNoCommittedWorktreeAndCanRetry() = runBlocking {
        source("file.txt", "base".toByteArray())
        val mirror = mirror()
        val gate = CountDownLatch(1)
        val started = CountDownLatch(1)
        provider.blockNextRead = gate
        provider.readStarted = started
        val running = launch { mirror.prepare() }
        assertTrue(withContext(Dispatchers.IO) { started.await(5, TimeUnit.SECONDS) })
        running.cancelAndJoin()
        assertFalse(mirror.worktree.exists())
        assertEquals("base", File(mirror.prepare().worktree, "file.txt").readText())
    }

    // A command that creates symlinks (npm install, python -m venv) must not make
    // the project permanently unsyncable.
    @Test fun symlinkInTheWorktreeDoesNotBlockTheRestOfTheSync() = runBlocking {
        source("keep.txt", "keep".toByteArray())
        val mirror = mirror()
        val root = mirror.prepare().worktree
        File(root, "keep.txt").writeText("changed")
        val link = File(root, "node_modules/.bin/tool")
        link.parentFile!!.mkdirs()
        Files.createSymbolicLink(link.toPath(), File(root, "keep.txt").toPath())

        val result = mirror.sync()

        assertEquals(MirrorSync.Ok, result.state)
        assertTrue(result.skipped.contains("node_modules/.bin/tool"))
        assertArrayEquals("changed".toByteArray(), bytes("keep.txt"))
        assertFalse(mirror.hasLocalChanges())
    }

    @Test fun symlinkDoesNotStopTheCheckpointForTheRestOfTheProject() = runBlocking {
        source("keep.txt", "keep".toByteArray())
        val mirror = mirror()
        val root = mirror.prepare().worktree
        Files.createSymbolicLink(File(root, "link").toPath(), File(root, "keep.txt").toPath())
        val store = TurnCheckpoint(File(files, "checkpoints"), tree.toString())

        val id = store.begin(root)

        // latest() only offers a finished checkpoint, so the record is read afterwards.
        File(root, "keep.txt").writeText("changed")
        assertTrue(store.finish(id, root))
        assertTrue(store.latest()!!.skipped.contains("link"))
    }

    // One file edited on both sides must not stop the rest of the project syncing,
    // and must not read as "everything is dirty" afterwards.
    @Test fun oneConflictedFileDoesNotBlockTheRestOfTheSync() = runBlocking {
        source("conflict-a.txt", "base".toByteArray())
        source("conflict-b.txt", "base".toByteArray())
        source("clean.txt", "base".toByteArray())
        val mirror = mirror()
        val root = mirror.prepare().worktree
        File(root, "conflict-a.txt").writeText("agent")
        File(root, "conflict-b.txt").writeText("agent")
        File(root, "clean.txt").writeText("agent")
        provider.nodes.values.first { it.name == "conflict-a.txt" }.bytes.writeBytes("user".toByteArray())
        provider.nodes.values.first { it.name == "conflict-b.txt" }.bytes.writeBytes("user".toByteArray())

        val result = mirror.sync()

        assertEquals(MirrorSync.Conflict, result.state)
        assertEquals(listOf("conflict-a.txt", "conflict-b.txt"), result.conflicts)
        assertArrayEquals("agent".toByteArray(), bytes("clean.txt"))
        assertEquals("user", String(bytes("conflict-a.txt")))
        assertEquals("user", String(bytes("conflict-b.txt")))
        assertFalse(mirror.hasLocalChanges())
        assertFalse(mirror.prepare().dirty)
    }

    @Test fun conflictClearsOnceBothSidesAgree() = runBlocking {
        source("both.txt", "base".toByteArray())
        val mirror = mirror()
        val root = mirror.prepare().worktree
        File(root, "both.txt").writeText("agent")
        provider.nodes.values.first { it.name == "both.txt" }.bytes.writeBytes("user".toByteArray())
        assertEquals(MirrorSync.Conflict, mirror.sync().state)

        File(root, "both.txt").writeText("user")

        val again = mirror.sync()
        assertEquals(MirrorSync.Ok, again.state)
        assertTrue(again.conflicts.isEmpty())
        assertFalse(mirror.hasLocalChanges())
    }

    // A copy left pending by an older build must go through the current reconciliation
    // instead of greeting the user with a dead end, even when a command left symlinks.
    @Test fun inheritedPendingCopyWithSymlinkJunkSettlesBeforeToolsAreBlocked() = runBlocking {
        source("file.txt", "base".toByteArray())
        val runtimeContext = pendingRuntimeContext()
        val mirror = mirror()
        val root = mirror.prepare().worktree
        File(root, "file.txt").writeText("pending")
        val bin = File(root, "node_modules/.bin").apply { mkdirs() }
        Files.createSymbolicLink(File(bin, "tool").toPath(), File(root, "file.txt").toPath())

        val runtime = RuntimeController(runtimeContext, pendingSelection(runtimeContext))

        runtime.retryPendingChanges(tree.toString())
        assertEquals("pending", String(bytes("file.txt")))
    }

    private fun pendingRuntimeContext() = object : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = files
    }

    private fun pendingSelection(context: Context) =
        com.kaiser.rivet.workspace.WorkspaceSelection(context).also {
            context.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit()
                .putString("tree", tree.toString()).commit()
        }
    @Test fun externalOnlyChangeIsAdoptedByAnExplicitSync() = runBlocking {
        source("file.txt", "base".toByteArray())
        val mirror = mirror()
        val root = mirror.prepare().worktree
        provider.nodes.values.first { it.name == "file.txt" }.bytes.writeText("outside")

        assertEquals(MirrorSync.Ok, mirror.sync().state)
        assertEquals("outside", File(root, "file.txt").readText())
        assertFalse(mirror.hasLocalChanges())
    }

    @Test fun pendingChangeSyncsWithAnExternalChangeToADifferentFile() = runBlocking {
        source("local.txt", "base local".toByteArray())
        source("external.txt", "base external".toByteArray())
        val mirror = mirror()
        val root = mirror.prepare().worktree
        File(root, "local.txt").writeText("mirror edit")
        provider.nodes.values.first { it.name == "external.txt" }.bytes.writeText("outside edit")

        assertEquals(MirrorSync.Ok, mirror.sync().state)
        assertEquals("mirror edit", String(bytes("local.txt")))
        assertEquals("outside edit", String(bytes("external.txt")))
        assertEquals("outside edit", File(root, "external.txt").readText())
        assertFalse(mirror.hasLocalChanges())
    }

    @Test fun terminalWriteThenCommandSyncsBeforeTheCommandStarts() = runBlocking {
        source("script.py", "base".toByteArray())
        val mirror = mirror()
        val root = mirror.prepare().worktree
        File(root, "script.py").writeText("print('terminal')")
        assertTrue(mirror.prepare().dirty)

        assertEquals(MirrorSync.Ok, mirror.sync().state)
        val ready = mirror.prepare()
        assertFalse(ready.dirty)
        assertEquals("print('terminal')", String(bytes("script.py")))
        assertFalse(mirror.hasLocalChanges())
    }

    @Test fun gitMetadataSurvivesAMaterializeAndCheckpointRestore() = runBlocking {
        source("tracked.txt", "base".toByteArray())
        val mirror = mirror()
        val root = mirror.prepare().worktree
        File(root, ".git").mkdirs()
        File(root, ".git/HEAD").writeText("ref: refs/heads/main\n")
        val head = File(root, ".git/HEAD").readText()

        // An external SAF edit forces prepare() to rebuild current from SAF.
        overwriteSource("tracked.txt", "new".toByteArray())
        mirror.prepare()

        assertEquals(head, File(root, ".git/HEAD").readText())

        val store = TurnCheckpoint(File(files, "checkpoints"), tree.toString())
        val checkpoint = store.begin(root)
        File(root, "tracked.txt").writeText("after")
        assertEquals(MirrorSync.Ok, mirror.sync().state)
        assertTrue(store.finish(checkpoint, mirror.prepare().worktree))
        val stage = store.stageUndo(store.latest()!!, mirror.prepare().worktree)
        mirror.installCheckpoint(stage)

        assertEquals(head, File(root, ".git/HEAD").readText())
        assertEquals("new", File(root, "tracked.txt").readText())
    }

    @Test fun aCheckpointThatPredatesTheRepoCannotDeleteIt() = runBlocking {
        source("tracked.txt", "base".toByteArray())
        val mirror = mirror()
        val root = mirror.prepare().worktree
        val store = TurnCheckpoint(File(files, "checkpoints"), tree.toString())
        val beforeRepo = store.begin(root)

        File(root, ".git").mkdirs()
        File(root, ".git/HEAD").writeText("ref: refs/heads/main\n")
        val head = File(root, ".git/HEAD").readText()
        File(root, "tracked.txt").writeText("after")
        assertEquals(MirrorSync.Ok, mirror.sync().state)
        assertTrue(store.finish(beforeRepo, mirror.prepare().worktree))

        val stage = store.stageUndo(store.latest()!!, mirror.prepare().worktree)
        mirror.installCheckpoint(stage)

        assertEquals(head, File(root, ".git/HEAD").readText())
        assertEquals("base", File(root, "tracked.txt").readText())
    }

    @Test fun gitMetadataStaysLocalAndNeverLooksLikePendingWork() = runBlocking {
        source("README.md", "base".toByteArray())
        val mirror = mirror()
        val root = mirror.prepare().worktree
        File(root, ".git/objects/ab").mkdirs()
        File(root, ".git/objects/ab/cdef").writeText("object bytes")
        File(root, ".git/index").writeText("index")

        assertFalse(mirror.hasLocalChanges())
        assertEquals(MirrorSync.NoChanges, mirror.sync().state)
        assertTrue(File(root, ".git").isDirectory)
        try {
            workspace.stat(path(".git"))
            fail(".git must not be mirrored into SAF")
        } catch (_: Exception) { }
    }

    @Test fun vcsPathsAreRecognisedAtAnyDepthOnlyAsMetadata() {
        assertTrue(isVcsPath(".git"))
        assertTrue(isVcsPath("nested/.git/objects/ab/cdef"))
        assertTrue(isVcsPath(".hg/store"))
        assertFalse(isVcsPath(".gitignore"))
        assertFalse(isVcsPath("src/.gitkeep"))
    }

    @Test fun safInvalidPosixFilenamesAreSkippedWithoutCrashingSyncOrPrepare() = runBlocking {
        source("ok.txt", "before".toByteArray())
        val mirror = mirror()
        val root = mirror.prepare().worktree
        File(root, "foo.").writeText("ignored by SAF")
        File(root, "ok.txt").writeText("after")

        val result = mirror.sync()

        assertEquals(MirrorSync.Ok, result.state)
        assertEquals(listOf("foo."), result.skipped)
        assertEquals("after", String(bytes("ok.txt")))
        assertFalse(mirror.prepare().worktree.path.isEmpty())
    }

    @Test fun dirVsFileConflictWithDescendantsReportsConflictAndSkipsChildrenCleanly() = runBlocking {
        source("ok.txt", "before".toByteArray())
        val mirror = mirror()
        val root = mirror.prepare().worktree
        File(root, "clash/child.txt").apply {
            parentFile?.mkdirs()
            writeText("local child")
        }
        source("clash", "external file".toByteArray())

        val result = mirror.sync()

        assertEquals(MirrorSync.Conflict, result.state)
        assertTrue("clash" in result.conflicts)
    }
}
