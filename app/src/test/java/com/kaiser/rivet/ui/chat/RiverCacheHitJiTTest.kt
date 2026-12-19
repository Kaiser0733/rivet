package com.kaiser.rivet.ui.chat

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.http
import com.kaiser.rivet.provider.providerClient
import com.kaiser.rivet.storage.PromptPreset
import com.kaiser.rivet.storage.PromptPresetStore
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.ui.provider.ProvidersViewModel
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.TimeUnit
import javax.crypto.spec.SecretKeySpec
import javax.net.SocketFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h780dp")
class RiverCacheHitJiTTest {
    @get:Rule val compose = createComposeRule()
    private val river = ProviderConfig("river", ProviderType.OpenAiCompatible, "River",
        "https://api.river.ai/v1", "deepseek-ai/DeepSeek-V4.1-Flash")

    @Test fun completedRiverUsageReachesThePersistedChatBarAndMissingUsageHidesIt() {
        MockWebServer().use { host ->
            val loopback = InetAddress.getByName("127.0.0.1")
            val certificate = HeldCertificate.Builder().addSubjectAlternativeName("api.river.ai").build()
            val origin = HandshakeCertificates.Builder().heldCertificate(certificate).build()
            val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
            host.useHttps(origin.sslSocketFactory(), false)
            host.start(loopback, 0)
            // Keep the request origin intact: an HTTP redirect must not earn a River receipt.
            val sockets = object : SocketFactory() {
                override fun createSocket(): Socket = object : Socket() {
                    override fun connect(endpoint: SocketAddress, timeout: Int) {
                        check(endpoint == InetSocketAddress(loopback, 443))
                        super.connect(InetSocketAddress(loopback, host.port), timeout)
                    }
                }
                override fun createSocket(hostname: String, port: Int): Socket = error("Unexpected socket")
                override fun createSocket(address: InetAddress, port: Int): Socket = error("Unexpected socket")
                override fun createSocket(hostname: String, port: Int, local: InetAddress, localPort: Int): Socket =
                    error("Unexpected socket")
                override fun createSocket(address: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket =
                    error("Unexpected socket")
            }
            val dns = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    check(hostname == "api.river.ai")
                    return listOf(loopback)
                }
            }
            val fixture = http.newBuilder().proxy(Proxy.NO_PROXY).dns(dns)
                .socketFactory(sockets).sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
            val fields = listOf("dns", "proxy", "socketFactory", "sslSocketFactoryOrNull", "x509TrustManager",
                "certificatePinner", "certificateChainCleaner").map {
                OkHttpClient::class.java.getDeclaredField(it).apply { isAccessible = true }
            }
            val originals = fields.associateWith { it.get(http) }
            fields.forEach { it.set(http, it.get(fixture)) }
            val app = RuntimeEnvironment.getApplication()
            Dispatchers.setMain(Dispatchers.Unconfined)
            val store = CodingSessions(app)
            val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
            val chat = ChatViewModel(app, store, ProviderRuntimeSource {
                ProviderRuntimeResult.Ready(river, "fixture")
            }, ::providerClient)
            try {
                val library = PromptPresetStore(app)
                val preset = PromptPreset.custom(null, "River fixture", "Batch related work and keep tool results short.")
                val id = runBlocking { withTimeout(10_000) {
                    library.save(preset, null)
                    chat.uiState.first { it.ready && !it.projectLoading }
                    val key = checkNotNull(store.create(null).id)
                    store.clearAutoTitle(key)
                    chat.resumeSession(key)
                    chat.uiState.first { it.currentSessionId == key && it.ready && !it.projectLoading }
                    assertNull(chat.selectPromptPreset(key, library.custom.first().single { it.id == preset.id }))
                    assertFalse(store.promptPresetSession(key).locked)
                    key
                } }
                compose.setContent { ChatScreen(chat, providers, {}, {}, {}) }
                fun send(index: Int, input: Int, cached: Int?) {
                    val details = cached?.let { ""","prompt_tokens_details":{"cached_tokens":$it}""" }.orEmpty()
                    host.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                        """data: {"choices":[{"delta":{"content":"Reply $index"},"finish_reason":"stop"}],"usage":null}""" +
                            "\n\ndata: {\"choices\":[],\"usage\":{\"prompt_tokens\":$input,\"completion_tokens\":4$details}}\n\ndata: [DONE]\n\n"
                    ))
                    runBlocking { withTimeout(10_000) {
                        assertTrue(chat.send("Send $index"))
                        chat.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "Reply $index" }
                    } }
                    val post = checkNotNull(host.takeRequest(5, TimeUnit.SECONDS))
                    assertEquals("/v1/chat/completions", post.path)
                    assertEquals("Bearer fixture", post.getHeader("Authorization"))
                    val payload = post.body.readUtf8()
                    assertTrue(payload.contains("\"include_usage\":true"))
                    assertTrue(payload.contains(preset.prefix))
                    assertEquals(preset, runBlocking { store.promptPresetSession(id).preset })
                    assertTrue(runBlocking { store.promptPresetSession(id).locked })
                    assertEquals(index, host.requestCount)
                }
                fun expect(text: String, showing: Boolean = true) {
                    compose.waitUntil(5000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() == showing }
                    if (showing) compose.onNodeWithText(text).assertIsDisplayed()
                }
                fun covered(read: Long, input: Long) {
                    val receipt = runBlocking { CodingSessions(app).cacheCoverage(id) }
                    assertEquals(receipt.toString(), read to input, receipt?.readInputPair)
                }
                expect("Cache 0%", false)
                send(1, 40, 0)
                covered(0, 40)
                expect("Cache 0%")
                send(2, 960, 960)
                covered(960, 1000)
                expect("Cache 96%")
                val progress = SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo,
                    ProgressBarRangeInfo(0.96f, 0f..1f))
                compose.onNode(progress).assertIsDisplayed()
                send(3, 200, null)
                assertNull(runBlocking { CodingSessions(app).cacheCoverage(id)?.readInputPair })
                expect("Cache 96%", false)
                expect("Cache 0%", false)
                compose.onNode(progress).assertDoesNotExist()
                assertEquals(3, host.requestCount)
            } finally {
                chat.viewModelScope.cancel()
                chat.runRegistry.scope.cancel()
                providers.viewModelScope.cancel()
                Dispatchers.resetMain()
                http.connectionPool.evictAll()
                originals.forEach { (field, value) -> field.set(http, value) }
            }
        }
    }
}
