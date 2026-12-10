package com.kaiser.rivet.runtime

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class PythonPreparationFailureTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun brokenPythonIsNotPublishedAndTheNextCommandGetsTheSameWarning() = runBlocking {
        val files = temp.newFolder("files")
        val native = temp.newFolder("native")
        val runtime = Toolchain(context(native) { files })
        val home = checkNotNull(runtime.pythonHome)
        File(home, "lib/python3.12").mkdirs()
        File(home, "lib/python3.12/os.py").createNewFile()
        File(home, "SYMLINKS.manifest").createNewFile()
        File(home, PYTHON_MARKER).writeText(PYTHON_STDLIB_VERSION)
        val collision = checkNotNull(runtime.pythonTmp).apply { writeText("not a directory") }
        val farm = checkNotNull(runtime.binDir).apply { mkdirs() }
        val python = File(native, "libpython3.so").apply { createNewFile() }
        val pip = File(native, "libpip.so").apply { createNewFile() }
        File(native, "libbusybox.so").createNewFile()
        Files.createSymbolicLink(File(farm, "python3").toPath(), python.toPath())
        Files.createSymbolicLink(File(farm, "pip").toPath(), pip.toPath())

        val warning = runtime.ensurePrepared()
        assertTrue(warning.orEmpty().contains("Sandbox Python is unavailable"))
        assertTrue(warning.orEmpty().contains("temporary directory"))
        assertFalse(runtime.availability().python)
        assertTrue(runtime.availability().busybox)
        assertFalse(File(farm, "python3").exists())
        assertFalse(File(farm, "pip").exists())
        assertTrue(runtime.commandEnvironment(emptyList(), kotlinx.coroutines.Job()).none { it.startsWith("PYTHONHOME=") })
        collision.delete()
        assertEquals(warning, runtime.ensurePrepared())
    }

    @Test fun twoControllersCannotPrepareTheSameRuntimeAtOnce() = runBlocking {
        val files = temp.newFolder("files")
        val native = temp.newFolder("native")
        val firstEntered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val secondEntered = CountDownLatch(1)
        val first = Toolchain(context(native) {
            firstEntered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            files
        })
        val second = Toolchain(context(native) {
            secondEntered.countDown()
            files
        })
        val firstCall = async(Dispatchers.IO) { first.ensurePrepared() }
        try {
            assertTrue(firstEntered.await(5, TimeUnit.SECONDS))
            val secondCall = async(start = CoroutineStart.UNDISPATCHED) { second.ensurePrepared() }
            assertEquals(1L, secondEntered.count)
            release.countDown()
            secondCall.await()
            assertEquals(0L, secondEntered.count)
        } finally {
            release.countDown()
            firstCall.await()
        }
    }

    private fun context(native: File, files: () -> File): Context =
        object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun getApplicationInfo() = ApplicationInfo().apply { nativeLibraryDir = native.path }
            override fun getFilesDir() = files()
        }
}
