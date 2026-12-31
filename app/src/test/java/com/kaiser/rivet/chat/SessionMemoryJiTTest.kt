package com.kaiser.rivet.chat

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelContextLimit
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A media message in a bound project chat must not turn the session into a generic no-tools chat. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SessionMemoryJiTTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val models = mutableListOf<ChatViewModel>()
    private val base = "https://example.invalid/v1"
    private val config = ProviderConfig(
        "session-memory-route", ProviderType.OpenAiCompatible, "Fixture", base, "fixture-vision-model",
        modelContextLimit = ModelContextLimit("fixture-vision-model", base, 32_000, supportsVision = true),
    )

    @Before fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After fun tearDown() = runBlocking {
        for (model in models) {
            model.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            model.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
        }
        Dispatchers.resetMain()
    }

    @Test fun imageContinuationInBoundProjectKeepsHistoryProjectAndToolsByDefault() = runBlocking {
        val authority = "com.kaiser.rivet.session-memory"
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
        val marker = "Built the anime leg in this project."
        sessions.save(listOf(AgentMessage.user("Build the anime leg."), AgentMessage.assistant(marker)), false, id)
        val image = File.createTempFile("legs", ".png", app.cacheDir).apply {
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00))
        }
        docs.nodes["legs"] = TestDocumentsProvider.Node("legs.png", "root", false, image)
        val observed = CopyOnWriteArrayList<AgentRequest>()
        val provider = object : ProviderClient {
            override suspend fun listModels(): List<ModelInfo> = emptyList()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                if (request.system.startsWith("Generate a concise title")) return AgentResponse("Leg session")
                observed += request
                return AgentResponse(text = "Continued the leg.")
            }
        }
        val chat = ChatViewModel(app, sessions, ProviderRuntimeSource {
            ProviderRuntimeResult.Ready(config, "fixture")
        }, { _, _ -> provider }).also(models::add)
        await(chat) { it.ready && !it.projectLoading && it.projectIdentity == tree.toString() }
        chat.stageComposerAttachments(id, listOf(DocumentsContract.buildDocumentUri(authority, "legs")), false, null)
        val staged = withTimeout(8_000) {
            chat.composerAttachments.first { drafts -> drafts[id]?.singleOrNull()?.preparing == false }
                .getValue(id).single()
        }
        assertTrue("Expected an image attachment", staged.image)
        assertTrue(chat.send("Make the attached model move like this."))
        val done = await(chat) { !it.streaming && it.error == null && it.messages.any { m -> m.text == "Continued the leg." } }
        assertTrue("Expected a model request", observed.isNotEmpty())
        val request = observed.single()
        assertTrue("Prior session history must stay on the wire", request.messages.any { marker in it.text })
        assertFalse("Bound project turn must not claim no project", request.system.contains("No project is bound."))
        assertTrue("Project tools must stay available", request.tools.any { it.name == "list_directory" })
        assertTrue("Bound project session keeps its project tools", request.tools.any { it.name == "search_files" })
    }

    private suspend fun await(chat: ChatViewModel, condition: (ChatUiState) -> Boolean) =
        withTimeout(12_000) { chat.uiState.first(condition) }
}
