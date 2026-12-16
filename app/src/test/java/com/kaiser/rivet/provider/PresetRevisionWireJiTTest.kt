package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.PromptComposition
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.PromptPreset
import com.kaiser.rivet.storage.PromptPresetStore
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PresetRevisionWireJiTTest {
    @Test fun editingAStartedPresetOnlyChangesNewPicksOnTheWire() = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication()
        val library = PromptPresetStore(app)
        val sessions = CodingSessions(app)
        val id = checkNotNull(sessions.create(null).id)
        val original = PromptPreset.custom(null, "Peaches " + id.take(8), "", "Prefer  peaches.\n ", "End here.")
        val updated = original.copy(prefix = "Prefer plums.")
        val turns = listOf(AgentMessage.user("Give one example."))
        val tools = listOf(AgentToolDefinition("read_note", "Read the note", JsonObject(mapOf("type" to JsonPrimitive("object")))))
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val url = server.url("/v1").newBuilder().host("127.0.0.1").build().toString()
            val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture", url, "fixture-model")
            suspend fun body(chatId: String, messages: List<AgentMessage> = turns): ByteArray {
                val db = CodingSessions(app)
                val choice = db.promptForAdmission(chatId).choice
                val composed = PromptComposition.build(config, false, tools, choice)
                db.lockPromptPresetForRequest(chatId, choice)
                server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"))
                assertEquals("ok", providerClient(config, "fixture").streamAgent(
                    AgentRequest(config.model, messages, composed.system, ReasoningLevel.Default, composed.tools)) {}.text)
                return checkNotNull(server.takeRequest(4, TimeUnit.SECONDS)).body.readByteArray()
            }

            library.save(original, null)
            try {
                assertTrue(sessions.selectPromptPreset(id, original))
                val before = body(id)
                assertTrue(before.decodeToString().contains("Prefer  peaches.\\n "))
                library.save(updated, original.revision())
                assertFalse(sessions.selectPromptPreset(id, updated))
                val after = body(id)
                assertArrayEquals(before, after)
                val longer = body(id, turns + AgentMessage.assistant("OK.") + AgentMessage.user("Continue."))
                val prefix = before.decodeToString().substringBefore("Give one example.").toByteArray()
                assertTrue(prefix.decodeToString().contains("Prefer  peaches."))
                assertArrayEquals(prefix, longer.copyOf(prefix.size))
                val next = checkNotNull(sessions.create(null).id)
                assertTrue(sessions.selectPromptPreset(next, library.custom.first().single { it.id == original.id }))
                val fresh = body(next)
                assertTrue(fresh.decodeToString().contains("Prefer plums."))
                assertFalse(fresh.decodeToString().contains("Prefer  peaches."))
                library.remove(updated.id, updated.revision())
                assertArrayEquals(before, body(id))
                assertArrayEquals(fresh, body(next))
                for ((key, raw) in listOf("original" to before, "after-edit" to after, "new" to fresh, "extended" to longer)) {
                    val sha = MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) }
                    println("preset-wire $key ${raw.size} $sha")
                }
            } finally {
                library.custom.first().find { it.id == original.id }?.let { library.remove(it.id, it.revision()) }
            }
        }
    }
}
