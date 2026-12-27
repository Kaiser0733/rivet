package com.kaiser.rivet.runtime

import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.subagent.ChangedFile
import com.kaiser.rivet.subagent.FileChangeKind
import com.kaiser.rivet.subagent.FileScopeRegistry
import com.kaiser.rivet.workspace.WorkspacePath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RunCheckpointGateTest {
    @Test fun stalledDeferredRunRecordDoesNotSpendTheTurnDeadline() = runTest {
        val backend = object : FakeCheckpointBackend() {
            override suspend fun beginRunCheckpoint(
                workspaceId: String, runId: String, sequence: Int, summary: String, allowDirty: Boolean,
            ): String = kotlinx.coroutines.awaitCancellation()
        }
        val gate = RunCheckpointGate(backend)
        gate.startRun("ws", "run", "Test", resuming = false, deferCheckpoint = true)
        gate.beginTurn("ws", "run", "session")
        val call = AgentToolCall("create", "create_file", """{"path":"note.txt"}""")
        val completed = kotlinx.coroutines.withTimeoutOrNull(3_000) {
            assertNull(gate.beforeMutation(call = call))
            gate.afterMutation(call = call, result = null)
            true
        }
        assertEquals(true, completed)
    }

    @Test fun initialSnapshotDoesNotHoldTheProjectWriteLease() = runTest {
        val lease = kotlinx.coroutines.sync.Mutex()
        var lockedDuringSnapshot: Boolean? = null
        val backend = object : CheckpointBackend by FakeCheckpointBackend() {
            override suspend fun beginRunCheckpoint(
                workspaceId: String, runId: String, sequence: Int, summary: String, allowDirty: Boolean,
            ): String {
                lockedDuringSnapshot = lease.isLocked
                return "initial-checkpoint"
            }
        }
        RunCheckpointGate(backend, writeLease = lease).startRun("ws", "run", "Test", resuming = false)
        assertEquals(false, lockedDuringSnapshot)
        assertFalse(lease.isLocked)
    }

    private data class RunCheckpointEntry(
        val id: String,
        val sequence: Int,
        val summary: String,
        val allowDirty: Boolean,
        var finished: Boolean = false,
    )

    private open class FakeCheckpointBackend : CheckpointBackend {
        var mirrorGeneration = 0
        var recordedPostGeneration: Int? = null
        var throwOnBegin: Throwable? = null
        var runCheckpointFailure: Throwable? = null
        var finishReturnsChanges = true
        var beginTurnCalls = 0
        var postCalls = 0
        var matchCalls = 0
        val finishedTurnIds = mutableListOf<String>()
        val runCheckpoints = mutableListOf<RunCheckpointEntry>()

        override suspend fun beginCheckpoint(
            workspaceId: String,
            runId: String?,
            sessionId: String?,
        ): String {
            throwOnBegin?.let { throw it }
            beginTurnCalls += 1
            return "turn-cp-$beginTurnCalls"
        }

        override suspend fun finishCheckpoint(workspaceId: String, id: String): Boolean {
            finishedTurnIds += id
            return finishReturnsChanges
        }

        override suspend fun recordCheckpointPost(workspaceId: String, id: String) {
            postCalls += 1
            recordedPostGeneration = mirrorGeneration
        }

        override suspend fun checkpointMatchesPost(workspaceId: String, id: String): Boolean {
            matchCalls += 1
            return recordedPostGeneration == mirrorGeneration
        }

        override suspend fun beginRunCheckpoint(
            workspaceId: String,
            runId: String,
            sequence: Int,
            summary: String,
            allowDirty: Boolean,
        ): String {
            runCheckpointFailure?.let { throw it }
            val id = "run-cp-$sequence"
            runCheckpoints += RunCheckpointEntry(id, sequence, summary, allowDirty)
            return id
        }

        override suspend fun finishRunCheckpoint(workspaceId: String, id: String) {
            runCheckpoints.firstOrNull { it.id == id }?.finished = true
        }
    }

    private fun call(id: String, name: String = "write_file") = AgentToolCall(id, name, "{}")
    private fun ok(id: String, name: String = "write_file") = AgentToolResult(id, name, "ok")

    @Test
    fun firstRunCanContinueWithoutACheckpointAfterJvmErrors() = runTest {
        for (failure in listOf(OutOfMemoryError(), StackOverflowError(), LinkageError())) {
            val backend = FakeCheckpointBackend().apply { runCheckpointFailure = failure }
            val gate = RunCheckpointGate(backend)

            gate.startRun("ws-1", "run-1", "First message", resuming = false)
            gate.beginTurn("ws-1", "run-1", "sess-1")
            gate.finishRunCheckpoint()
            assertTrue(backend.runCheckpoints.isEmpty())

            backend.runCheckpointFailure = null
            gate.startRun("ws-1", "run-2", "Next message", resuming = false)
            gate.finishRunCheckpoint()
            assertTrue(backend.runCheckpoints.single().finished)
        }
    }

    @Test
    fun checkpointCancellationStillPropagates() = runTest {
        val cancelled = CancellationException("cancelled checkpoint")
        val backend = FakeCheckpointBackend().apply { runCheckpointFailure = cancelled }
        val gate = RunCheckpointGate(backend)

        val result = runCatching { gate.startRun("ws-1", "run-1", "First message", resuming = false) }

        assertSame(cancelled, result.exceptionOrNull())
    }

    @Test
    fun checkpointRefreshErrorDoesNotStopTheFirstRun() = runTest {
        val backend = FakeCheckpointBackend()
        val gate = RunCheckpointGate(backend, onBoundaryChanged = { throw LinkageError() })

        gate.startRun("ws-1", "run-1", "First message", resuming = false)
        gate.finishRunCheckpoint()

        assertTrue(backend.runCheckpoints.single().finished)
    }

    @Test
    fun aTurnCheckpointErrorDegradesUndoWithoutBlockingTheMutation() = runTest {
        val backend = FakeCheckpointBackend().apply { throwOnBegin = StackOverflowError() }
        val lease = kotlinx.coroutines.sync.Mutex()
        val gate = RunCheckpointGate(backend, writeLease = lease)
        gate.beginTurn("ws-1", "run-1", "sess-1")

        assertNull(gate.beforeMutation(call = call("c1")))
        assertTrue(gate.undoDegraded)
        gate.afterMutation(RunCheckpointGate.COORDINATOR, call("c1"), ok("c1"))
        assertFalse(lease.isLocked)
        assertEquals(TurnCheckpointOutcome.Broken, gate.finishTurnCheckpoint())
    }

    @Test
    fun siblingMutationUpdatesPostManifestWithoutFalseUndoConflict() = runTest {
        val backend = FakeCheckpointBackend()
        val gate = RunCheckpointGate(backend)
        gate.startRun("ws-1", "run-1", "Implement feature", resuming = false)
        gate.beginTurn("ws-1", "run-1", "sess-1")

        // Coordinator write 1 initializes turn checkpoint and records post manifest.
        assertNull(gate.beforeMutation(RunCheckpointGate.COORDINATOR, call("c1")))
        backend.mirrorGeneration += 1
        gate.afterMutation(RunCheckpointGate.COORDINATOR, call("c1"), ok("c1"))

        // Sibling worker write matches coordinator's post manifest, mutates, and advances post.
        assertNull(gate.beforeMutation("worker-1", call("w1")))
        assertFalse(gate.checkpointBroken)
        backend.mirrorGeneration += 1
        gate.afterMutation("worker-1", call("w1"), ok("w1"))

        // Coordinator write 2 sees worker's updated post manifest and is NOT flagged as undo_conflict.
        assertNull(gate.beforeMutation(RunCheckpointGate.COORDINATOR, call("c2")))
        assertFalse(gate.checkpointBroken)
        backend.mirrorGeneration += 1
        gate.afterMutation(RunCheckpointGate.COORDINATOR, call("c2"), ok("c2"))

        assertEquals(3, backend.postCalls)
        assertEquals(2, backend.matchCalls)
        assertEquals(
            TurnCheckpointOutcome.Finished("turn-cp-1", hasChanges = true),
            gate.finishTurnCheckpoint(),
        )
    }

    @Test
    fun externalEditOutsideGateTriggersCheckpointBroken() = runTest {
        val backend = FakeCheckpointBackend()
        val gate = RunCheckpointGate(backend)
        gate.beginTurn("ws-1", "run-1", "sess-1")

        assertNull(gate.beforeMutation(RunCheckpointGate.COORDINATOR, call("c1")))
        backend.mirrorGeneration += 1
        gate.afterMutation(RunCheckpointGate.COORDINATOR, call("c1"), ok("c1"))

        // Untracked external edit changes the workspace without afterMutation updating post.
        backend.mirrorGeneration += 1

        assertNull(gate.beforeMutation("worker-1", call("w1")))
        assertTrue(gate.checkpointBroken)
        assertTrue(gate.undoDegraded)
        gate.afterMutation("worker-1", call("w1"), ok("w1"))
        assertEquals(TurnCheckpointOutcome.Broken, gate.finishTurnCheckpoint())
    }

    @Test
    fun writeLeaseSerializesWritersAndUnlocksWhenBlockedOrThrowingMirrorFailure() = runTest {
        val backend = FakeCheckpointBackend()
        val gate = RunCheckpointGate(backend)
        gate.beginTurn("ws-1", "run-1", "sess-1")

        assertNull(gate.beforeMutation(RunCheckpointGate.COORDINATOR, call("c1")))
        var workerEntered = false
        val worker = async {
            val blocker = gate.beforeMutation("worker-1", call("w1"))
            workerEntered = true
            assertNull(blocker)
            gate.afterMutation("worker-1", call("w1"), ok("w1"))
        }
        yield()
        assertFalse("worker must wait on writeLease while coordinator mutates", workerEntered)

        gate.afterMutation(RunCheckpointGate.COORDINATOR, call("c1"), ok("c1"))
        worker.await()
        assertTrue(workerEntered)

        // A checkpoint failure keeps the mutation available and releases the
        // write lease through afterMutation, so the next writer is not wedged.
        gate.beginTurn("ws-1", "run-1", "sess-2")
        backend.throwOnBegin = MirrorFailure("sync_required")
        assertNull(gate.beforeMutation(RunCheckpointGate.COORDINATOR, call("c2")))
        assertTrue(gate.undoDegraded)
        gate.afterMutation(RunCheckpointGate.COORDINATOR, call("c2"), ok("c2"))
        backend.throwOnBegin = null
        assertNull(gate.beforeMutation("worker-1", call("w2")))
        gate.afterMutation("worker-1", call("w2"), ok("w2"))

        // Missing workspaceId blocks that call without leaking writeLease.
        gate.beginTurn(null, null, "sess-3")
        assertEquals("workspace_unavailable", gate.beforeMutation(RunCheckpointGate.COORDINATOR, call("c3")))
        gate.beginTurn("ws-1", "run-1", "sess-4")
        assertNull(gate.beforeMutation(RunCheckpointGate.COORDINATOR, call("c4")))
        gate.afterMutation(RunCheckpointGate.COORDINATOR, call("c4"), ok("c4"))
    }

    @Test
    fun runBoundariesSequenceAcrossDeleteAndEveryTenMutationsAcrossWriters() = runTest {
        val backend = FakeCheckpointBackend()
        var boundaryNotifications = 0
        val gate = RunCheckpointGate(backend) { boundaryNotifications += 1 }

        gate.startRun("ws-1", "run-1", "Build feature", resuming = false)
        assertEquals(1, boundaryNotifications)
        assertEquals(
            listOf(RunCheckpointEntry("run-cp-0", 0, "Before: Build feature", allowDirty = false, finished = false)),
            backend.runCheckpoints,
        )

        gate.beginRunBoundary("Before deleting a file")
        assertEquals(2, boundaryNotifications)
        assertTrue(backend.runCheckpoints[0].finished)
        assertEquals(
            RunCheckpointEntry("run-cp-1", 1, "Before deleting a file", allowDirty = true, finished = false),
            backend.runCheckpoints[1],
        )

        gate.beginTurn("ws-1", "run-1", "sess-1")
        for (i in 1..9) {
            val writer = if (i % 2 == 0) "worker-1" else RunCheckpointGate.COORDINATOR
            assertNull(gate.beforeMutation(writer, call("m$i")))
            backend.mirrorGeneration += 1
            gate.afterMutation(writer, call("m$i"), ok("m$i"))
        }
        assertEquals(2, backend.runCheckpoints.size)

        // 10th mutation triggers "Every 10 file edits" regardless of which writer performs it.
        assertNull(gate.beforeMutation("worker-1", call("m10")))
        assertEquals(3, backend.runCheckpoints.size)
        assertTrue(backend.runCheckpoints[1].finished)
        assertEquals(
            RunCheckpointEntry("run-cp-2", 2, "Every 10 file edits", allowDirty = true, finished = false),
            backend.runCheckpoints[2],
        )
        gate.afterMutation("worker-1", call("m10"), ok("m10"))
        assertEquals(3, boundaryNotifications)

        gate.finishRunCheckpoint()
        assertTrue(backend.runCheckpoints[2].finished)
        assertEquals(4, boundaryNotifications)
    }

    @Test
    fun enforcesFileScopeAndAttributesPerWriterByteDiffsAndOutOfScopeShellChanges() = runTest {
        val files = linkedMapOf(
            "src/auth/login.kt" to "fun login() = false\n".toByteArray(),
            "src/ui/home.kt" to "fun home() = 1\n".toByteArray(),
        )
        fun currentManifest(): Map<String, CheckpointEntry> = files.mapValues { (_, bytes) ->
            CheckpointEntry(directory = false, size = bytes.size.toLong(), sha256 = bytes.contentHashCode().toString())
        }
        var recordedManifest: Map<String, CheckpointEntry> = emptyMap()
        val backend = object : CheckpointBackend {
            override suspend fun beginCheckpoint(workspaceId: String, runId: String?, sessionId: String?): String {
                recordedManifest = currentManifest()
                return "cp-1"
            }
            override suspend fun finishCheckpoint(workspaceId: String, id: String): Boolean = true
            override suspend fun recordCheckpointPost(workspaceId: String, id: String) {
                recordedManifest = currentManifest()
            }
            override suspend fun checkpointMatchesPost(workspaceId: String, id: String): Boolean =
                recordedManifest == currentManifest()
            override suspend fun beginRunCheckpoint(
                workspaceId: String,
                runId: String,
                sequence: Int,
                summary: String,
                allowDirty: Boolean,
            ): String = "rcp-$sequence"
            override suspend fun finishRunCheckpoint(workspaceId: String, id: String) {}
            override suspend fun readManifest(
                workspaceId: String,
                id: String,
                scanLive: Boolean,
            ): Map<String, CheckpointEntry> = if (scanLive) currentManifest() else recordedManifest
            override suspend fun readFileBytes(workspaceId: String, path: String, maxBytes: Int): ByteArray? =
                files[path]?.takeIf { it.size <= maxBytes }
        }

        val gate = RunCheckpointGate(backend)
        gate.startRun("ws-1", "run-1", "Delegate auth", resuming = false)
        gate.beginTurn("ws-1", "run-1", "sess-1")
        gate.scopeRegistry.register("worker-1", "Fix login", listOf(WorkspacePath.parse("src/auth")))

        // Worker blocked outside its write_scope; coordinator blocked inside worker's write_scope.
        val outOfScopeCall = AgentToolCall("1", "write_file", """{"path":"src/ui/home.kt"}""")
        assertEquals(FileScopeRegistry.OUTSIDE_FILE_SCOPE, gate.beforeMutation("worker-1", outOfScopeCall))

        val ownedByWorkerCall = AgentToolCall("2", "write_file", """{"path":"src/auth/login.kt"}""")
        assertEquals("owned_by_worker:Fix login", gate.beforeMutation(RunCheckpointGate.COORDINATOR, ownedByWorkerCall))

        // Worker edits in-scope file: before bytes captured on first touch, after bytes captured after mutation.
        assertNull(gate.beforeMutation("worker-1", ownedByWorkerCall))
        files["src/auth/login.kt"] = "fun login() = true\nfun logout() = Unit\n".toByteArray()
        gate.afterMutation("worker-1", ownedByWorkerCall, ok("2"))

        val shellCall = AgentToolCall("3", "run_command", """{"command":"sed -i ..."}""")
        assertEquals("worker_shell_scope_unavailable", gate.beforeMutation("worker-1", shellCall))
        assertNull(gate.beforeMutation(RunCheckpointGate.COORDINATOR, shellCall))
        gate.afterMutation(RunCheckpointGate.COORDINATOR, shellCall, ok("3"))

        val attribution = gate.writerAttribution("worker-1")
        assertEquals(
            listOf(
                ChangedFile("src/auth/login.kt", FileChangeKind.Modified, additions = 2, deletions = 1),
            ),
            attribution.files,
        )
        assertTrue(attribution.outOfScopeChanges.isEmpty())
        assertTrue(attribution.diff != null)
        assertTrue(attribution.diff!!.text.contains("-fun login() = false"))
        assertTrue(attribution.diff!!.text.contains("+fun login() = true"))
    }
}
