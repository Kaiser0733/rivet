package com.kaiser.rivet.agent

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspacePath
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class ProjectInstructionsQueryCountJiTTest {
    private val tree = DocumentsContract.buildTreeDocumentUri("com.kaiser.rivet.instructions.queries", "root")
    private lateinit var provider: TestDocumentsProvider
    private lateinit var workspace: SafWorkspace
    private val documentQueries = AtomicInteger(0)
    private val openCalls = AtomicInteger(0)
    private var rawId = 0

    @Before fun setup() {
        val info = ProviderInfo().apply {
            authority = tree.authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }
        provider = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(info).get()
        provider.beforeQueryDocument = { documentQueries.incrementAndGet() }
        provider.beforeOpenDocument = { _, _ -> openCalls.incrementAndGet() }
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        resolver.takePersistableUriPermission(
            tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        workspace = SafWorkspace(resolver, tree)
    }

    private fun resetCounts() {
        provider.childQueries = 0
        documentQueries.set(0)
        openCalls.set(0)
    }

    private suspend fun instruction(path: String, content: String): String {
        val entry = workspace.createFile(WorkspacePath.parse(path))
        provider.nodes[entry.documentId]!!.bytes.writeText(content)
        return entry.documentId
    }

    private fun addRawNode(parentId: String, name: String, directory: Boolean, content: String = ""): String {
        val id = "raw-${++rawId}"
        val file = File.createTempFile("instruction-node", ".test", RuntimeEnvironment.getApplication().cacheDir)
        if (!directory) file.writeText(content)
        provider.nodes[id] = TestDocumentsProvider.Node(name, parentId, directory, file)
        return id
    }

    @Test fun nestedTargetsEnumerateEachDirectoryOnceAndPreserveOrder() = runBlocking {
        workspace.createDirectory(WorkspacePath.parse("src"))
        workspace.createDirectory(WorkspacePath.parse("src/feature"))
        workspace.createDirectory(WorkspacePath.parse("src/feature/sub"))
        workspace.createDirectory(WorkspacePath.parse("lib"))
        workspace.createDirectory(WorkspacePath.parse("lib/util"))
        workspace.createDirectory(WorkspacePath.parse("unrelated"))
        instruction("AGENTS.md", "root agents")
        instruction("CLAUDE.local.md", "root claude local")
        instruction("src/CLAUDE.md", "src claude")
        instruction("lib/util/AGENTS.md", "lib util agents")
        instruction("src/feature/sub/AGENTS.local.md", "sub agents local")
        instruction("src/feature/sub/Main.kt", "fun main() {}")
        instruction("unrelated/AGENTS.md", "unrelated rule")

        resetCounts()
        val result = ProjectInstructions(workspace).load(
            mapOf(
                WorkspacePath.parse("src/feature/sub/Main.kt") to false,
                WorkspacePath.parse("lib/util") to true,
            ),
        )

        assertEquals(
            listOf(
                "AGENTS.md",
                "CLAUDE.local.md",
                "src/CLAUDE.md",
                "lib/util/AGENTS.md",
                "src/feature/sub/AGENTS.local.md",
            ),
            result.files,
        )
        assertEquals(listOf(1, 4, 6, 9, 15), result.entries.map { it.order })
        assertFalse(result.text.contains("unrelated rule"))
        assertFalse(result.limited)
        assertTrue(result.notices.isEmpty())
        assertEquals("only matching instruction files should be opened", 5, openCalls.get())
        // Six targeted directories: root, lib, src, lib/util, src/feature, src/feature/sub.
        assertTrue(
            "expected at most 6 child queries (1 per targeted directory), got ${provider.childQueries}",
            provider.childQueries <= 6,
        )
        assertTrue(
            "expected at most 1 root document query, got ${documentQueries.get()}",
            documentQueries.get() <= 1,
        )
    }

    @Test fun missingAncestorsShortCircuitWithoutRepeatedRootQueries() = runBlocking {
        instruction("AGENTS.md", "root rule")

        resetCounts()
        val result = ProjectInstructions(workspace).load(
            mapOf(WorkspacePath.parse("missing/deep/nested/Main.kt") to false),
        )

        assertEquals(listOf("AGENTS.md"), result.files)
        assertFalse(result.limited)
        assertTrue(result.notices.isEmpty())
        assertEquals(1, openCalls.get())
        assertEquals(
            "only root should be enumerated when an intermediate directory is missing",
            1,
            provider.childQueries,
        )
        assertTrue(
            "expected at most 1 root document query, got ${documentQueries.get()}",
            documentQueries.get() <= 1,
        )
    }

    @Test fun duplicateCandidateFilesAndDirectoriesAreRejectedWithinOneQueryPerDirectory() = runBlocking {
        val src = workspace.createDirectory(WorkspacePath.parse("src"))
        addRawNode(src.documentId, "AGENTS.md", directory = false, content = "first duplicate")
        addRawNode(src.documentId, "AGENTS.md", directory = false, content = "second duplicate")
        instruction("src/CLAUDE.md", "unique claude rule")
        val dupA = addRawNode("root", "dup", directory = true)
        addRawNode("root", "dup", directory = true)
        addRawNode(dupA, "AGENTS.md", directory = false, content = "ambiguous dir rule")

        resetCounts()
        val result = ProjectInstructions(workspace).load(
            mapOf(
                WorkspacePath.parse("src/Main.kt") to false,
                WorkspacePath.parse("dup/App.kt") to false,
            ),
        )

        assertEquals(listOf("src/CLAUDE.md"), result.files)
        assertTrue(result.text.contains("unique claude rule"))
        assertFalse(result.text.contains("first duplicate"))
        assertFalse(result.text.contains("second duplicate"))
        assertFalse(result.text.contains("ambiguous dir rule"))
        assertTrue(
            "duplicate candidate file must report unreadable",
            result.notices.contains("[src/AGENTS.md: unreadable]"),
        )
        assertTrue(
            "duplicate directory must report unreadable",
            result.notices.any { "dup" in it && "unreadable" in it },
        )
        assertEquals("only the unique candidate file should be opened", 1, openCalls.get())
        assertTrue(
            "expected at most 2 child queries (root and src), got ${provider.childQueries}",
            provider.childQueries <= 2,
        )
        assertTrue(
            "expected at most 1 root document query, got ${documentQueries.get()}",
            documentQueries.get() <= 1,
        )
    }

    @Test fun liveEditsAndAddedFilesReflectOnNextLoadWithBoundedQueries() = runBlocking {
        workspace.createDirectory(WorkspacePath.parse("src"))
        val rootAgentsId = instruction("AGENTS.md", "v1 root")
        val loader = ProjectInstructions(workspace)
        val targets = mapOf(WorkspacePath.parse("src/Main.kt") to false)

        resetCounts()
        val first = loader.load(targets)
        assertEquals(listOf("AGENTS.md"), first.files)
        assertTrue(first.text.contains("v1 root"))
        assertTrue(
            "first load expected at most 2 child queries, got ${provider.childQueries}",
            provider.childQueries <= 2,
        )

        provider.nodes[rootAgentsId]!!.bytes.writeText("v2 root")
        instruction("src/AGENTS.local.md", "new local rule")

        resetCounts()
        val second = loader.load(targets)
        assertEquals(listOf("AGENTS.md", "src/AGENTS.local.md"), second.files)
        assertTrue(second.text.contains("v2 root"))
        assertFalse(second.text.contains("v1 root"))
        assertTrue(second.text.contains("new local rule"))
        assertTrue(
            "second load expected at most 2 child queries, got ${provider.childQueries}",
            provider.childQueries <= 2,
        )
    }

    @Test fun cancellationDuringReadStopsLoadCleanlyWithinBoundedQueries() = runBlocking {
        workspace.createDirectory(WorkspacePath.parse("src"))
        workspace.createDirectory(WorkspacePath.parse("src/sub"))
        instruction("src/AGENTS.md", "src rule")
        val loader = ProjectInstructions(workspace)
        val gate = CountDownLatch(1)
        val started = CountDownLatch(1)
        provider.blockNextRead = gate
        provider.readStarted = started

        resetCounts()
        try {
            val job = async(kotlinx.coroutines.Dispatchers.Default, start = CoroutineStart.LAZY) {
                loader.load(mapOf(WorkspacePath.parse("src/sub/Main.kt") to false))
            }
            job.start()
            assertTrue("expected instruction read to start", started.await(5, TimeUnit.SECONDS))
            job.cancel()
            job.join()

            assertTrue("cancelled load must cancel cleanly instead of returning a partial set", job.isCancelled)
            assertTrue(
                "expected at most 3 child queries before cancellation, got ${provider.childQueries}",
                provider.childQueries <= 3,
            )
        } finally {
            gate.countDown()
            provider.blockNextRead = null
            provider.readStarted = null
        }
    }
}
