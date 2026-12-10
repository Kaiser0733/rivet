package com.kaiser.rivet.runtime

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PythonCommandIsolationTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var home: File

    @Test fun stoppedCommandAndNextCommandNeverShareNativeFailureState() = runBlocking {
        val runtime = readyRuntime()
        val started = CompletableDeferred<Unit>()
        val launches = mutableListOf<List<String>>()
        runtime.commandProcess = object : CommandProcess() {
            override suspend fun run(command: String, cwd: String, environment: Array<String>, timeoutMs: Long?,
                onOutput: ((String, String) -> Unit)?, memoryCapBytes: Long?,
                onChunk: ((Boolean, ByteArray, Int) -> Unit)?, onStarted: () -> Unit): CommandOutput {
                launches += environment.toList()
                if (command == "wait") {
                    started.complete(Unit)
                    awaitCancellation()
                }
                return CommandOutput(0, "ok", "", false, false, false)
            }
        }
        val stopped = async { runtime.runCommand("wait", "", 5_000) }
        try {
            withTimeout(5_000) { started.await() }
        } finally {
            stopped.cancelAndJoin()
        }
        repeat(2) { assertEquals("ok", runtime.runCommand("next", "", 5_000).stdout) }
        val ids = launches.map { env -> runId(env) }
        assertEquals("A stopped or failed child must not poison later commands", 3, ids.distinct().size)
        val shell = Job()
        try {
            val interactive = runtime.openTerminal(shell)
            assertEquals(null, interactive.error)
            assertTrue(runId(interactive.environment.toList()) !in ids)
        } finally {
            shell.cancel()
        }
    }

    @Test fun installOverRepairsTheCodecWithoutReplacingThePythonHome() = runBlocking {
        val runtime = readyRuntime()
        val shell = Job()
        try {
            val launch = runtime.openTerminal(shell)
            assertEquals(null, launch.error)
            runId(launch.environment.toList())
            val path = "encodings/idna.py"
            val codec = File(home, "lib/python3.12/$path")
            val installed = codec.readText()
            assertTrue("Installed codec still has the old eager import", installed.contains("def nameprep(label):\n    import stringprep"))
            assertEquals("preserve", File(home, "lib/python3.12/site-packages/user.txt").readText())
        } finally {
            shell.cancel()
        }
    }

    private fun runId(env: List<String>): String {
        val id = env.singleOrNull { it.startsWith("RIVET_PYTHON_SESSION=") }?.substringAfter('=')
        assertNotNull("Python was not prepared", id)
        assertTrue(id!!.matches(Regex("[0-9a-f]{32}")))
        return id
    }

    private suspend fun readyRuntime(): RuntimeController {
        val base = RuntimeEnvironment.getApplication()
        val files = temp.newFolder("files")
        val native = temp.newFolder("native")
        File(native, "libpython3.so").createNewFile()
        home = File(files, "toolchain/python")
        File(home, "lib/python3.12").mkdirs()
        File(home, "lib/python3.12/os.py").createNewFile()
        File(home, "lib/python3.12/encodings").mkdirs()
        File(home, "lib/python3.12/encodings/idna.py").writeText("import stringprep")
        File(home, "lib/python3.12/site-packages").mkdirs()
        File(home, "lib/python3.12/site-packages/user.txt").writeText("preserve")
        File(home, "bin").mkdirs()
        File(home, "bin/pip").createNewFile()
        File(home, "SYMLINKS.manifest").createNewFile()
        File(home, PYTHON_MARKER).writeText(PYTHON_STDLIB_VERSION)
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
            override fun getApplicationInfo() = ApplicationInfo(base.applicationInfo).apply {
                nativeLibraryDir = native.path
            }
        }
        val tree = DocumentsContract.buildTreeDocumentUri("com.kaiser.rivet.python-field-test", "root")
        Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(ProviderInfo().apply {
            authority = tree.authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        })
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(tree, flags)
        val selection = WorkspaceSelection(context)
        selection.select(tree, flags or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        return RuntimeController(context, selection)
    }
}
