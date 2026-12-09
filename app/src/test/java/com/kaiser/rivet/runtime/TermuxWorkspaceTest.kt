package com.kaiser.rivet.runtime

import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspacePath
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TermuxWorkspaceTest {
    @get:Rule val temp = TemporaryFolder()
    private val external = "com.android.externalstorage.documents"
    private val downloads = "com.android.providers.downloads.documents"

    @Test fun mapsOnlySubfoldersOfKnownMountedVolumes() {
        val volume = temp.newFolder()
        fun root(authority: String, id: String) = TermuxWorkspace.root(authority, id) {
            volume.takeIf { _ -> it == "primary" || it == "7123-0001" }
        }
        assertEquals(volume.resolve("Docs/p"), root(external, "primary:Docs/p"))
        assertEquals(volume.resolve("Docs/p"), root(external, "7123-0001:Docs/p"))
        assertEquals(volume.resolve("Download/p"), root(downloads, "raw:${volume.path}/Download/p"))
        assertNull(root(downloads, "raw:${volume.path}/Download"))
        assertNull(root(downloads, "raw:${volume.path}/Download-elsewhere/p"))
        assertNull(root(downloads, "msd:32"))
        assertNull(root(external, "unmounted:Docs/p"))
        assertNull(root(external, "primary:"))
        assertNull(root(external, "primary:/data/data/com.termux/files/home"))
        assertNull(root(external, "primary:Docs/../secrets"))
        assertNull(root("untrusted.provider", "primary:Docs/p"))
        assertNull(root("com.termux.documents", "/data/data/com.termux/files/home"))
    }

    @Test fun absoluteAliasesMustStayInsideTheSelectedProject() {
        val root = temp.newFolder("project")
        assertEquals(WorkspacePath.ROOT, TermuxWorkspace.relative(root, root.path))
        assertEquals("src", TermuxWorkspace.relative(root, root.resolve("src").path)?.value)
        assertNull(TermuxWorkspace.relative(root, "${root.path}-other/file"))
        assertThrows(WorkspaceFailure::class.java) { TermuxWorkspace.relative(root, "${root.path}/../private") }
    }

    @Test fun usesTheSameFilesOnTheSecondCommandToo() {
        val home = temp.newFolder("home")
        val root = temp.newFolder("project with ' quotes and \$dollar")
        val cwd = root.resolve("scripts").apply { mkdir() }
        val source = root.resolve("input.txt")
        val output = cwd.resolve("output.txt")
        for (index in 1..2) {
            source.writeText("revision $index")
            val job = cwd.resolve(".rivet-termux/$index").apply { mkdirs() }
            val receipt = job.resolve("access.txt").apply { writeText("token-$index\n") }
            val script = TermuxCommand.inSharedDirectory(
                "cat \"\$RIVET_WORKSPACE/input.txt\" > output.txt; printf 'warning' >&2",
                root.path, cwd.path, job.path, "token-$index", 256,
            )
            assertEquals(0 to "warning", shell(script, home))
            assertEquals(source.readText(), output.readText())
            assertEquals("seen:token-$index\n", receipt.readText())
            assertFalse(home.resolve("output.txt").exists())
        }
    }

    @Test fun aMismatchedOrRemovedDirectoryStopsBeforeTheUserCommand() {
        val home = temp.newFolder("home")
        val root = temp.newFolder("project")
        val job = root.resolve(".rivet-termux/job").apply { mkdirs() }
        job.resolve("access.txt").writeText("another grant\n")
        for (cwd in listOf(root, root.resolve("missing"))) {
            val script = TermuxCommand.inSharedDirectory("touch ran", root.path, cwd.path, job.path, "expected", 256)
            val (code, error) = shell(script, home)
            assertEquals(125, code)
            assertTrue(error, error.contains("Command not run"))
            assertFalse(root.resolve("ran").exists())
            assertFalse(home.resolve("ran").exists())
        }
    }

    @Test fun explicitTermuxOnlyCommandDoesNotInheritASharedPath() {
        val home = temp.newFolder("home")
        val elsewhere = temp.newFolder("private ' folder")
        val result = shell(TermuxCommand.inTermuxOnlyDirectory("pwd; printenv RIVET_WORKSPACE", elsewhere.path), home)
        assertEquals(1, result.first)
        assertEquals(elsewhere.path, result.second.trim())
    }

    private fun shell(script: String, cwd: File): Pair<Int, String> {
        val command = ProcessBuilder("bash", "-c", script.replace(TermuxCommand.BASH, "bash"))
            .directory(cwd).redirectErrorStream(true)
        command.environment()["RIVET_WORKSPACE"] = "/not-this-project"
        val process = command.start()
        val output = process.inputStream.bufferedReader().readText()
        return process.waitFor() to output
    }
}
