package com.kaiser.rivet.chat

import android.content.Intent
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.provider.DocumentsContract
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.ContextBudget
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.http
import com.kaiser.rivet.provider.providerClient
import com.kaiser.rivet.provider.withManualContextWindow
import com.kaiser.rivet.provider.withManualVision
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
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

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class HugeContextCacheReuseTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val bodies = CopyOnWriteArrayList<String>()
    private val field = OkHttpClient::class.java.getDeclaredField("interceptors").apply { isAccessible = true }
    private val original = http.interceptors

    @Before fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        app.deleteDatabase("coding-sessions.db")
        val json = "application/json".toMediaType()
        val sse = "text/event-stream".toMediaType()
        var post = 0
        val fixture = Interceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            requireNotNull(request.body).writeTo(buffer)
            bodies += buffer.readUtf8()
            val current = ++post
            val response = when (current) {
                1 -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(429).message("Too Many Requests").header("Content-Type", "application/json")
                    .body("""{"error":{"message":"rate limited","type":"rate_limit_error","retry_after_ms":40}}"""
                        .toResponseBody(json)).build()
                2, 5 -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").header("Content-Type", "text/event-stream")
                    .body("data: {\"choices\":[{\"delta\":{\"content\":\"Half\"}}]}\n\n"
                        .toResponseBody(sse)).build()
                else -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").header("Content-Type", "text/event-stream")
                    .body(("data: {\"choices\":[{\"delta\":{\"content\":\"Recovered\"}}]}\n\n" +
                            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
                            "data: [DONE]\n\n").toResponseBody(sse)).build()
            }
            response
        }
        field.set(http, listOf(fixture))
    }

    @After fun tearDown() = runBlocking {
        field.set(http, original)
        Dispatchers.resetMain()
    }

    private class Wire(raw: String) {
        private val body = Json.parseToJsonElement(raw).jsonObject
        val items = body.getValue("messages").jsonArray.map { it.toString() }
        val settings = JsonObject(body - "messages").toString()

        fun prefixOf(next: Wire, label: String) {
            assertTrue("$label: envelope or tool drift", settings == next.settings)
            assertTrue("$label: missing continuation (${items.size} -> ${next.items.size})",
                next.items.size > items.size)
            items.indices.forEach { assertTrue("$label: prior item $it changed", items[it] == next.items[it]) }
        }
    }

    @Test fun hugeContextKeepsPrefixOnRateLimitRetryStreamDeathResumeContinueAndImageTurns() = runBlocking<Unit> {
        val authority = "com.kaiser.rivet.huge-cache"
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
        sessions.rename(id, "Huge cache fixture")
        WorkspaceSelection(app).select(tree, flags)

        val history = buildList {
            repeat(17) { turn ->
                add(AgentMessage.user("Context block $turn. " + "alpha beta gamma delta ".repeat(2100)))
                add(AgentMessage.assistant("Noted block $turn. " + "epsilon zeta eta theta ".repeat(2100)))
            }
        }
        val historyTokens = ContextBudget.estimateHistoryTokens(history)
        println("HUGE_CONTEXT_FIXTURE historyTokens=$historyTokens")
        assertTrue("fixture must exercise a huge context: $historyTokens", historyTokens in 500_000..650_000)
        sessions.save(history, interrupted = false, expectedSessionId = id)

        val bitmap = Bitmap.createBitmap(48, 32, Bitmap.Config.ARGB_8888).apply {
            eraseColor(0xFF336699.toInt())
        }
        val image = File.createTempFile("legs", ".png", app.cacheDir)
        image.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        docs.nodes["legs"] = TestDocumentsProvider.Node("legs.png", "root", false, image)

        val config = ProviderConfig("huge", ProviderType.OpenAiCompatible, "Fixture",
            "https://api.river.ai/v1", "deepseek-v4.1-flash-1214-max")
            .withManualVision(true).withManualContextWindow(1_000_000)
        val client = providerClient(config, "fixture-only")
        val chat = ChatViewModel(app, sessions, ProviderRuntimeSource {
            ProviderRuntimeResult.Ready(config, "fixture-only")
        }, { _, _ -> client })
        try {
            await(chat) { it.ready && !it.projectLoading && it.currentSessionId == id }
            chat.stageComposerAttachments(id, listOf(DocumentsContract.buildDocumentUri(authority, "legs")),
                photo = false, temporary = null)
            val staged = withTimeout(8_000) {
                chat.composerAttachments.first { drafts -> drafts[id]?.singleOrNull()?.preparing == false }
                    .getValue(id).single()
            }
            assertTrue(staged.image)
            assertTrue(chat.send("Compare the model with this image."))
            await(chat) { !it.streaming && it.error != null }
            assertEquals("rate limit is retried once before the first reply", 2, bodies.size)

            val first = Wire(bodies[0])
            assertEquals("rate-limit retry must resend the exact same request bytes", bodies[0], bodies[1])
            assertTrue("image turn must carry the image", "data:image/jpeg;base64," in first.items.last())
            println("HUGE_CONTEXT_RATE_LIMIT identicalBytes=${bodies[0].length}")

            // Android may clear cacheDir at any time; the sent prefix must survive it.
            app.cacheDir.deleteRecursively()
            chat.retryFailedTurn()
            await(chat) { !it.streaming && it.error == null && it.messages.lastOrNull()?.text == "Recovered" }
            assertEquals(3, bodies.size)
            val second = Wire(bodies[1])
            val resumed = Wire(bodies[2])
            second.prefixOf(resumed, "stream-death resume")
            assertTrue("partial reply stays in the transcript",
                resumed.items.any { "[Reply incomplete" in it && "Half" in it })
            assertTrue("image remains byte-identical after resume",
                resumed.items.any { "data:image/jpeg;base64," in it })

            assertTrue(chat.send("continue"))
            await(chat) { !it.streaming && it.error == null && it.messages.lastOrNull()?.text == "Recovered" &&
                it.messages.any { row -> row.text == "continue" } }
            assertEquals(4, bodies.size)
            val continued = Wire(bodies[3])
            resumed.prefixOf(continued, "continue after resume")

            assertTrue(chat.send("again"))
            await(chat) { !it.streaming && it.error != null }
            assertEquals(5, bodies.size)
            assertTrue(chat.send("continue"))
            await(chat) { !it.streaming && it.error == null && it.messages.count { row -> row.text == "continue" } == 2 }
            assertEquals(6, bodies.size)
            val afterDeath = Wire(bodies[4])
            val afterContinue = Wire(bodies[5])
            continued.prefixOf(afterDeath, "new image-context turn")
            afterDeath.prefixOf(afterContinue, "continue after stream death")

            val wires = listOf(first, Wire(bodies[1]), resumed, continued, afterDeath, afterContinue)
            var reused = 0L
            var total = 0L
            for (index in 1 until wires.size) {
                val beforeBytes = bodies[index - 1].toByteArray(Charsets.UTF_8)
                val afterBytes = bodies[index].toByteArray(Charsets.UTF_8)
                var common = 0
                while (common < minOf(beforeBytes.size, afterBytes.size) &&
                    beforeBytes[common] == afterBytes[common]) common++
                reused += common.toLong()
                total += afterBytes.size.toLong()
            }
            println("HUGE_CONTEXT_REUSE requests=6 reusedPrefixBytes=$reused totalBodyBytes=$total")
            assertTrue("fixture must prove reuse", reused > total / 2)
        } finally {
            chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            chat.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            image.delete()
        }
    }

    private suspend fun await(chat: ChatViewModel, condition: (ChatUiState) -> Boolean) {
        withTimeout(20_000) { chat.uiState.first(condition) }
    }
}
