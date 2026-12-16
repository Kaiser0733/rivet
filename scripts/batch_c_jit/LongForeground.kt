package com.kaiser.rivet.runtime

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.io.FileInputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

// Optional Linux replay. Bridge the Android descriptor reader to /proc/self/fd.
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class LongForeground {
    @Test fun aThreeSecondMarginPastTheOldCap() = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication()
        val tree = DocumentsContract.buildTreeDocumentUri("com.kaiser.rivet.long", "root")
        Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(ProviderInfo().apply {
            authority = tree.authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        })
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        app.contentResolver.takePersistableUriPermission(tree, flags)
        val selection = WorkspaceSelection(app)
        selection.select(tree, flags or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        val runtime = RuntimeController(app, selection, ManagedProcesses())
        var budget = 0L
        runtime.commandProcess = object : CommandProcess() {
            override suspend fun run(
                command: String, cwd: String, environment: Array<String>, timeoutMs: Long?,
                onOutput: ((String, String) -> Unit)?, memoryCapBytes: Long?,
                onChunk: ((Boolean, ByteArray, Int) -> Unit)?, onStarted: () -> Unit,
            ): CommandOutput = coroutineScope {
                budget = requireNotNull(timeoutMs)
                val native = CommandNative
                val (pid, stdout, stderr) = native.start(command, cwd, arrayOf("PATH=/usr/bin:/bin"),
                    addressSpaceLimitBytes(memoryCapBytes))
                val exited = CompletableDeferred<Int>()
                fun read(fd: Int, error: Boolean) = async(Dispatchers.IO) {
                    val capture = BoundedCapture()
                    FileInputStream("/proc/self/fd/$fd").use { input ->
                        native.closeFd(fd)
                        val buffer = ByteArray(4096)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            onChunk?.invoke(error, buffer, n)
                            capture.append(buffer, n)
                        }
                    }
                    capture
                }
                val out = read(stdout, false)
                val err = read(stderr, true)
                onStarted()
                launch(Dispatchers.IO) { exited.complete(native.waitFor(pid)) }
                try {
                    val end = awaitExitOrTimeout(exited, budget) {
                        native.stop(pid, 9)
                        withTimeout(5000) { exited.await() }
                    }
                    val a = out.await()
                    val b = err.await()
                    CommandOutput(end.exitCode, a.text(), b.text(), a.truncated, b.truncated, end.timedOut)
                } finally {
                    if (!exited.isCompleted) native.stop(pid, 9)
                }
            }
        }
        val command = """python3 -I -S -c 'import sys,time
line = "\033[32mfixture\033[0m\n" * 8192
print(line, flush=True)
print(line, file=sys.stderr, flush=True)
time.sleep(123)
print("DONE")'"""
        val start = System.nanoTime()
        val result = runtime.runCommand(command, "", 600_000)
        val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        println("HOST elapsed=$elapsed cap=$budget timeout=${result.timedOut} exit=${result.exitCode}" +
            " out=${result.stdout.length} err=${result.stderr.length} cached=${result.outputId != null}")
        assertTrue(result.stdoutTruncated && result.stderrTruncated)
        assertTrue(result.stdout.length < 8400 && result.stderr.length < 8400 && result.outputId != null)
        assertTrue(elapsed >= 120_000)
        assertEquals("command terminated at the old cap", false, result.timedOut)
        assertEquals(0, result.exitCode)
        assertTrue(result.stdout.endsWith("DONE\n"))
        assertEquals(600_000L, budget)
    }
}
