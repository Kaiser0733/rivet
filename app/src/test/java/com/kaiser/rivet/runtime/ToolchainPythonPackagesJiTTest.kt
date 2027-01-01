package com.kaiser.rivet.runtime

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import com.kaiser.rivet.agent.ToolchainContext
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
class ToolchainPythonPackagesJiTTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun packagesExtractAndLxmlNativeModulesLinkIntoTheApkLibraryDir() = runBlocking {
        val base = RuntimeEnvironment.getApplication()
        val native = tmp.newFolder("native")
        val files = tmp.newFolder("files")
        for (name in listOf("libbusybox.so", "libpython3.so") + PYTHON_PACKAGE_LINKS.values) {
            val file = File(native, name)
            file.writeText("host-only stand-in")
            check(file.setExecutable(true, false))
        }
        val home = File(files, "toolchain/python")
        val stdlib = File(home, "lib/python3.12").apply { mkdirs() }
        File(stdlib, "os.py").writeText("")
        File(home, "SYMLINKS.manifest").writeText("")
        File(home, PYTHON_MARKER).writeText(PYTHON_STDLIB_VERSION)
        File(home, "bin").mkdirs()
        File(home, "bin/pip").writeText("stand-in")
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = files
            override fun getApplicationInfo() = ApplicationInfo(base.applicationInfo).apply {
                nativeLibraryDir = native.path
            }
        }
        val chain = Toolchain(context)
        assertNull(chain.ensurePrepared())
        val site = File(home, "lib/python3.12/site-packages")
        for (module in listOf("pypdf", "requests", "bs4", "lxml", "markdown", "urllib3", "charset_normalizer")) {
            assertTrue("missing $module", File(site, "$module/__init__.py").isFile)
        }
        assertEquals(PYTHON_PACKAGES_VERSION, File(home, PYTHON_PACKAGES_MARKER).readText())
        for ((link, target) in PYTHON_PACKAGE_LINKS) {
            val symlink = File(home, link)
            assertTrue("not a symlink: $link", Files.isSymbolicLink(symlink.toPath()))
            assertEquals(File(native, target).canonicalFile, symlink.canonicalFile)
        }
        val line = ToolchainContext.line(chain.availability())
        for (capability in listOf("pypdf", "requests", "bs4", "lxml", "markdown",
            "node", "ffmpeg", "pandoc", "sqlite3", "RAM is tight", "curl --help")) {
            assertTrue("missing capability: $capability in $line", capability in line)
        }
    }
}
