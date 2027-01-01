package com.kaiser.rivet.agent

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspacePath
import java.io.File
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
class ProjectInstructionsTest {
    private val tree = DocumentsContract.buildTreeDocumentUri("com.kaiser.rivet.instructions", "root")
    private lateinit var provider: TestDocumentsProvider
    private lateinit var workspace: SafWorkspace

    @Before fun setup() {
        val info = ProviderInfo().apply {
            authority = tree.authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }
        provider = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(info).get()
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        resolver.takePersistableUriPermission(tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        workspace = SafWorkspace(resolver, tree)
    }

    private suspend fun instruction(path: String, content: String) {
        val entry = workspace.createFile(WorkspacePath.parse(path))
        provider.nodes[entry.documentId]!!.bytes.writeText(content)
    }

    @Test fun rootAndOnlyApplicableNestedInstructionsLoadInOrder() = runBlocking {
        workspace.createDirectory(WorkspacePath.parse("src"))
        workspace.createDirectory(WorkspacePath.parse("other"))
        instruction("AGENTS.md", "root rule")
        instruction("src/AGENTS.md", "src rule")
        instruction("other/AGENTS.md", "other rule")
        val loader = ProjectInstructions(workspace)

        val result = loader.load(mapOf(WorkspacePath.parse("src/Main.kt") to false))

        assertTrue(result.text.indexOf("root rule") < result.text.indexOf("src rule"))
        assertFalse(result.text.contains("other rule"))
        assertTrue(result.files == listOf("AGENTS.md", "src/AGENTS.md"))
        assertFalse(result.limited)
    }

    @Test fun aProjectWithoutAgentsMdGetsATemplateSuggestion() = runBlocking {
        val result = ProjectInstructions(workspace).load(emptyMap())
        assertTrue(result.entries.isEmpty())
        assertTrue(result.notices.any { "No project AGENTS.md" in it && "Optional: create AGENTS.md" in it })
        assertFalse(result.limited)

        instruction("AGENTS.md", "root rule")
        val withFile = ProjectInstructions(workspace).load(mapOf(WorkspacePath.parse("AGENTS.md") to false))
        assertFalse(withFile.notices.any { "No project AGENTS.md" in it })
    }

    @Test fun oversizedAndMalformedInstructionsAreMarkedAndBounded() = runBlocking {
        workspace.createDirectory(WorkspacePath.parse("src"))
        instruction("AGENTS.md", "x".repeat(ProjectInstructions.PER_FILE_BYTES + 1))
        instruction("src/AGENTS.md", "\u0000bad")
        val result = ProjectInstructions(workspace).load(mapOf(WorkspacePath.parse("src/Main.kt") to false))
        assertTrue(result.limited)
        assertTrue(result.text.contains("AGENTS.md: skipped"))
        assertTrue(result.text.contains("src/AGENTS.md: unreadable"))
        assertFalse(result.text.contains("x".repeat(100)))
    }

    @Test fun directoryAndDepthOmissionsReachThePrompt() = runBlocking {
        val paths = (1..70).associate { WorkspacePath.parse("dir-$it") to true } +
            (WorkspacePath.parse((1..33).joinToString("/") { "d$it" }) to true)
        val result = ProjectInstructions(workspace).load(paths)

        assertTrue(result.limited)
        assertTrue(result.notices.any { "directory depth" in it })
        assertTrue(result.notices.any { "directories" in it })
        assertTrue(ProjectContext.updates(emptyList(), "tree", result).single()
            .internalContext!!.content.contains("omitted"))
    }

    @Test fun toolTargetsRemainInsideWorkspaceAndAreDeterministic() {
        val loader = ProjectInstructions(workspace)
        val targets = loader.targets(AgentToolCall("1", "move_path",
            """{"path":"src/A.kt","destination":"lib"}"""))
        assertTrue(targets.keys.map { it.value } == listOf("src/A.kt", "lib"))
        assertTrue(loader.targets(AgentToolCall("3", "download_file",
            """{"url":"https://example.test/file","path":"assets/file.bin"}"""))
            .keys.map { it.value } == listOf("assets/file.bin"))
        assertTrue(loader.targets(AgentToolCall("2", "read_file", """{"path":"../outside"}""")).isEmpty())
        assertTrue(ProjectInstructions.targets(AgentToolCall("4", "write_file",
            """{"path":"src/Main.kt"}""")) == mapOf(WorkspacePath.parse("src/Main.kt") to false))
    }
    @Test fun userGlobalLoadsFirstThenBaseThenLocalAndIdenticalContentDedups() = runBlocking {
        workspace.createDirectory(WorkspacePath.parse("src"))
        instruction("AGENTS.md", "root rule")
        instruction("CLAUDE.md", "root claude")
        instruction("AGENTS.local.md", "root local")
        instruction("src/AGENTS.md", "src rule")
        instruction("src/CLAUDE.md", "src rule")
        val global = File.createTempFile("rivet-global-", ".md").apply { writeText("global rule") }
        try {
            val result = ProjectInstructions(workspace, global)
                .load(mapOf(WorkspacePath.parse("src/Main.kt") to false))
            assertTrue(result.text.indexOf("global rule") < result.text.indexOf("root rule"))
            assertTrue(result.text.indexOf("root rule") < result.text.indexOf("root claude"))
            assertTrue(result.text.indexOf("root claude") < result.text.indexOf("root local"))
            assertTrue(result.text.indexOf("root local") < result.text.indexOf("src rule"))
            assertEquals(1, result.files.count { it == "src/AGENTS.md" })
            assertFalse(result.files.contains("src/CLAUDE.md"))
            assertTrue(result.files.contains(ProjectInstructions.GLOBAL_PATH))
        } finally {
            global.delete()
        }
    }

}
