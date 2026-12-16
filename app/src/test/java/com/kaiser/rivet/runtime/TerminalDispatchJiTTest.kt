package com.kaiser.rivet.runtime

import android.app.Activity
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.workspace.SafWorkspace
import java.nio.file.Files
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
@OptIn(ExperimentalCoroutinesApi::class)
class TerminalDispatchJiTTest {
    @After fun restoreMain() = Dispatchers.resetMain()

    @Test fun termuxNeverSendsAfterAuthorityIsLostInMainThreadHandoff() = runTest {
        val run = termuxHandoff(revoke = true)
        assertTrue("The normal Termux main-thread handoff must be reached", run.queued)
        assertTrue("The native approval must already have been accepted", run.approved)
        assertEquals("A withdrawn grant must not enter the Android dispatch sink", 0, run.sent)
        assertTrue("The agent must see an explicit refusal: ${run.result}", run.result.error)
    }

    @Test fun termuxStillSendsExactlyOnceWhenTheAuthorityStaysCurrent() = runTest {
        val run = termuxHandoff(revoke = false)
        assertTrue(run.queued)
        assertTrue(run.approved)
        assertEquals(1, run.sent)
        assertFalse(run.result.content, run.result.error)
        assertTrue(run.result.content.contains("\"exit_code\":0"))
    }

    @Test fun aSecondaryFolderGrantIsRecheckedAtTheAndroidDispatch() = runBlocking {
        val run = termuxHandoff(revoke = false, withdrawFolder = true)
        assertTrue(run.queued)
        assertTrue(run.approved)
        assertEquals("The chat still owns its run, but the destination grant was withdrawn", 0, run.sent)
        assertTrue(run.result.content, run.result.content.contains("grant_revoked"))
    }

    private data class Handoff(val queued: Boolean, val approved: Boolean, val sent: Int, val result: AgentToolResult)

    @Suppress("DEPRECATION")
    private suspend fun termuxHandoff(revoke: Boolean, withdrawFolder: Boolean = false): Handoff {
        var current = true
        var queued = false
        var approved = false
        var sent = 0
        val base = RuntimeEnvironment.getApplication()
        shadowOf(base.packageManager).installPackage(PackageInfo().apply {
            packageName = TermuxCommand.PACKAGE
            applicationInfo = ApplicationInfo().apply { packageName = TermuxCommand.PACKAGE }
        })
        val volume = Environment.getExternalStorageDirectory()
        val folder = if (withdrawFolder) Files.createTempDirectory(
            volume.apply { mkdirs() }.toPath(), "termux-grant").toFile() else null
        val grant = folder?.let {
            val authority = "com.android.externalstorage.documents"
            val provider = Robolectric.buildContentProvider(LocalTreeForTermux::class.java).create(ProviderInfo().apply {
                this.authority = authority
                exported = true
                grantUriPermissions = true
                readPermission = "android.permission.MANAGE_DOCUMENTS"
                writePermission = "android.permission.MANAGE_DOCUMENTS"
            }).get()
            provider.root = it
            val tree = DocumentsContract.buildTreeDocumentUri(authority, provider.id(it))
            base.contentResolver.takePersistableUriPermission(tree,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            SafWorkspace(base.contentResolver, tree)
        }
        Dispatchers.setMain(object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (!queued && grant != null) {
                    base.contentResolver.releasePersistableUriPermission(grant.tree, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
                queued = true
                if (revoke) current = false
                block.run()
            }
        })
        val bridge = TermuxBridge(object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun startForegroundService(service: Intent): ComponentName? {
                sent++
                val callback = requireNotNull(service.getParcelableExtra<PendingIntent>(
                    "com.termux.RUN_COMMAND_PENDING_INTENT"))
                val result = Bundle().apply {
                    putInt("err", Activity.RESULT_OK)
                    putInt("exitCode", 0)
                    putString("stdout", "")
                    putString("stderr", "")
                }
                TermuxResultReceiver().onReceive(this, Intent(shadowOf(callback).savedIntent).putExtra("result", result))
                return service.component
            }
        })
        var proposed = false
        val cwd = if (grant == null) "/fixture" else "grants/fixture"
        val call = AgentToolCall("fixture", "termux_command", """{"command":"true","cwd":"$cwd","timeout_ms":2500}""")
        val run = AgentLoop(
            requestModel = { _, _, _ ->
                if (proposed) AgentResponse(text = "Done")
                else AgentResponse(toolCalls = listOf(call)).also { proposed = true }
            },
            prepareTool = { request -> bridge.prepare(request, null) { requireNotNull(grant) } },
            requestApproval = { approved = true; true },
            workspaceIsCurrent = { current },
        )
        val result = try { run.run(listOf(AgentMessage.user("Run the fixture check")), listOf(TermuxBridge.definition)) }
        finally { folder?.deleteRecursively() }
        return Handoff(queued, approved, sent, result.messages.flatMap { it.toolResults }.single())
    }
}
