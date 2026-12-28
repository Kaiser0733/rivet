package com.kaiser.rivet.chat

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.provider.*
import com.kaiser.rivet.runtime.*
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TerminalTurnJiTTest {
    @Test fun chatStopEndsOnlyTheSelectedTurnAndMarksTheCommandStopped() = checkTurn(Stop.Chat)
    @Test fun processesStopEndsTheApprovedLongCommandWithoutReplay() = checkTurn(Stop.Processes)
    @Test fun stoppingAnApprovalInvalidatesItsLateAnswer() = checkTurn(Stop.Approval)

    private enum class Stop { Chat, Processes, Approval }

    private fun checkTurn(stop: Stop) = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication()
        val authority = "com.kaiser.rivet.command-stop"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "root")
        Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(ProviderInfo().apply {
            this.authority = authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        })
        WorkspaceSelection(app).select(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        val store = CodingSessions(app)
        val id = requireNotNull(store.create(tree.toString()).id)
        store.rename(id, "Terminal fixture")
        val calls = AtomicInteger()
        val config = ProviderConfig("test", ProviderType.OpenAi, "Test", "https://example.invalid/v1", "test-model")
        val provider = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "Fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                if (calls.incrementAndGet() != 1) return AgentResponse(text = "Stopped.")
                val args = if (stop == Stop.Chat) """{"command":"printf fixture"}"""
                    else """{"command":"printf fixture","timeout_ms":900000}"""
                return AgentResponse(toolCalls = listOf(AgentToolCall("one", "run_command", args)))
            }
        }
        Dispatchers.setMain(Dispatchers.Unconfined)
        val vm = ChatViewModel(app, store, ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "test") },
            { _, _ -> provider })
        try {
            val entered = CompletableDeferred<Long?>()
            val ended = CompletableDeferred<Unit>()
            val launches = AtomicInteger()
            // Replace only the Android JNI process; keep the real approval queue, mirror and registry.
            val runtime = ChatViewModel::class.java.getDeclaredField("runtimeController")
                .apply { isAccessible = true }.get(vm) as RuntimeController
            runtime.commandProcess = object : CommandProcess() {
                override suspend fun run(command: String, cwd: String, environment: Array<String>, timeoutMs: Long?,
                    onOutput: ((String, String) -> Unit)?, memoryCapBytes: Long?,
                    onChunk: ((Boolean, ByteArray, Int) -> Unit)?, onStarted: () -> Unit): CommandOutput {
                    launches.incrementAndGet()
                    onStarted()
                    entered.complete(timeoutMs)
                    try { awaitCancellation() } finally { ended.complete(Unit) }
                }
            }
            suspend fun waitFor(condition: (ChatUiState) -> Boolean) =
                withTimeout(15_000) { vm.uiState.first(condition) }
            waitFor { it.ready && !it.projectLoading && it.projectIdentity == tree.toString() }
            assertTrue(vm.send("Check the project"))
            val approval = requireNotNull(waitFor { it.pendingApproval != null }.pendingApproval)
            val owner = requireNotNull(vm.runRegistry.activeRuns.value[id])
            val job = requireNotNull(owner.job)
            assertEquals(0, launches.get())
            if (stop == Stop.Approval) {
                vm.stopForApproval(approval.approvalToken)
                vm.approve(approval.approvalToken)
                withTimeout(15_000) { job.join() }
                assertEquals(0, launches.get())
                assertEquals(1, calls.get())
                return@runBlocking
            }
            vm.approve(approval.approvalToken)
            val timeout = withTimeout(15_000) { entered.await() }
            val registry = vm.managedProcesses
            val process = registry.processes.value.single { it.status == ManagedProcessStatus.Running }
            assertFalse(registry.stop(process.id, "different-project"))
            if (stop == Stop.Chat) {
                vm.newSession()
                waitFor { it.ready && !it.projectLoading && it.currentSessionId != id }
                vm.stop()
                assertFalse(ended.isCompleted)
                vm.resumeSession(id)
                waitFor { it.currentSessionId == id && it.streaming }
                vm.stop()
                vm.stop()
            } else {
                assertTrue(registry.stop(process.id, tree.toString()))
                assertTrue("a repeated stop agrees with the Stopping row", registry.stop(process.id, tree.toString()))
            }
            val final = withTimeout(15_000) {
                ended.await()
                job.join()
                registry.processes.first { list -> list.any { it.id == process.id && it.finishedAtMillis != null } }
                    .single { it.id == process.id }
            }
            assertEquals(1, launches.get())
            assertEquals(ManagedProcessStatus.Stopped, final.status)
            assertEquals(if (stop == Stop.Chat) 120_000L else 900_000L, timeout)
        } finally {
            vm.stop()
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            vm.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }
}
