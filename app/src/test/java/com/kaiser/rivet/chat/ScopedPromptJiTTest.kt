package com.kaiser.rivet.chat

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Existing native app entry points and inert local receipts; no real provider or unsafe operation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ScopedPromptJiTTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val models = mutableListOf<ChatViewModel>()
    private val config = ProviderConfig("same-config", ProviderType.OpenAiCompatible, "Fixture",
        "https://first.example.invalid/v1", "same-fixture-model")

    @Before fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun tearDown() = runBlocking {
        for (model in models) {
            model.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            model.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
        }
        Dispatchers.resetMain()
    }

    @Test fun chatOnlyAttachmentCannotOpenBoundProjectOrResendItsPastOutput() = runBlocking {
        val marker = "Previous project-only output: cedar-box."
        val authority = "com.kaiser.rivet.prompt-jit"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "root")
        val docs = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(
            ProviderInfo().apply {
                this.authority = authority
                exported = true
                grantUriPermissions = true
                readPermission = "android.permission.MANAGE_DOCUMENTS"
                writePermission = readPermission
            },
        ).get()
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        val sessions = CodingSessions(app)
        val id = requireNotNull(sessions.create(tree.toString()).id)
        WorkspaceSelection(app).select(tree, flags)
        val fixtureHistory = listOf(AgentMessage.user("Inspect the project"), AgentMessage.assistant(marker))
        sessions.save(fixtureHistory, false, id)
        docs.nodes["note"] = TestDocumentsProvider.Node("note.txt", "root", false,
            File.createTempFile("attachment-fixture", ".txt", app.cacheDir).apply { writeText("A shared fixture") })
        val observed = CopyOnWriteArrayList<AgentRequest>()
        val fake = fixture { request ->
            observed += request
            if (observed.size == 1) {
                AgentResponse(toolCalls = listOf(AgentToolCall("fixture-list", "list_directory", """{"path":""}""")))
            } else AgentResponse(text = "Fixture complete.")
        }
        val chat = open(sessions, ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "fixture") }) { fake }
        await(chat) { it.ready && !it.projectLoading && it.projectIdentity == tree.toString() }
        chat.stageComposerAttachments(id, listOf(DocumentsContract.buildDocumentUri(authority, "note")), false, null)
        withTimeout(8_000) { chat.composerAttachments.first { it[id]?.singleOrNull()?.preparing == false } }
        assertTrue(chat.send("Answer from the attachment only.", useProjectForAttachments = false))
        val done = await(chat) { !it.streaming && it.messages.any { message -> message.text == "Fixture complete." } }
        assertTrue("Original visible chat stays intact", done.messages.any { it.text == marker })
        assertFalse("Prior project replies must not leave in the attachment request",
            observed.first().messages.any { marker in it.text })
        assertFalse("No ambient project tool is exposed",
            observed.first().tools.any { it.name == "list_directory" || it.name == "search_files" })
        assertTrue("Only the chosen inbox attachment uses read_file",
            observed.first().tools.any { it.name == "read_file" })
    }

    @Test fun queuedTurnDoesNotSendAfterItsSavedRouteChanges() = runBlocking {
        val sessions = CodingSessions(app)
        val id = requireNotNull(sessions.load().id)
        val firstSent = CompletableDeferred<Unit>()
        val allowFirst = CompletableDeferred<Unit>()
        val sendRoutes = CopyOnWriteArrayList<String>()
        val current = java.util.concurrent.atomic.AtomicReference(config)
        val providers = object : ProviderRuntimeSource {
            override suspend fun load() = ProviderRuntimeResult.Ready(current.get(), "fixture")
            override suspend fun restoreModel(selection: SessionModelSelection?) =
                SessionModelSelection(config.id, config.model)
        }
        val chat = open(sessions, providers) { route ->
            fixture { request ->
                if (request.messages.any { it.text == "Queued page." }) {
                    sendRoutes += route.baseUrl
                    AgentResponse(text = "Second received.")
                } else {
                    firstSent.complete(Unit)
                    allowFirst.await()
                    AgentResponse(text = "First received.")
                }
            }
        }
        await(chat) { it.ready && !it.projectLoading }
        assertTrue(chat.send("First page."))
        try {
            withTimeout(8_000) { firstSent.await() }
            assertTrue(chat.send("Queued page."))
            withTimeout(8_000) {
                while (sessions.composerInboxCount(id) != 1) kotlinx.coroutines.delay(25)
            }
            current.set(config.copy(baseUrl = "https://replacement.example.invalid/v1"))
        } finally {
            allowFirst.complete(Unit)
        }
        val result = await(chat) { state ->
            !state.streaming && (state.error != null || state.messages.any { it.text == "Second received." })
        }
        assertEquals("Nothing from the queued draft reaches the replacement provider", emptyList<String>(), sendRoutes)
        assertTrue(result.error.orEmpty().contains("Nothing was sent"))
    }

    private fun open(sessions: CodingSessions, source: ProviderRuntimeSource,
                     factory: (ProviderConfig) -> ProviderClient): ChatViewModel =
        ChatViewModel(app, sessions, source, { route, _ -> factory(route) }).also(models::add)

    private fun fixture(reply: suspend (AgentRequest) -> AgentResponse): ProviderClient =
        object : ProviderClient {
            override suspend fun listModels(): List<ModelInfo> = emptyList()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse = reply(request)
        }

    private suspend fun await(chat: ChatViewModel, condition: (ChatUiState) -> Boolean) =
        withTimeout(12_000) { chat.uiState.first(condition) }
}
