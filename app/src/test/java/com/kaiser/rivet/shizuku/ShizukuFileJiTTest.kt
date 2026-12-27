package com.kaiser.rivet.shizuku

import java.io.File
import java.util.Base64
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShizukuFileJiTTest {
    @get:Rule val temp = TemporaryFolder()
    private val service = ShizukuShellService()

    private fun call(json: String) = JSONObject(json)

    @Test fun boundServiceWritesReadsListsCopiesMovesAndDeletes() {
        val root = temp.newFolder("device")
        val file = File(root, "options.txt")
        val written = call(service.fileWrite(file.path, 0, "alpha".toByteArray(), false))
        assertTrue(written.toString(), written.getBoolean("ok"))
        assertTrue(call(service.fileWrite(file.path, 0, " beta".toByteArray(), true)).getBoolean("ok"))
        assertEquals("alpha beta", file.readText())

        val read = call(service.fileRead(file.path, 0, 64))
        assertTrue(read.getBoolean("ok"))
        assertEquals("alpha beta",
            String(Base64.getDecoder().decode(read.getString("data")), Charsets.UTF_8))
        val listed = call(service.fileList(root.path))
        assertEquals("options.txt", listed.getJSONArray("entries").getJSONObject(0).getString("name"))
        assertTrue(call(service.fileStat(file.path)).getBoolean("ok"))

        val copy = File(root, "copy.txt")
        assertTrue(call(service.fileCopy(file.path, copy.path, false, false)).getBoolean("ok"))
        val nested = File(root, "nested")
        assertTrue(call(service.fileMove(copy.path, nested.path, false)).getBoolean("ok"))
        assertFalse(copy.exists())
        assertTrue(nested.isFile)

        val dir = File(root, "tree/sub")
        assertTrue(call(service.fileMkdir(dir.path, true)).getBoolean("ok"))
        File(dir, "x.txt").writeText("x")
        assertTrue(call(service.fileCopy(File(root, "tree").path, File(root, "tree2").path, true, false))
            .getBoolean("ok"))
        assertTrue(File(root, "tree2/sub/x.txt").isFile)
        assertTrue(call(service.fileDelete(File(root, "tree").path, true)).getBoolean("ok"))
        assertFalse(File(root, "tree").exists())
        assertTrue(call(service.fileDelete(file.path, false)).getBoolean("ok"))
        assertFalse(file.exists())
    }

    @Test fun serviceRefusesRootDeleteAndReportsMissingFiles() {
        val root = call(service.fileDelete("/", true))
        assertFalse(root.getBoolean("ok"))
        assertEquals("protected_path", root.getString("error"))
        val missing = call(service.fileRead(File(temp.root, "absent").path, 0, 32))
        assertFalse(missing.getBoolean("ok"))
        assertEquals("not_found", missing.getString("error"))
        val relative = call(service.fileList("relative/path"))
        assertEquals("invalid_path", relative.getString("error"))
    }

    @Test fun controllerSerializesFileCallsAndRequiresAChannel() = runTest {
        val backend = Backend(uid = 2000)
        val controller = ShizukuController(backend, backgroundScope)
        var failure: ShizukuShellException? = null
        try {
            controller.fileList("/sdcard")
        } catch (e: ShizukuShellException) {
            failure = e
        }
        assertEquals("shizuku_not_connected", failure?.code)

        controller.setEnabled(true)
        val channel = Channel()
        backend.events.onConnected(channel)
        assertEquals("""{"ok":true,"entries":[]}""", controller.fileList("/sdcard"))
        assertEquals("/sdcard", channel.paths.single())
        assertTrue(controller.fileMkdir("/sdcard/game", true).contains("ok"))
        assertTrue(controller.fileDelete("/sdcard/game", true).contains("ok"))
        assertEquals(3, channel.paths.size)
    }

    private class Backend(private val uid: Int) : ShizukuBackend {
        lateinit var events: ShellServiceEvents
        override fun installed() = true
        override fun binderAlive() = true
        override fun permissionGranted() = true
        override fun shellUid() = uid
        override fun unsupportedVersion() = false
        override fun requestPermission(requestCode: Int) {}
        override fun watch(listener: ShizukuWatch) {}
        override fun bindShell(events: ShellServiceEvents) { this.events = events }
        override fun unbindShell(remove: Boolean) {}
    }

    private class Channel : ShizukuShellChannel {
        val paths = mutableListOf<String>()
        override suspend fun run(command: String, cwd: String, timeoutMs: Int,
                                onChunk: (Boolean, ByteArray, Int) -> Unit) =
            ShizukuShellFinished(0, false, false, null)
        override fun cancel() {}
        override suspend fun fileList(path: String): String {
            paths += path
            return """{"ok":true,"entries":[]}"""
        }
        override suspend fun fileMkdir(path: String, parents: Boolean): String {
            paths += path
            return """{"ok":true}"""
        }
        override suspend fun fileDelete(path: String, recursive: Boolean): String {
            paths += path
            return """{"ok":true}"""
        }
    }
}
