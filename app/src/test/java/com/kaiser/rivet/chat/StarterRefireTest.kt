package com.kaiser.rivet.chat

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.StarterBrief
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.starter.Starter
import com.kaiser.rivet.starter.StarterOption
import com.kaiser.rivet.starter.starterSha256
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class StarterRefireTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val models = mutableListOf<ChatViewModel>()

    private val projectGrantFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION

    @Before
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit().clear().commit()
        app.deleteDatabase("coding-sessions.db")
    }

    @After
    fun cleanup() = runBlocking {
        models.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
        models.map { it.runRegistry }.distinct().forEach { it.scope.coroutineContext[Job]?.cancelAndJoin() }
        models.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun restoredStarterBriefDoesNotStartOnOpen() = runBlocking {
        val tree = beginWorkspace("com.kaiser.rivet.starter-open")
        val store = CodingSessions(app)
        val starterId = requireNotNull(store.create(tree.toString(), STARTER_TITLE,
            StarterBrief.event(tree.toString(), STARTER_BRIEF)).id)
        val provider = HangingProvider()
        val viewModel = newViewModel(store, provider)
        val ready = await(viewModel) {
            it.ready && !it.projectLoading && it.currentSessionId == starterId
        }
        assertEquals(starterId, ready.currentSessionId)

        viewModel.openPendingStarter()

        val started = withTimeoutOrNull(1_500) { viewModel.uiState.first { it.streaming } }
        assertNull("restoring the starter session started a run", started)
        assertEquals("restoring the starter session sent a model request", 0, provider.calls.get())
    }

    @Test
    fun switchingToARestoredStarterBriefDoesNotStart() = runBlocking {
        val tree = beginWorkspace("com.kaiser.rivet.starter-switch")
        val store = CodingSessions(app)
        val normalId = requireNotNull(store.create(tree.toString()).id)
        val starterId = requireNotNull(store.create(tree.toString(), STARTER_TITLE,
            StarterBrief.event(tree.toString(), STARTER_BRIEF)).id)
        store.select(normalId)
        val provider = HangingProvider()
        val viewModel = newViewModel(store, provider)
        await(viewModel) { it.ready && !it.projectLoading && it.currentSessionId == normalId }

        viewModel.resumeSession(starterId)
        await(viewModel) { it.ready && !it.projectLoading && it.currentSessionId == starterId }

        viewModel.openPendingStarter()

        val started = withTimeoutOrNull(1_500) { viewModel.uiState.first { it.streaming } }
        assertNull("switching to the starter session started a run", started)
        assertEquals("switching to the starter session sent a model request", 0, provider.calls.get())
    }

    @Test
    fun aStoppedStarterInstallDoesNotFireAgainAfterRestore() = runBlocking {
        val tree = beginWorkspace("com.kaiser.rivet.starter-reinstall")
        val store = CodingSessions(app)
        val normalId = requireNotNull(store.create(tree.toString()).id)
        val provider = HangingProvider()
        val first = newViewModel(store, provider)
        await(first) { it.ready && !it.projectLoading && it.currentSessionId == normalId }

        var pickerReason: String? = null
        first.startStarter(starterOption()) { pickerReason = it }
        withTimeout(15_000) { provider.firstCall.await() }
        assertNull("starter asked for a folder: $pickerReason", pickerReason)
        assertEquals("the fresh install did not fire exactly once", 1, provider.calls.get())

        // Stop the run before the model can leave a visible turn, as a owner who
        // closes the app during the starter's first call would.
        first.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
        first.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()

        val secondProvider = HangingProvider()
        val second = newViewModel(store, secondProvider)
        val restored = await(second) { it.ready && !it.projectLoading }
        assertEquals(STARTER_TITLE, restored.currentSessionTitle)

        second.openPendingStarter()

        val started = withTimeoutOrNull(1_500) { second.uiState.first { it.streaming } }
        assertNull("restoring the stopped starter session started another run", started)
        assertEquals("restoring the stopped starter session sent a model request", 0, secondProvider.calls.get())
    }

    private fun newViewModel(store: CodingSessions, provider: ProviderClient): ChatViewModel =
        ChatViewModel(
            app,
            store,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "key") },
            { _, _ -> provider },
        ).also { models += it }

    private val config = ProviderConfig("test", ProviderType.OpenAi, "Test",
        "https://example.invalid/v1", "test-model")

    private suspend fun beginWorkspace(authority: String): Uri {
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "root")
        val info = ProviderInfo().apply {
            this.authority = authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }
        Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(info).get()
        WorkspaceSelection(app).select(tree, projectGrantFlags)
        return tree
    }

    private fun starterOption(): StarterOption {
        val archive = File.createTempFile("starter-refire", ".zip", app.cacheDir)
        ZipOutputStream(archive.outputStream()).use { zip ->
            for (name in listOf("README.md", "index.html")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write("starter".encodeToByteArray())
                zip.closeEntry()
            }
        }
        return StarterOption(
            Starter("refire", STARTER_TITLE, "A starter for the test.", "refire.zip",
                archive.length().toInt(), STARTER_BRIEF,
                sha256 = starterSha256(archive.readBytes())),
            archive,
        )
    }

    private suspend fun await(viewModel: ChatViewModel, predicate: (ChatUiState) -> Boolean): ChatUiState =
        withTimeout(15_000) { viewModel.uiState.first(predicate) }

    private class HangingProvider : ProviderClient {
        val calls = AtomicInteger()
        val firstCall = CompletableDeferred<Unit>()

        override suspend fun listModels(): List<ModelInfo> = emptyList()

        override suspend fun testConnection(): TestResult = TestResult(true, "ok")

        override suspend fun streamAgent(
            request: AgentRequest,
            onReasoning: (String) -> Unit,
            onDelta: (String) -> Unit,
        ): AgentResponse {
            calls.incrementAndGet()
            firstCall.complete(Unit)
            awaitCancellation()
        }
    }

    private companion object {
        const val STARTER_TITLE = "Find a billion-dollar idea"
        const val STARTER_BRIEF = "Interview the user about problems they see."
    }
}
