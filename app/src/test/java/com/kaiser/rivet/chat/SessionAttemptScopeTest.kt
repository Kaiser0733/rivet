package com.kaiser.rivet.chat

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.provider.*
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import java.net.InetAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class SessionAttemptScopeTest {
    @get:Rule val files = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val server = MockWebServer()
    private val store by lazy { CodingSessions(app) }
    private lateinit var clientConfig: ProviderConfig
    private lateinit var chat: ChatViewModel

    @Before fun setup() = runBlocking<Unit> {
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        markNetworkValidated()
        val url = server.url("/v1").newBuilder().host("127.0.0.1").build().toString()
        clientConfig = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Local fixture", url, "unlisted-orchid")
        Dispatchers.setMain(Dispatchers.Unconfined)
        app.deleteDatabase("coding-sessions.db")
        app.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit().clear().commit()
        AgentSessionStore(app).clear()
    }

    @After fun close() = runBlocking<Unit> {
        try {
            if (::chat.isInitialized) {
                chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
                chat.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            }
        } finally {
            Dispatchers.resetMain()
            server.shutdown()
        }
    }

    private fun markNetworkValidated() {
        val manager = checkNotNull(app.getSystemService(ConnectivityManager::class.java))
        val network = checkNotNull(manager.activeNetwork)
        val capabilities = ShadowNetworkCapabilities.newInstance().also {
            val shadowCaps = shadowOf(it)
            shadowCaps.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowCaps.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
        shadowOf(manager).setNetworkCapabilities(network, capabilities)
    }

    private suspend fun open(): String {
        chat = ChatViewModel(app, store, ProviderRuntimeSource {
            ProviderRuntimeResult.Ready(clientConfig, "fixture")
        }, ::providerClient)
        val old = withTimeout(10_000) { chat.uiState.first { it.ready && !it.projectLoading } }.currentSessionId
        chat.newSession()
        return withTimeout(10_000) { chat.uiState.first { it.currentSessionId != old } }.currentSessionId!!
    }

    private suspend fun send(): ChatUiState {
        val before = chat.uiState.value.acceptedMessageCount
        assertTrue(chat.send("Ping"))
        return withTimeout(15_000) { chat.uiState.first { !it.streaming && it.acceptedMessageCount > before } }
    }

    private fun reply() = MockResponse().setHeader("Content-Type", "text/event-stream")
        .setBody("""data: {"choices":[{"delta":{"content":"Hello"},"finish_reason":"stop"}],"usage":{"prompt_tokens":20,"completion_tokens":1,"prompt_tokens_details":{"cached_tokens":15}}}

data: [DONE]

""")

    @Test fun aDroppedPostAfterServerReceiptDoesNotAutoResendAndAllowsManualRetry() = runBlocking<Unit> {
        val id = open()
        store.rename(id, "Manual")
        server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(reply())
        val failed = send()
        assertNotNull("a POST already received by the server must not silently resend", failed.error)
        assertEquals(ChatErrorAction.RetryTurn, failed.errorAction)
        assertEquals(1, server.requestCount)
        assertTrue(chat.uiState.value.messages.none { it.text == "Hello" })
        assertEquals(1, store.load(id).messages.count { it.text == "Ping" })

        chat.retryFailedTurn()
        val recovered = withTimeout(15_000) {
            chat.uiState.first { !it.streaming && it.error == null && it.messages.lastOrNull()?.text == "Hello" }
        }
        assertNull(recovered.error)
        assertEquals(2, server.requestCount)
        assertEquals("Hello", recovered.messages.lastOrNull()?.text)
        assertEquals(1, store.load(id).messages.count { it.text == "Ping" })
    }

    @Test fun aRetryThatOutlivesItsErrorDoesNotResendTheLastUserTurn() = runBlocking<Unit> {
        val id = open()
        store.rename(id, "Manual")
        server.enqueue(MockResponse().setResponseCode(400)
            .setBody("{\"error\":{\"message\":\"bad request\"}}"))
        assertNotNull(send().error)
        chat.clearError()
        chat.retryFailedTurn()
        assertFalse(chat.uiState.value.streaming)
        assertEquals(1, server.requestCount)
    }

    @Test fun beforeConnectionIsNotAnAmbiguousDelivery() {
        for (reason in listOf("dns", "connect")) {
            val text = ProviderError.Network(reason).text()
            assertTrue(text, "not sent" in text)
            assertFalse(text, "charged" in text)
        }
        val timeout = ProviderError.Timeout().text()
        assertTrue(timeout, "may have received" in timeout && "charged" in timeout)
    }

    @Test fun rejectedChatPostIsNotAnUnsentTurn() = runBlocking<Unit> {
        val id = open()
        store.rename(id, "Manual")
        server.enqueue(MockResponse().setResponseCode(403))
        assertNotNull(send().error)
        assertEquals(1, server.requestCount)
        val counts = requireNotNull(store.cacheCoverage(id))
        assertEquals(server.requestCount.toLong(), counts.posts)
        assertEquals(1L, counts.rejected)
        assertEquals(0, counts.pendingCount)
        assertNull(counts.readInputPair)
    }

    @Test fun automaticTitleDoesNotPolluteConversationCoverage() = runBlocking<Unit> {
        val id = open()
        server.enqueue(reply())
        server.enqueue(reply())
        assertNull(send().error)
        withTimeout(10_000) { chat.uiState.first { it.currentSessionTitle == "Hello" } }
        val counts = requireNotNull(store.cacheCoverage(id))
        assertEquals(2, server.requestCount)
        assertEquals("only the conversation request belongs to conversation coverage", 1L, counts.posts)
        assertEquals(1L, counts.unsupported)
        assertEquals(0, counts.pendingCount)
        assertNull(counts.readInputPair)
        assertEquals(1, store.usage(id).titleRequests)
    }

    @Test fun workerVisionFallbackHasTwoAttemptsButOneLogicalResponse() = runBlocking<Unit> {
        val image = files.newFile("fixture.png")
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        try {
            image.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
        val attempts = mutableListOf<ProviderAttemptReceipt>()
        val client = providerClient(clientConfig, "fixture").tracking(
            ProviderAttemptScope(AttemptOwner.Worker) { _, _ -> AttemptSink { attempts += it } })
        assertTrue(client is OpenAiCompatibleClient)
        val request = AgentRequest(clientConfig.model,
            listOf(AgentMessage.user("Image").copy(userImagePath = image.path)), "",
            ReasoningLevel.Default, emptyList())
        server.enqueue(MockResponse().setResponseCode(400)
            .setBody("""{"error":{"message":"This model does not support image input"}}"""))
        server.enqueue(reply())
        val result = withTimeout(10_000) { client.streamAgent(request) {} }
        assertTrue(result.text.endsWith("Hello"))
        assertEquals(2, server.requestCount)
        assertEquals(listOf(400, 200), attempts.map { it.status })
        assertEquals(listOf(1, 1), attempts.map { it.posts })
        assertTrue((client as OpenAiCompatibleClient).visionSupport(clientConfig.model) is VisionSupport.Unsupported)
    }
}
