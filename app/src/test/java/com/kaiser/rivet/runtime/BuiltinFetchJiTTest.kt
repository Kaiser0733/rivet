package com.kaiser.rivet.runtime

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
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
class BuiltinFetchJiTTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun cleanAndUpgradeFarmsExposeNativeDownloadersNeverBusyboxWget() = runBlocking {
        val base = RuntimeEnvironment.getApplication()
        val files = temp.newFolder("files")
        val native = temp.newFolder("native")
        val launcher = File(native, "librivetfetch.so").apply { createNewFile() }
        File(native, "libpython3.so").createNewFile()
        val busybox = File(native, "libbusybox.so").apply { createNewFile() }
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
        Files.createSymbolicLink(File(farm, "wget").toPath(), busybox.toPath())
        val chain = Toolchain(context)
        assertNull(chain.ensurePrepared())
        for (name in listOf("wget", "curl")) {
            assertEquals("$name was not published via a native entry point", launcher, File(farm, name).canonicalFile)
        }
        assertTrue(File(home, "lib/python3.12/_rivet_fetch.py").isFile)
    }
}
