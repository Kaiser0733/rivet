package com.kaiser.rivet.runtime

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import com.kaiser.rivet.agent.ToolchainContext
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ToolchainTerminalCommandsJiTTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun gh() = exposes("gh", "librivet_gh.so")
    @Test fun curl() = exposes("curl", "librivet_curl.so")
    @Test fun jq() = exposes("jq", "librivet_jq.so")
    @Test fun ssh() = exposes("ssh", "librivet_ssh.so")
    @Test fun scp() = exposes("scp", "librivet_scp.so", "librivet_ssh.so")
    @Test fun sshKeygen() = exposes("ssh-keygen", "librivet_ssh_keygen.so")
    @Test fun ripgrep() = exposes("rg", "librivet_rg.so")
    @Test fun zip() = exposes("zip", "librivet_zip.so")
    @Test fun unzip() = exposes("unzip", "librivet_unzip.so")
    @Test fun tar() = exposes("tar", "librivet_tar.so")

    @Test fun gzipUsesTheExistingNativeBusyBox() = exposes("gzip", "libbusybox.so")

    @Test fun oldNativePathIsRepairedAndMissingToolsDisappear() = runBlocking {
        val (chain, native) = fixture()
        val staged = native.file("librivet_gh.so")
        val farm = requireNotNull(chain.binDir).apply { mkdirs() }
        val previousInstall = File(native.parentFile, "old-install/librivet_gh.so")
        Files.createSymbolicLink(File(farm, "gh").toPath(), previousInstall.toPath())
        Files.createSymbolicLink(File(farm, "jq").toPath(), previousInstall.toPath())
        chain.ensurePrepared()
        assertEquals(staged, File(farm, "gh").canonicalFile)
        assertFalse(Files.isSymbolicLink(File(farm, "jq").toPath()))
        assertFalse(ToolchainContext.line(chain.availability()).contains("jq"))
    }

    @Test fun noManifestOnlyExecutablesOrDisguisedWritableSymlinks() = runBlocking {
        val (chain, native) = fixture()
        File(native, "librivet_gh.so").createNewFile() // deliberately not executable
        Files.createSymbolicLink(File(native, "librivet_jq.so").toPath(),
            tmp.root.file("outside-native-directory"))
        native.file("librivet_scp.so") // companion ssh was not supplied
        chain.ensurePrepared()
        assertEquals(SYSTEM_PATH, chain.path())
        val line = ToolchainContext.line(chain.availability())
        assertFalse(line.contains("Bundled terminal commands:"))
        for (name in listOf("gh", "jq", "scp")) {
            assertFalse(Files.isSymbolicLink(File(chain.binDir, name).toPath()))
        }
    }

    @Test fun cliConfigIsAppPrivateAndNoAccountTokenIsInjected() = runBlocking {
        val (chain, native) = fixture()
        native.file("librivet_gh.so")
        chain.ensurePrepared()
        val fakeAccountToken = "fake-account-and-providers-pat-not-for-the-shell"
        File(native.parentFile, "encrypted-vault-fixture").writeText(fakeAccountToken)
        val workspace = tmp.newFolder("project")
        val home = tmp.newFolder("project-home")
        val base = baseEnvironment(home, chain.path(), workspace, workspace)
        val owner = Job()
        try {
            val env = chain.commandEnvironment(base, owner)
            assertTrue("GH_CONFIG_DIR=${chain.dataRoot}/gh" in env)
            assertFalse(env.any { it.contains(fakeAccountToken) || it.startsWith("GH_TOKEN=") ||
                it.startsWith("GITHUB_TOKEN=") || it.startsWith("GH_ENTERPRISE_TOKEN=") ||
                it.startsWith("GIT_CONFIG_VALUE_") })
            val explicit = "GH_TOKEN=fake-user-supplied-only"
            assertTrue(explicit in chain.commandEnvironment(base + explicit, owner))
        } finally {
            owner.cancel()
        }
    }

    private fun exposes(command: String, binary: String, vararg also: String) = runBlocking {
        val (chain, native) = fixture()
        val expected = native.file(binary)
        also.forEach { native.file(it) }
        assertNull(chain.ensurePrepared())
        val commandPath = File(requireNotNull(chain.binDir), command)
        assertTrue("Absent or not executable: $command", commandPath.canExecute())
        assertTrue(Files.isSymbolicLink(commandPath.toPath()))
        assertEquals(expected, commandPath.canonicalFile)
        assertEquals(chain.binDir?.absolutePath, chain.path().substringBefore(':'))
        assertTrue(ToolchainContext.line(chain.availability()).contains("Bundled terminal commands:"))
        assertTrue(ToolchainContext.line(chain.availability()).substringAfter("Bundled terminal commands:")
            .trim().trimEnd('.').split(", ").contains(command))
        assertEquals(emptyList<String>(), chain.availability().writableEntryPoints)
    }

    private fun File.file(name: String) = File(this, name).apply {
        writeText("host-only stand-in; production binaries are ELF-verified before import")
        check(setExecutable(true, true))
    }

    private fun fixture(): Pair<Toolchain, File> {
        val base = RuntimeEnvironment.getApplication()
        val native = tmp.newFolder("native")
        val files = tmp.newFolder("files")
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = files
            override fun getApplicationInfo() = ApplicationInfo(base.applicationInfo).apply {
                nativeLibraryDir = native.path
            }
        }
        return Toolchain(context) to native
    }
}
