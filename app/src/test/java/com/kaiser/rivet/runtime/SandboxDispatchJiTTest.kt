package com.kaiser.rivet.runtime

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ProviderInfo
import android.os.Environment
import android.provider.DocumentsContract
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolExecutor
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.SafAgentWorkspace
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class SandboxDispatchJiTTest {
    @Test fun workspaceWithdrawalAtServiceHandoffPreventsBackgroundProcessLaunch() = runBlocking {
        val run = backgroundLaunch(revoke = true)
        assertTrue("The process must reach Android service admission", run.admitted)
        assertEquals("No shell reached the process sink after withdrawal", 0, run.spawned)
        assertEquals(ManagedProcessStatus.Stopped, run.status)
        assertTrue("The agent must see an explicit refusal: ${run.result}", run.result.error)
    }

    @Test fun liveWorkspaceStartsOneManagedBackgroundProcess() = runBlocking {
        val run = backgroundLaunch(revoke = false)
        assertTrue(run.admitted)
        assertEquals(1, run.spawned)
        assertEquals(ManagedProcessStatus.Completed, run.status)
        assertFalse(run.result.content, run.result.error)
    }

    private data class Launch(
        val admitted: Boolean,
        val spawned: Int,
        val status: ManagedProcessStatus,
        val result: AgentToolResult,
    )

    private suspend fun backgroundLaunch(revoke: Boolean): Launch {
        val base = RuntimeEnvironment.getApplication()
        val volume = Environment.getExternalStorageDirectory().apply { mkdirs() }
        val folder = Files.createTempDirectory(volume.toPath(), "shell-dispatch").toFile()
        val authority = "com.android.externalstorage.documents"
        val provider = Robolectric.buildContentProvider(LocalTreeForTermux::class.java).create(ProviderInfo().apply {
            this.authority = authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }).get()
        provider.root = folder
        val tree = DocumentsContract.buildTreeDocumentUri(authority, provider.id(folder))
        val registry = ManagedProcesses()
        val current = AtomicBoolean(true)
        val admitted = AtomicBoolean()
        val started = AtomicInteger()
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun startForegroundService(service: Intent): ComponentName? {
                admitted.set(true)
                if (revoke) current.set(false)
                registry.onForegroundServiceStarted(true)
                return service.component
            }
        }
        try {
            val selection = WorkspaceSelection(context)
            selection.select(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            val workspace = SafWorkspace(base.contentResolver, tree)
            val runtime = RuntimeController(context, selection, registry)
            runtime.commandProcess = object : CommandProcess() {
                override suspend fun run(
                    command: String, cwd: String, environment: Array<String>, timeoutMs: Long?,
                    onOutput: ((String, String) -> Unit)?, memoryCapBytes: Long?,
                    onChunk: ((Boolean, ByteArray, Int) -> Unit)?, onStarted: () -> Unit,
                ): CommandOutput {
                    started.incrementAndGet()
                    onStarted()
                    val text = "fixture ready"
                    val bytes = text.toByteArray()
                    onChunk?.invoke(false, bytes, bytes.size)
                    return CommandOutput(0, text, "", false, false, false)
                }
            }
            val executor = AgentToolExecutor(SafAgentWorkspace(workspace), spawnProcess = runtime::spawnProcess)
            var proposed = false
            val call = AgentToolCall("fixture", "spawn_process",
                """{"command":"true","ready_wait_ms":3000,"ready_pattern":"fixture ready"}""")
            val run = AgentLoop(
                requestModel = { _, _, _ ->
                    if (proposed) AgentResponse(text = "Done")
                    else AgentResponse(toolCalls = listOf(call)).also { proposed = true }
                },
                prepareTool = executor::prepare,
                requestApproval = { true },
                workspaceIsCurrent = current::get,
            ).run(listOf(AgentMessage.user("Run the fixture")), AgentToolExecutor.definitions)
            val status = withTimeout(5_000) {
                registry.processes.first { states ->
                    states.singleOrNull()?.status in listOf(ManagedProcessStatus.Stopped, ManagedProcessStatus.Completed)
                }.single().status
            }
            return Launch(admitted.get(), started.get(), status, run.messages.flatMap { it.toolResults }.single())
        } finally {
            folder.deleteRecursively()
        }
    }
}
