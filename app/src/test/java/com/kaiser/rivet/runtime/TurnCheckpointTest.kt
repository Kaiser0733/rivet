package com.kaiser.rivet.runtime

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TurnCheckpointTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun successiveCheckpointsOnlyStoreNewFileContents() = runBlocking {
        val worktree = Files.createTempDirectory("checkpoint-worktree").toFile()
        val storage = Files.createTempDirectory("checkpoint-objects").toFile()
        try {
            repeat(600) { File(worktree, "file-$it.txt").writeText("original $it") }
            fun objectCount() = storage.walkTopDown().filter { it.extension == "pack" }.sumOf { pack ->
                java.util.zip.ZipFile(pack).use { it.size() }
            }
            val first = TurnCheckpoint(storage, "project")
            val firstId = first.begin(worktree)
            assertEquals(600, objectCount())
            File(worktree, "file-1.txt").writeText("updated")
            first.recordPost(firstId, worktree)
            assertTrue(first.finish(firstId, worktree))

            val reopened = TurnCheckpoint(storage, "project")
            reopened.begin(worktree)
            assertEquals(601, objectCount())
            val archived = requireNotNull(reopened.record(firstId))
            val undo = reopened.stageUndo(archived, worktree)
            assertEquals("original 1", File(undo, "file-1.txt").readText())
            assertEquals("original 599", File(undo, "file-599.txt").readText())
        } finally {
            worktree.deleteRecursively()
            storage.deleteRecursively()
        }
    }

    @Test fun noChangeLeavesNoVisibleCheckpoint() = runTest {
        val root = temp.newFolder("worktree")
        File(root, "file.txt").writeText("original")
        val store = TurnCheckpoint(temp.newFolder("private-checkpoints"), "workspace-A")

        val id = store.begin(root)
        assertFalse(store.finish(id, root))
        assertEquals(null, store.latest())
    }

    @Test fun automaticGoalProgressDoesNotTurnAReadIntoAChangeOrPoisonUndo() = runTest {
        val root = temp.newFolder("worktree")
        val goal = File(root, ".rivet/goal.md").apply { parentFile!!.mkdirs(); writeText("goal") }
        val essay = File(root, "essay.txt").apply { writeText("original") }
        val store = TurnCheckpoint(temp.newFolder("private-checkpoints"), "workspace-A")

        val read = store.begin(root)
        store.recordPost(read, root)
        goal.writeText("progress after read")
        assertFalse(store.finish(read, root))
        assertEquals(null, store.latest())

        val write = store.begin(root)
        essay.writeText("edited")
        store.recordPost(write, root)
        goal.writeText("progress after write")
        assertTrue(store.finish(write, root))
        val record = requireNotNull(store.latest())
        assertEquals(listOf("essay.txt"), store.changes(record).map { it.path })
        val restored = store.stageUndo(record, root)
        assertEquals("original", File(restored, "essay.txt").readText())
        assertEquals("progress after write", File(restored, ".rivet/goal.md").readText())
    }

    @Test fun binaryCreateDeleteAndEditRestoreExactlyWithoutGitMetadata() = runTest {
        val root = temp.newFolder("worktree")
        val privateStorage = temp.newFolder("private-checkpoints")
        val original = byteArrayOf(0, 1, 2, 0xFF.toByte(), 10)
        File(root, "old.bin").writeBytes(original)
        File(root, "delete.txt").writeText("keep me")
        File(root, ".git").mkdir()
        File(root, ".git/index").writeText("user index")
        val store = TurnCheckpoint(privateStorage, "workspace-A")
        val id = store.begin(root)
        File(root, "old.bin").writeBytes(byteArrayOf(7, 8))
        File(root, "delete.txt").delete()
        File(root, "new.kt").writeText("val n = 1\n")
        assertTrue(store.finish(id, root))

        val record = store.latest()
        assertNotNull(record)
        val changes = store.changes(record!!)
        assertEquals(setOf("old.bin", "delete.txt", "new.kt"), changes.map { it.path }.toSet())
        val staged = store.stageUndo(record, root)
        assertArrayEquals(original, File(staged, "old.bin").readBytes())
        assertEquals("keep me", File(staged, "delete.txt").readText())
        assertFalse(File(staged, "new.kt").exists())
        assertEquals("user index", File(staged, ".git/index").readText())
        assertFalse(record.before.containsKey(".git/index"))
        assertTrue(staged.canonicalPath.startsWith(privateStorage.canonicalPath))

        store.markUndone(id)
        assertEquals(null, store.latest())
    }

    @Test fun newerEditRefusesUndoWithoutChangingEitherCopy() = runTest {
        val root = temp.newFolder("worktree")
        val target = File(root, "file.txt")
        target.writeText("before")
        val store = TurnCheckpoint(temp.newFolder("private-checkpoints"), "workspace-A")
        val id = store.begin(root)
        target.writeText("agent")
        store.finish(id, root)
        val record = store.latest()!!
        target.writeText("external")

        assertEquals(listOf("file.txt"), store.changes(record).map { it.path })

        try { store.stageUndo(record, root); throw AssertionError("Expected conflict") }
        catch (error: CheckpointFailure) { assertEquals("undo_conflict", error.code) }
        assertEquals("external", target.readText())
    }

    @Test fun refusedInstallCanDiscardOnlyTheDisposableRestoreStage() = runTest {
        val root = temp.newFolder("worktree")
        val original = File(root, "file.txt")
        original.writeText("before")
        val store = TurnCheckpoint(temp.newFolder("private-checkpoints"), "workspace-A")
        val id = store.begin(root)
        original.writeText("after")
        store.finish(id, root)
        val record = store.latest()!!
        val staged = store.stageUndo(record, root)

        store.discardStagedUndo(id)

        assertFalse(staged.exists())
        assertEquals("after", original.readText())
        assertNotNull(store.latest())
        assertEquals("before", File(store.stageUndo(record, root), "file.txt").readText())
    }

    @Test fun newerEditBeforeTurnEndsDoesNotBecomeUndoableAgentWork() = runTest {
        val root = temp.newFolder("worktree")
        val target = File(root, "file.txt")
        target.writeText("before")
        val store = TurnCheckpoint(temp.newFolder("private-checkpoints"), "workspace-A")
        val id = store.begin(root)
        target.writeText("agent")
        store.recordPost(id, root)
        assertTrue(store.matchesPost(id, root))
        target.writeText("external")
        assertFalse(store.matchesPost(id, root))
        try { store.finish(id, root); throw AssertionError("Expected conflict") }
        catch (error: CheckpointFailure) { assertEquals("undo_conflict", error.code) }
        assertEquals(null, store.latest())
        assertEquals("external", target.readText())
    }

    @Test fun checkpointsAreSeparatedByWorkspaceIdentity() = runTest {
        val root = temp.newFolder("worktree")
        val storage = temp.newFolder("private-checkpoints")
        File(root, "a").writeText("a")
        val first = TurnCheckpoint(storage, "workspace-A")
        val second = TurnCheckpoint(storage, "workspace-B")
        val id = first.begin(root)
        File(root, "a").writeText("b")
        first.finish(id, root)

        assertNotNull(first.latest())
        assertEquals(null, second.latest())
    }

    // A record written before `desynced`/`skipped` existed must still decode, and a
    // desynced Undo must not be offered again.
    @Test fun desyncedUndoIsNotOfferedAgainAndOlderRecordsStillDecode() = runTest {
        val root = temp.newFolder("worktree")
        File(root, "file.txt").writeText("original")
        val storage = temp.newFolder("private-checkpoints")
        val store = TurnCheckpoint(storage, "workspace-A")
        val id = store.begin(root)
        File(root, "file.txt").writeText("changed")
        assertTrue(store.finish(id, root))

        val recordFile = storage.walkTopDown().first { it.name == "checkpoint.json" }
        val legacy = JsonObject(Json.parseToJsonElement(recordFile.readText()).jsonObject
            .filterKeys { it != "desynced" && it != "skipped" })
        recordFile.writeText(legacy.toString())
        assertNotNull(store.latest())

        store.markDesynced(id)

        assertEquals(null, store.latest())
    }

    // Generated trees must not push a project past the entry cap, and must stay out
    // of the archive so Undo does not try to restore them.
    @Test fun ignoredFoldersStayOutOfTheCheckpoint() = runTest {
        val root = temp.newFolder("worktree")
        File(root, "src").mkdirs()
        File(root, "src/main.kt").writeText("val a = 1\n")
        File(root, "node_modules/pkg").mkdirs()
        File(root, "node_modules/pkg/index.js").writeText("module.exports = 1\n")
        File(root, "dist-out").mkdirs()
        File(root, "dist-out/bundle.js").writeText("x\n")
        File(root, "build").mkdirs()
        File(root, "build/out.js").writeText("x\n")
        File(root, ".gitignore").writeText("node_modules/\nbuild\n# keep src\n")
        File(root, ".rivetignore").writeText("dist*\n")
        val store = TurnCheckpoint(temp.newFolder("private-checkpoints"), "workspace-A")

        val id = store.begin(root)

        File(root, "src/main.kt").writeText("val a = 2\n")
        assertTrue(store.finish(id, root))
        val before = store.latest()!!.before.keys
        assertTrue(before.none { it.startsWith("node_modules") })
        assertTrue(before.none { it.startsWith("build") })
        assertTrue(before.none { it.startsWith("dist") })
        assertTrue(before.contains("src/main.kt"))
        assertTrue(before.contains(".gitignore"))
    }

    @Test fun stageUndoPreservesIgnoredDirectories() = runTest {
        val root = temp.newFolder("worktree")
        File(root, "src").mkdirs()
        File(root, "src/main.kt").writeText("val a = 1\n")
        File(root, "node_modules/pkg").mkdirs()
        File(root, "node_modules/pkg/index.js").writeText("module.exports = 1\n")
        File(root, ".gitignore").writeText("node_modules/\n")
        val store = TurnCheckpoint(temp.newFolder("private-checkpoints"), "workspace-A")

        val id = store.begin(root)
        File(root, "src/main.kt").writeText("val a = 2\n")
        assertTrue(store.finish(id, root))

        val staged = store.stageUndo(store.latest()!!, root)
        assertEquals("val a = 1\n", File(staged, "src/main.kt").readText())
        assertEquals("module.exports = 1\n", File(staged, "node_modules/pkg/index.js").readText())
    }

    @Test fun stageUndoRestoresPosixFilenamesThatEndWithDot() = runTest {
        val root = temp.newFolder("worktree")
        File(root, "foo.").writeText("before\n")
        val store = TurnCheckpoint(temp.newFolder("private-checkpoints"), "workspace-A")

        val id = store.begin(root)
        File(root, "foo.").writeText("after\n")
        assertTrue(store.finish(id, root))

        val staged = store.stageUndo(store.latest()!!, root)
        assertEquals("before\n", File(staged, "foo.").readText())
    }

    @Test fun appStateUnderRivetCreatedAfterRecordPostDoesNotConflictOnFinish() = runTest {
        val root = temp.newFolder("worktree")
        val store = TurnCheckpoint(temp.newFolder("private-checkpoints"), "workspace-A")

        val id = store.begin(root)
        File(root, "A.kt").writeText("class A\n")
        store.recordPost(id, root)

        // Persist run journal and run-checkpoint state after recordPost when .rivet did not yet exist.
        File(root, ".rivet/runs/run-1").mkdirs()
        File(root, ".rivet/runs/run-1/run.json").writeText("{}\n")
        File(root, ".rivet/checkpoints/cp-1").mkdirs()
        File(root, ".rivet/checkpoints/cp-1/meta.json").writeText("{}\n")

        assertTrue(store.matchesPost(id, root))
        assertTrue(store.finish(id, root))
        val record = store.latest()!!
        assertEquals(setOf("A.kt"), store.changes(record).map { it.path }.toSet())
        val staged = store.stageUndo(record, root)
        assertFalse(File(staged, "A.kt").exists())
    }
}
