package com.kaiser.rivet.chat

import android.app.Application
import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.MemoryFormat
import com.kaiser.rivet.agent.ProjectStateFiles
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.OpenAiCompatibleClient
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SubagentPoolStore
import com.kaiser.rivet.subagent.SubagentPoolState
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class MemoryWireIdentityTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
    private val calls = CopyOnWriteArrayList<AgentRequest>()
    private var owner: ChatViewModel? = null

    @Before fun setup() = runBlocking<Unit> {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        wipeAppState()
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        SubagentPoolStore(app).save(SubagentPoolState())
    }

    private fun wipeAppState() {
        val root = app.dataDir ?: app.filesDir.parentFile ?: return
        File(root, "shared_prefs").listFiles()?.forEach { file ->
            if (file.name.endsWith(".xml")) {
                app.getSharedPreferences(file.name.removeSuffix(".xml"), 0).edit().clear().commit()
            }
        }
        listOf("shared_prefs", "databases", "files", "cache", "no_backup").forEach { name ->
            File(root, name).listFiles()?.forEach { it.deleteRecursively() }
        }
    }

    @After fun tearDown() = runBlocking<Unit> {
        try {
            owner?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
            owner?.runRegistry?.scope?.coroutineContext?.get(Job)?.cancelAndJoin()
        } finally { Dispatchers.resetMain() }
    }

    private fun folder(): android.net.Uri {
        val authority = "com.kaiser.rivet.memwire"
        val info = ProviderInfo().apply {
            this.authority = authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }
        Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(info)
        return DocumentsContract.buildTreeDocumentUri(authority, "root")
    }

    private suspend fun ChatViewModel.waitFor(predicate: (ChatUiState) -> Boolean): ChatUiState =
        withTimeoutOrNull(30_000) { uiState.first(predicate) } ?: error("Chat did not settle: ${uiState.value}")

    private fun viewModel(): ChatViewModel {
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "fixture-model")
        val vm = ChatViewModel(app, CodingSessions(app),
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "local-fixture") },
            { _, _ ->
                object : ProviderClient {
                    override suspend fun listModels(): List<ModelInfo> = emptyList()
                    override suspend fun testConnection() = TestResult(true, "fixture")
                    override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                                     onDelta: (String) -> Unit): AgentResponse {
                        if (request.tools.isNotEmpty()) calls += request
                        return AgentResponse(text = "Fixture reply.")
                    }
                }
            })
        return vm.also { owner = it }
    }

    private suspend fun wireBody(request: AgentRequest): String = MockWebServer().use { server ->
        server.start()
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            """data: {"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}""" +
                "\n\ndata: [DONE]\n\n"))
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            server.url("/v1").toString(), request.model)
        assertEquals("ok", OpenAiCompatibleClient(config, "fixture").streamAgent(request) {}.text)
        requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)).body.readUtf8()
    }

    @Test fun aMemoryInjectedTurnUsesTheSameWireBytesAsParent() = runBlocking {
        val tree = folder()
        WorkspaceSelection(app).select(tree, flags)
        val session = checkNotNull(CodingSessions(app).create(workspaceId = tree.toString()).id)
        ProjectStateFiles(WorkspaceSelection(app).openTree(tree))
            .saveMemory(MemoryFormat.render(listOf("Remember the cherry tree.", "Prefer small patches.")))
        val vm = viewModel()
        val ready = vm.waitFor { it.ready && !it.projectLoading && it.currentSessionId == session &&
            it.projectIdentity == tree.toString() && it.memoryLines.size == 2 }
        assertNull(ready.error)
        assertTrue(vm.send("Say hello and stop."))
        val done = vm.waitFor { !it.streaming && (it.error != null || it.messages.any { row -> row.text == "Fixture reply." }) }
        assertNull(done.error)
        val request = calls.single()
        val body = wireBody(request)
        val stable = body
            .replace(Regex("as of \\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z"), "as of <clock>")
            .replace(Regex("Current time: \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2} [^\"\\n]+\\."), "Current time: <clock>.")
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(stable.toByteArray()).joinToString("") { "%02x".format(it) }
        println("Memory wire identity: ${body.toByteArray().size} bytes stable=${stable.toByteArray().size} " +
            "sha256=$digest")
        assertEquals("bb1d4825358aba803b9be5c3317fb11b15ea3b22496a371decb78113a8b2df7e", digest)
    }
}
