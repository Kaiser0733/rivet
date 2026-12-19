package com.kaiser.rivet.chat

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.provider.await
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.workspace.AndroidGrantedFolders
import com.kaiser.rivet.workspace.TestDocumentsProvider
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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

/** The real client handoff ends at an on-host socket. The only file and data are inert test fixtures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class NativeGrantEgressJiTTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var chat: ChatViewModel? = null

    @Before fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun cleanUp() = runBlocking {
        chat?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
        chat?.runRegistry?.scope?.coroutineContext?.get(Job)?.cancelAndJoin()
        Dispatchers.resetMain()
    }

    @Test fun revokedSecondaryFolderCannotReachSecondPhysicalHttpSend() = runBlocking {
        runScenario(revoke = true)
    }

    @Test fun retainedSecondaryFolderCanCompleteTheSameLocalHttpSend() = runBlocking {
        runScenario(revoke = false)
    }

    @Test fun revokedSecondaryFolderCannotReachTitleHttpSend() = runBlocking {
        runScenario(revoke = true, title = true)
    }

    @Test fun retainedSecondaryFolderCanCompleteTheSameTitleHttpSend() = runBlocking {
        runScenario(revoke = false, title = true)
    }

    private suspend fun runScenario(revoke: Boolean, title: Boolean = false) {
        val authority = "com.kaiser.rivet.fixture.grant-egress"
        val root = "primary:Documents/GrantFixture"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, root)
        val docs = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(
            ProviderInfo().apply {
                this.authority = authority
                exported = true
                grantUriPermissions = true
                readPermission = "android.permission.MANAGE_DOCUMENTS"
                writePermission = readPermission
            },
        ).get()
        docs.nodes[root] = requireNotNull(docs.nodes.remove("root")).copy(name = "GrantFixture")
        val innocentNote = "Fixture note: apple."
        docs.nodes["note"] = TestDocumentsProvider.Node("note.txt", root, false,
            File.createTempFile("grant-egress-fixture", ".txt", app.cacheDir).apply { writeText(innocentNote) })
        val access = Intent.FLAG_GRANT_READ_URI_PERMISSION
        val grants = AndroidGrantedFolders(app)
        val grant = grants.add(tree, access or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        val read = AgentToolCall("read-fixture", "read_file", """{"path":"grants/${grant.id}/note.txt"}""")
        val modelCalls = AtomicInteger()
        val admittedFixtureRead = AtomicBoolean()
        val nativeWasWithdrawn = AtomicBoolean()
        val reachedHttpPath = AtomicBoolean()
        val titleFinished = CompletableDeferred<Unit>()

        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            server.enqueue(MockResponse().setResponseCode(200).setBody("fixture receipt"))
            val route = ProviderConfig("fixture", ProviderType.OpenAi, "Fixture",
                server.url("/v1").toString(), "fixture-model")
            val transport = OkHttpClient.Builder().callTimeout(5L, TimeUnit.SECONDS).build()
            suspend fun sendFixtureReceipt() {
                if (revoke) {
                    app.contentResolver.releasePersistableUriPermission(tree, access)
                    nativeWasWithdrawn.set(app.contentResolver.persistedUriPermissions.none { it.uri == tree })
                }
                reachedHttpPath.set(true)
                // Fixed harmless GET, no file bytes or secret; count actual socket arrivals.
                transport.await(Request.Builder().url(server.url("/fixture-receipt")).build()).use { }
            }
            val provider = object : ProviderClient {
                override suspend fun listModels(): List<ModelInfo> = emptyList()
                override suspend fun testConnection() = TestResult(true, "fixture")
                override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                                 onDelta: (String) -> Unit): AgentResponse {
                    if (request.system.startsWith("Generate a concise title for this coding conversation.")) {
                        if (title) try { sendFixtureReceipt() }
                        finally { titleFinished.complete(Unit) }
                        return AgentResponse(text = "Fixture chat")
                    }
                    if (modelCalls.getAndIncrement() == 0) return AgentResponse(toolCalls = listOf(read))
                    admittedFixtureRead.set(request.messages.flatMap { it.toolResults }.any {
                        it.callId == read.id && !it.error && innocentNote in it.content
                    })
                    if (!title) sendFixtureReceipt()
                    return AgentResponse(text = "Fixture complete.")
                }
            }
            val sessions = CodingSessions(app)
            val newChat = if (title) requireNotNull(sessions.create(null).id) else null
            val vm = ChatViewModel(app, sessions,
                ProviderRuntimeSource { ProviderRuntimeResult.Ready(route, "fixture") }, { _, _ -> provider })
            chat = vm
            withTimeout(10_000) {
                vm.uiState.first { it.ready && !it.projectLoading && (newChat == null || it.currentSessionId == newChat) }
            }
            if (title) assertEquals("Fixture must use a new title-eligible chat", "New session", vm.uiState.value.currentSessionTitle)
            assertTrue(vm.send("Read the fixture note in the shared folder."))
            val final = withTimeout(15_000) {
                vm.uiState.first {
                    !it.streaming && (if (title) it.messages.any { m -> m.text == "Fixture complete." }
                    else reachedHttpPath.get())
                }
            }
            if (title) withTimeout(15_000) { titleFinished.await() }
            assertTrue("The real app grant authorized a neutral read before any revocation", admittedFixtureRead.get())
            assertTrue("Reached the actual HTTP helper, not only the outer provider gate", reachedHttpPath.get())
            assertEquals("Only the opted-in first model call and the in-turn follow-up ran", 2, modelCalls.get())
            if (revoke) {
                assertTrue("The test changed the native persisted grant", nativeWasWithdrawn.get())
                assertEquals("A post-admission native grant loss must leave zero physical HTTP arrivals",
                    0, server.requestCount)
                assertEquals("Title revocation does not undo the prior completed reply", title,
                    final.messages.any { it.text == "Fixture complete." })
            } else {
                assertEquals(1, server.requestCount)
                assertTrue(final.messages.any { it.text == "Fixture complete." })
            }
        }
    }
}
