package com.kaiser.rivet.chess

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.kaiser.rivet.chat.StoredProviderRuntimeSource
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderHeader
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.storage.ProviderStore
import com.kaiser.rivet.storage.SecretStore
import java.io.File
import java.net.InetAddress
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.robolectric.RuntimeEnvironment

// Cancelling a request can put the other localhost address first on the next one-shot POST.
// Bind and advertise the same single address; never enable retries to reach a mock listener.
internal fun MockWebServer.startChessLoopback(): String {
    val host = "127.0.0.1"
    start(InetAddress.getByName(host), 0)
    return "http://$host:$port/"
}

internal class ChessFixture : AutoCloseable {
    private val app = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dataStore = PreferenceDataStoreFactory.create(scope = scope) {
        File(app.cacheDir, "chess-${UUID.randomUUID()}.preferences_pb")
    }
    val secrets = SecretStore(app, SecretKeySpec(ByteArray(32), "AES"))
    val store = ProviderStore(app, secrets, dataStore)
    val source = StoredProviderRuntimeSource(store, secrets)
    val server = MockWebServer()
    val config = ProviderConfig("game", ProviderType.OpenAiCompatible, "Chess API", server.startChessLoopback(),
        "demo", headers = listOf(ProviderHeader("X-Account", "stored-header")))
    val api = ApiOpponent(source)

    suspend fun save(next: ProviderConfig = config) {
        store.save(next)
        check(secrets.saveApiKey(next.id, "fixture-key"))
    }

    suspend fun select(): Opponent = checkNotNull(api.choose(api.accounts().single(), "demo"))

    override fun close() {
        runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        server.shutdown()
    }
}

internal fun moveResponse(move: String = "e7e5", type: ProviderType = ProviderType.OpenAiCompatible): MockResponse {
    val events = when (type) {
        ProviderType.Gemini -> listOf(
            """{"candidates":[{"content":{"parts":[{"text":"$move"}]},"finishReason":"STOP"}]}"""
        )
        ProviderType.Anthropic -> listOf(
            """{"type":"message_start","message":{}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"$move"}}""",
            """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""",
            """{"type":"message_stop"}""",
        )
        else -> listOf("""{"choices":[{"delta":{"content":"$move"},"finish_reason":"stop"}]}""", "[DONE]")
    }
    return MockResponse().setHeader("Content-Type", "text/event-stream")
        .setBody(events.joinToString("") { "data: $it\n\n" })
}
