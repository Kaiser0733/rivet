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
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.io.File
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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
class ShellUserFlowJiTTest {
    @Test fun ownerSwitchAndRouteChange() = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication()
        val authority = "com.kaiser.rivet.shellcross"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "root")
        val docs = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(ProviderInfo().apply {
            this.authority = authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        }).get()
        docs.nodes["sample"] = TestDocumentsProvider.Node("sample", "root", true,
            File.createTempFile("folder", ".test", app.cacheDir))
        WorkspaceSelection(app).select(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        val store = CodingSessions(app)
        val other = requireNotNull(store.create(tree.toString()).id)
        store.rename(other, "Separate")
        val id = requireNotNull(store.create(tree.toString()).id)
        store.rename(id, "Owner")
        var config = ProviderConfig("test", ProviderType.OpenAi, "Test", "https://example.invalid/v1", "test-model")
        var turn = 0
        var next = ""
        var calls = 0
        val provider = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "Fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                calls++
                if (next.isEmpty()) return AgentResponse(text = "Done $turn")
                val args = buildJsonObject { put("command", next) }
                next = ""
                return AgentResponse(toolCalls = listOf(AgentToolCall("turn-$turn", "run_command", args.toString())))
            }
        }
        Dispatchers.setMain(Dispatchers.Unconfined)
        val vm = ChatViewModel(app, store, ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "test") },
            { _, _ -> provider })
        try {
            val runtime = ChatViewModel::class.java.getDeclaredField("runtimeController")
                .apply { isAccessible = true }.get(vm) as RuntimeController
            val results = mutableListOf<Pair<String, String?>>()
            runtime.commandProcess = object : CommandProcess() {
                override suspend fun run(command: String, cwd: String, environment: Array<String>, timeoutMs: Long?,
                    onOutput: ((String, String) -> Unit)?, memoryCapBytes: Long?,
                    onChunk: ((Boolean, ByteArray, Int) -> Unit)?, onStarted: () -> Unit): CommandOutput {
                    onStarted()
                    // Intercept only the process boundary. Each real host shell owns its own output descriptor.
                    val channel = currentCoroutineContext().fold(null as OutputStream?) { old, e -> e as? OutputStream ?: old }
                    val side = File.createTempFile("parent", ".state")
                    val child = ProcessBuilder("/bin/sh", "-c", "exec 9>\"$1\"; shift\n$command", "rivet", side.path)
                        .directory(File(cwd)).apply {
                        environment().clear()
                        environment().put("PATH", "/bin:/usr/bin")
                        for (v in environment) if (v.startsWith("COLOR=")) environment().put("COLOR", v.substringAfter('='))
                    }.start()
                    try {
                        assertTrue(child.waitFor(5, TimeUnit.SECONDS))
                        channel?.write(side.readBytes())
                        val out = child.inputStream.bufferedReader().readText()
                        val err = child.errorStream.bufferedReader().readText()
                        results += (File(cwd).name to environment.find { it.startsWith("COLOR=") })
                        return CommandOutput(child.exitValue(), out, err, false, false, false)
                    } finally {
                        child.destroyForcibly()
                        side.delete()
                    }
                }
            }
            suspend fun waitFor(condition: (ChatUiState) -> Boolean) =
                withTimeout(15_000) { vm.uiState.first(condition) }
            suspend fun run(command: String, folder: Boolean) {
                next = command
                turn++
                assertTrue(vm.send("Check part $turn"))
                val state = waitFor { it.pendingApproval != null || it.error != null }
                val approval = requireNotNull(state.pendingApproval) { state.error ?: "no approval" }
                val detail = approval.detail
                assertEquals(folder, detail.contains("In folder: sample"))
                assertEquals(folder, detail.contains("Saved variables: COLOR"))
                assertFalse(detail.contains("COLOR=green") && folder)
                vm.approve(approval.approvalToken)
                val done = waitFor { !it.streaming && (it.error != null || it.messages.any { row -> row.text == "Done $turn" }) }
                assertEquals(null, done.error)
                assertEquals(turn, results.size)
                assertEquals(folder, results.last().first == "sample")
                assertEquals(if (folder) "COLOR=green" else null, results.last().second)
            }
            suspend fun select(session: String) {
                vm.resumeSession(session)
                waitFor { it.ready && !it.projectLoading && it.currentSessionId == session }
            }
            waitFor { it.ready && !it.projectLoading && it.projectIdentity == tree.toString() }
            if (vm.uiState.value.currentSessionId != id) select(id)
            // Ordinary calls are independent. Even the next approval starts fresh.
            run("cd sample && export COLOR=green", false)
            run("pwd", false)
            run("rivet-session", false)
            run("cd sample && export COLOR=green", false)
            run("pwd", true)
            select(other)
            run("pwd", false)
            select(id)
            run("printf ready", true)
            config = config.copy(model = "second-model")
            vm.setSessionModel(id, SessionModelSelection(config.id, config.model))
            run("printf fresh", false)
            assertEquals(8, turn)
            assertEquals("One tool and one completion per request", 2 * turn, calls)
        } finally {
            vm.stop()
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            vm.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }
}
