package com.kaiser.rivet.runtime

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import com.kaiser.rivet.agent.ActionDispatch
import com.kaiser.rivet.agent.ActionNoLongerAuthorized
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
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
class BuiltinTerminalJiTTest {
    private val tree = DocumentsContract.buildTreeDocumentUri("com.kaiser.rivet.builtintest", "root")
    private val processes = ManagedProcesses()
    private lateinit var runtime: RuntimeController
    private var failure: String? = null
    private val budgets = mutableListOf<Long?>()
    private val started = CompletableDeferred<Unit>()
    private val stopped = CompletableDeferred<Unit>()

    @Before fun setup() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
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
        runtime = RuntimeController(app, selection, processes)
        runtime.commandProcess = object : CommandProcess() {
            override suspend fun run(
                command: String, cwd: String, environment: Array<String>, timeoutMs: Long?,
                onOutput: ((String, String) -> Unit)?, memoryCapBytes: Long?,
                onChunk: ((Boolean, ByteArray, Int) -> Unit)?, onStarted: () -> Unit,
            ): CommandOutput {
                budgets += timeoutMs
                onStarted()
                if (command == "wait") {
                    started.complete(Unit)
                    try { awaitCancellation() } finally { stopped.complete(Unit) }
                }
                failure?.let {
                    return CommandOutput(1, it.substringBefore('\n', ""), it.substringAfter('\n'), false, false, false)
                }
                return CommandOutput(0, "ok", "", false, false, false)
            }
        }
    }

    @Test fun pipDistinguishesBadTagsFromIndexOrCertificateFailuresWithoutRetry() = runBlocking {
        val command = "python3 -m pip install fixture"
        failure = "ERROR: fixture.whl is not a supported wheel on this platform."
        assertTrue("Android ABI" in runtime.runCommand(command, "", 600000).toolchainWarning.orEmpty())
        failure = "CERTIFICATE_VERIFY_FAILED\nERROR: No matching distribution found for fixture"
        assertTrue("certificate" in runtime.runCommand(command, "", 600000).toolchainWarning.orEmpty())
        failure = "Could not fetch URL\nERROR: No matching distribution found for fixture"
        assertTrue("unknown" in runtime.runCommand(command, "", 600000).toolchainWarning.orEmpty())
        assertEquals(null, runtime.runCommand("cat logfile", "", 600000).toolchainWarning)
        assertEquals(4, budgets.size)
    }

    @Test fun longBudgetReachesTheForegroundSinkOnce() = runBlocking {
        for (millis in listOf(600000L, 1800000L, 3600000L)) {
            assertEquals("ok", runtime.runCommand("check", "", millis).stdout)
        }
        assertEquals(listOf(600000L, 1800000L, 1800000L), budgets)
    }

    @Test fun stopIsOwnedByItsTurnAndDoesNotReplayOrPoisonTheNextTurn() = runBlocking {
        val owner = TurnRunContext("one", tree.toString())
        val work = async(owner) { runtime.runCommand("wait", "", 1800000) }
        try {
            withTimeout(5000) { started.await() }
            TurnRunContext("other", tree.toString()).stopProcesses()
            assertTrue(work.isActive)
            owner.stopProcesses()
            assertTrue("owner Stop missed the detached command", withTimeoutOrNull(2000) { stopped.await() } != null)
            withTimeout(5000) { work.join() }
            assertEquals(ManagedProcessStatus.Stopped, processes.processes.value.single().status)
        } finally {
            work.cancelAndJoin()
        }
        assertEquals("ok", runtime.runCommand("check", "", 1000).stdout)
        assertEquals(listOf(1800000L, 1000L), budgets)
    }

    @Test fun stoppedAndRevokedTurnsAreRefusedBeforeLaunch() = runBlocking {
        val stoppedOwner = TurnRunContext("first", tree.toString()).also { it.stopProcesses() }
        val first = async(stoppedOwner) { runtime.runCommand("check", "", 600000) }
        first.join()
        val refusal = runCatching {
            withContext(ActionDispatch { "action_revoked" }) { runtime.runCommand("check", "", 600000) }
        }.exceptionOrNull()
        assertTrue(refusal is ActionNoLongerAuthorized)
        assertTrue("effect ran after Stop: $budgets", budgets.isEmpty())
    }
}
