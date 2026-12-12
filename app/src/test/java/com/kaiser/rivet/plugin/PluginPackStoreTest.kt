package com.kaiser.rivet.plugin

import com.kaiser.rivet.workspace.WorkspaceText
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginPackStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val store get() = PluginPackStore(temp.root)

    private fun review(text: String = notebook) = store.reviewLocal(text.byteInputStream())

    @Test fun nothingIsInstalledOnBadInputReviewOrCancel() {
        assertThrows(PackProblem::class.java) { review(notebook.replace("node", "private")) }
        assertNull(review().previous)
        assertTrue(store.installed().isEmpty())
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }

    @Test fun publishTheReviewedBytesNotALaterReadOfTheSource() {
        val bytes = notebook.toByteArray()
        val review = store.reviewLocal(bytes.inputStream())
        bytes.fill(0)
        store.install(review)
        val index = store.installed().single()
        assertEquals(PackSource.Local, index.source)
        assertEquals(WorkspaceText.sha256(notebook.toByteArray()), index.digest)
        assertEquals(review.candidate, store.preview(index))
        assertFalse(index.toString().contains("Private"))
        store.remove(index)
        assertTrue(store.installed().isEmpty())
    }

    @Test fun cancelledOrFailedReplacementLeavesOldRecordIntact() {
        val initial = review()
        store.install(initial)
        val update = review(notebook.replace("Lab", "Different publisher").replace("1.2.0", "1.3.0"))
        assertEquals(initial.candidate, update.previous)
        for (error in listOf(IOException(), CancellationException())) {
            assertThrows(error.javaClass) {
                store.install(update) {
                    assertTrue(temp.root.listFiles()!!.any { it.name.endsWith(".tmp") && it.length() > 0 })
                    throw error
                }
            }
            assertEquals(initial.candidate, store.preview(store.installed().single()))
            assertEquals(1, temp.root.listFiles()!!.size)
        }
    }

    @Test fun staleReviewPreviewAndRemovalDoNotTargetReplacement() {
        val old = review()
        store.install(old)
        val changed = review(notebook.replace("Private body", "Changed body"))
        val stale = review(notebook.replace("1.2.0", "1.2.1"))
        store.install(changed)
        assertNotEquals(old.candidate.index.digest, changed.candidate.index.digest)
        assertThrows(PackProblem::class.java) { store.install(stale) }
        assertThrows(PackProblem::class.java) { store.preview(old.candidate.index) }
        assertThrows(PackProblem::class.java) { store.remove(old.candidate.index) }
        assertEquals(changed.candidate, store.preview(store.installed().single()))
    }

    @Test fun sourceCannotBeClaimedByAMatchingPublisherOrDigest() {
        val example = store.reviewSample()
        store.install(example)
        val local = javaClass.getResourceAsStream("/rivet-packs/project-overview.rivetpack.json")!!
            .use { store.reviewLocal(it) }
        assertEquals(PackSource.Sample, local.previous!!.index.source)
        assertEquals(PackSource.Local, local.candidate.index.source)
        assertEquals(local.previous.index.digest, local.candidate.index.digest)
        assertEquals(PackSource.Sample, store.installed().single().source)
        store.install(local)
        assertEquals(PackSource.Local, store.installed().single().source)
    }

    @Test fun orphanedStagingAfterInterruptedPublicationIsNeverListed() {
        val previous = review()
        store.install(previous)
        val target = temp.root.listFiles()!!.single()
        val orphan = target.copyTo(File(temp.root, ".pending-1234.tmp"))
        assertEquals(listOf(previous.candidate.index), store.installed())
        assertFalse(orphan.exists())
    }

    @Test fun dataOnlyLoadedOnPreviewAndCorruptionRefused() {
        val review = review()
        store.install(review)
        val replacement = review(notebook.replace("1.2.0", "1.3.0"))
        val path = temp.root.listFiles()!!.single()
        RandomAccessFile(path, "rw").use {
            it.seek(it.length() - notebook.toByteArray().size)
            it.write(notebook.replace("Private body", "Mutated body").toByteArray())
        }
        assertEquals(review.candidate.index, store.installed().single())
        assertThrows(PackProblem::class.java) { store.preview(review.candidate.index) }
        assertThrows(PackProblem::class.java) { review() }
        assertThrows(PackProblem::class.java) { store.install(replacement) }
    }

    @Test fun noFollowingLinkOrUntrustedTargetIds() {
        val checked = review()
        val outside = temp.newFile("untouched")
        Files.createSymbolicLink(File(temp.root, "lab.notebook.pack").toPath(), outside.toPath())
        assertThrows(PackProblem::class.java) { store.installed() }
        assertThrows(PackProblem::class.java) { store.install(checked) }
        assertThrows(PackProblem::class.java) { store.remove(checked.candidate.index.copy(packId = "../untouched")) }
        assertTrue(outside.exists())
        assertEquals(0L, outside.length())
    }

    @Test fun capacityIsForDistinctInstalledIds() {
        repeat(16) { store.install(review(notebook.replace("lab.notebook", "lab.p$it"))) }
        assertThrows(PackProblem::class.java) { store.install(review()) }
        store.install(review(notebook.replace("lab.notebook", "lab.p0").replace("1.2.0", "2.0.0")))
        assertEquals(16, store.installed().size)
        assertEquals("2.0.0", store.installed().single { it.packId == "lab.p0" }.version)
    }

    @Test fun twoConcurrentReviewsCannotBothPublishAgainstAnEmptySlot() {
        val first = review()
        val second = review(notebook.replace("Lab", "Someone else"))
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val results = listOf(first, second).map { candidate ->
                pool.submit<Boolean> {
                    start.await()
                    try {
                        store.install(candidate)
                        true
                    } catch (_: PackProblem) {
                        false
                    }
                }
            }
            start.countDown()
            assertEquals(1, results.count { it.get(5, TimeUnit.SECONDS) })
            val published = store.preview(store.installed().single())
            assertTrue(published == first.candidate || published == second.candidate)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun syntheticExampleOnlyProjectsKnownNamesAndTypedMetadata() {
        val tool = store.reviewSample().candidate.manifest.tools.single()
        val names = listOf(".env", "app", "/data/app", "README.md", "token: abc", "build.gradle.kts")
        val example = ProjectOverview.preview(tool, names, Projection.entries.toSet())
        assertEquals(listOf("app", "README.md", "build.gradle.kts"), example.names)
        assertEquals(listOf(Projection.Android), example.manifests)
        val narrow = ProjectOverview.preview(tool.copy(steps = listOf(PackRead.TopLevel(1))), names,
            Projection.entries.toSet())
        assertEquals(listOf("app"), narrow.names)
        assertTrue(narrow.manifests.isEmpty())
    }
}
