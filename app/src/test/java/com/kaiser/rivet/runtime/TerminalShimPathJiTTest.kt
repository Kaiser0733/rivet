package com.kaiser.rivet.runtime

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import java.io.File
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
class TerminalShimPathJiTTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun farmResolvesXdgOpenAndClipboardShimsToTheNativeLauncher() = runBlocking {
        val base = RuntimeEnvironment.getApplication()
        val files = temp.newFolder("files")
        val native = temp.newFolder("native")
        val launcher = File(native, "librivetfetch.so").apply {
            writeText("native launcher fixture")
            check(setExecutable(true, false))
        }
        File(native, "libpython3.so").apply {
            writeText("python fixture")
            check(setExecutable(true, false))
        }
        File(native, "libbusybox.so").apply {
            writeText("busybox fixture")
            check(setExecutable(true, false))
        }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = files
            override fun getApplicationInfo() = ApplicationInfo(base.applicationInfo).apply {
                nativeLibraryDir = native.path
            }
        }
        val home = File(files, "toolchain/python")
        File(home, "lib/python3.12").mkdirs()
        File(home, "lib/python3.12/os.py").createNewFile()
        File(home, "bin").mkdirs()
        File(home, "bin/pip").createNewFile()
        File(home, "SYMLINKS.manifest").createNewFile()
        File(home, PYTHON_MARKER).writeText(PYTHON_STDLIB_VERSION)
        val farm = File(files, "toolchain/bin").apply { mkdirs() }
        val chain = Toolchain(context)
        assertNull(chain.ensurePrepared())
        assertTrue("farm missing from PATH: ${chain.path()}", chain.path().startsWith(farm.absolutePath + ":"))
        for (name in listOf(
            "xdg-open", "termux-clipboard-set", "termux-clipboard-get", "xclip", "xsel",
        )) {
            val link = File(farm, name)
            assertTrue("$name was not published by the toolchain", link.isFile && link.canExecute())
            assertEquals("$name did not resolve to the native launcher", launcher.canonicalFile, link.canonicalFile)
        }
        assertTrue(File(home, "lib/python3.12/_rivet_terminal.py").isFile)
        val ready = Toolchain::class.java.getDeclaredMethod("getTerminalShimsReady").invoke(chain) as Boolean
        assertTrue("terminal shims were not marked ready", ready)
    }
}
