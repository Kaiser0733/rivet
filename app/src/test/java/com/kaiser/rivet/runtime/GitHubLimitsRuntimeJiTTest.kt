package com.kaiser.rivet.runtime

import com.kaiser.rivet.agent.AgentToolCall
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitHubLimitsRuntimeJiTTest {
    @get:Rule val temp = TemporaryFolder()

    private class LimitBackend : CheckpointBackend {
        var posts = 0
        override suspend fun beginCheckpoint(workspaceId: String, runId: String?, sessionId: String?): String =
            throw CheckpointFailure("checkpoint_limit")
        override suspend fun finishCheckpoint(workspaceId: String, id: String): Boolean = false
        override suspend fun recordCheckpointPost(workspaceId: String, id: String) { posts++ }
        override suspend fun checkpointMatchesPost(workspaceId: String, id: String): Boolean = true
        override suspend fun beginRunCheckpoint(
            workspaceId: String, runId: String, sequence: Int, summary: String, allowDirty: Boolean,
        ): String? = null
        override suspend fun finishRunCheckpoint(workspaceId: String, id: String) = Unit
    }

    @Test fun checkpointLimitDegradesWithoutBlockingToolsOrLeakingTheWriteLease() = runBlocking {
        withTimeout(5_000) {
            val backend = LimitBackend()
            val lease = Mutex()
            val gate = RunCheckpointGate(backend, writeLease = lease)
            gate.beginTurn("ws", null, null)
            val write = AgentToolCall("w1", "write_file",
                """{"path":"src/Main.kt","content":"x","expectedSha256":"${"a".repeat(64)}"}""")
            assertNull(gate.beforeMutation(call = write))
            gate.afterMutation(call = write, result = null)
            assertFalse("the lease must be released after a degraded call", lease.isLocked)
            val ignore = AgentToolCall("w2", "write_file",
                """{"path":".rivetignore","content":"build/\n","expectedSha256":"${"a".repeat(64)}"}""")
            assertNull(gate.beforeMutation(call = ignore))
            gate.afterMutation(call = ignore, result = null)
            assertFalse(lease.isLocked)
            assertEquals(TurnCheckpointOutcome.Broken, gate.finishTurnCheckpoint())
            assertEquals(0, backend.posts)
        }
    }

    @Test fun commandReleaseSyncIsBoundedSoTheProjectLockCannotWedge() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val result = withTimeout(5_000) {
            boundedCommandSync(50L) {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        assertTrue(started.isCompleted)
        assertEquals(MirrorSync.Deferred, result.state)
        assertEquals("sync_timeout", result.failure)
    }

    @Test fun projectDeadlineWaitsForTimedOutWorkToFinishItsCleanup() = runBlocking {
        val cleaned = AtomicBoolean(false)
        try {
            projectDeadline(50L) {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { delay(150L) }
                    cleaned.set(true)
                }
            }
            throw AssertionError("expected ProjectDeadlineExceeded")
        } catch (_: ProjectDeadlineExceeded) {
        }
        assertTrue("timeout returned before the cancelled work finished cleanup", cleaned.get())
    }

    @Test fun checkpointSkipsBuildDirectoryEvenWithoutGitignore() = runTest {
        val worktree = temp.newFolder("worktree")
        val build = File(worktree, "build").apply { mkdirs() }
        RandomAccessFile(File(build, "output.bin"), "rw").use { it.setLength(600L * 1024 * 1024) }
        val note = File(worktree, "note.txt").apply { writeText("original") }
        val store = TurnCheckpoint(temp.newFolder("objects"), "workspace-build")
        val id = store.begin(worktree)
        note.writeText("changed")
        assertTrue(store.finish(id, worktree))
        val record = store.latest()
        assertNotNull(record)
        assertFalse(record!!.before.keys.any { it.startsWith("build/") })
        assertTrue("note.txt" in record.before.keys)
    }

    @Test fun termuxWrapperDetachesBackgroundChildrenFromTheResultPipes() {
        val home = temp.newFolder("home")
        val script = TermuxCommand.inTermuxOnlyDirectory("(sleep 5) & echo hi", "")
            .replace(TermuxCommand.BASH, "bash")
        val process = ProcessBuilder("bash", "-c", script)
            .directory(home)
            .redirectErrorStream(true)
            .apply { environment()["HOME"] = home.path }
            .start()
        var output = ""
        val reader = Thread {
            output = process.inputStream.bufferedReader().use { it.readText() }
        }.apply { isDaemon = true; start() }
        try {
            assertTrue("wrapper process did not exit", process.waitFor(3, TimeUnit.SECONDS))
            reader.join(1_500)
            assertFalse("a background child held the result pipe open", reader.isAlive)
            assertTrue("stdout lost: $output", output.contains("hi"))
        } finally {
            process.destroyForcibly()
        }
    }

    @Test fun termuxWrapperGivesCommandsAWritableTmpdir() {
        val home = temp.newFolder("home")
        val script = TermuxCommand.inTermuxOnlyDirectory("printenv TMPDIR", "")
            .replace(TermuxCommand.BASH, "bash")
        val process = ProcessBuilder("bash", "-c", script)
            .directory(home)
            .redirectErrorStream(true)
            .apply {
                environment().remove("TMPDIR")
                environment()["HOME"] = home.path
            }
            .start()
        val output = process.inputStream.bufferedReader().readText().trim()
        assertEquals(0, process.waitFor())
        assertEquals(home.path, output)
    }

    @Test fun fileOutputWrapperAlsoDetachesBackgroundChildren() {
        val wrapped = TermuxCommand.withFileOutput("echo hi", temp.newFolder("job").path)
        assertTrue(wrapped.contains("< /dev/null"))
        assertTrue(wrapped.contains(".rivet-runs/"))
    }

    @Test fun privateCwdCommandDetachesAndRunsInsideTheVerifiedDirectory() {
        val home = temp.newFolder("home")
        val project = temp.newFolder("project")
        val privateDir = temp.newFolder("private")
        val privateCwd = requireNotNull(TermuxPrivateCwd.outsideWorkspaces(privateDir.path, listOf(project.path)))
        val script = privateCwd.command("echo hi", "marker").replace(TermuxCommand.BASH, "bash")
        assertTrue(script.contains("< /dev/null"))
        assertTrue(script.contains(".rivet-runs/"))
        val process = ProcessBuilder("bash", "-c", script)
            .directory(privateDir)
            .redirectErrorStream(true)
            .apply { environment()["HOME"] = home.path }
            .start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.waitFor())
        assertTrue(output, output.contains("hi"))
    }
}
