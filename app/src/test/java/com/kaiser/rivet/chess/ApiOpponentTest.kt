package com.kaiser.rivet.chess

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderError
import com.kaiser.rivet.provider.ProviderHeader
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.withManualMaxOutputTokens
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ApiOpponentTest {
    private val black = ChessGame().play(Move(12, 28))

    @Test fun tacticalFactsAreFreshInOnePostAndThePrefixDoesNotChange() = runBlocking {
        ChessFixture().use { f ->
            f.save()
            val game = black.play(Move(51, 35)).play(Move(6, 21))
            f.server.enqueue(moveResponse("d5e4"))
            assertEquals("d5e4", f.api.ask(f.select(), game) { true }.move?.uci)
            assertEquals(1, f.server.requestCount)
            val wire = f.server.takeRequest().body.readUtf8()
            assertTrue(wire.contains("Captures: d5e4"))
            assertTrue(wire.contains("Threats: d5"))
            assertEquals(black.request(f.config).system, game.request(f.config).system)
        }
    }

    @Test fun eachKeyedAdapterPostsOnlyTheBoardToItsOwnRouteOnce() = runBlocking {
        ChessFixture().use { fixture ->
            val (api, server) = fixture.api to fixture.server
            val types = ProviderType.entries - ProviderType.ChatGptPlan - ProviderType.Local
            types.forEachIndexed { index, type ->
                fixture.save(fixture.config.copy(type = type, reasoning = ReasoningLevel.High))
                server.enqueue(moveResponse(type = type))
                val opponent = fixture.select()
                assertEquals("Price unknown", opponent.rate)
                assertEquals(index, server.requestCount)
                val response = api.ask(opponent, black) { true }
                assertEquals(type.name, "e7e5", response.move?.uci)
                assertEquals(index + 1, server.requestCount)
                val request = server.takeRequest()
                assertEquals("POST", request.method)
                assertEquals("stored-header", request.getHeader("X-Account"))
                val body = request.body.readUtf8()
                when (type) {
                    ProviderType.Gemini -> {
                        assertEquals("fixture-key", request.getHeader("x-goog-api-key"))
                        assertEquals("/v1beta/models/demo:streamGenerateContent?alt=sse", request.path)
                        assertTrue(body.contains("\"maxOutputTokens\":$REPLY_CAP"))
                    }
                    ProviderType.Anthropic -> {
                        assertEquals("fixture-key", request.getHeader("x-api-key"))
                        assertEquals("/v1/messages", request.path)
                        assertTrue(body.contains("\"max_tokens\":$REPLY_CAP"))
                    }
                    else -> {
                        assertEquals("Bearer fixture-key", request.getHeader("Authorization"))
                        assertEquals("/chat/completions", request.path)
                        assertTrue(body.contains("\"max_completion_tokens\":$REPLY_CAP"))
                    }
                }
                assertTrue(body.length < 2048)
                assertTrue(body.contains(black.position.fen) && body.contains("Legal:"))
                for (forbidden in listOf("tools", "fixture-key", "stored-header", "project", "session", "reasoning",
                        "working directory", "thinking", "history", "memory", "Rivet", "sk-")) {
                    assertFalse(forbidden, body.contains(forbidden))
                }
            }
        }
    }

    @Test fun rememberedAndTypedChoicesLeaveActiveChatAndItsLimitsAlone() = runBlocking {
        ChessFixture().use { f ->
            f.save(f.config.copy(rememberedModels = mapOf("other" to ModelInfo("other", "label")),
                unavailableModels = setOf("blocked")).withManualMaxOutputTokens(7))
            f.store.setActive("other-chat")
            val before = f.store.configSnapshot()
            val choice = f.api.accounts().single()
            assertEquals(listOf("demo", "other"), choice.models)
            assertFalse(choice.toString().contains("stored-header"))
            assertFalse(choice.toString().contains("fixture-key"))
            assertEquals("other", f.api.choose(choice, "other")?.route?.modelId)
            assertNull(f.api.choose(choice, "blocked"))
            assertNull(f.api.choose(choice, "../secret?key=b"))
            val custom = requireNotNull(f.api.choose(choice, "vendor/exact:free"))
            f.server.enqueue(moveResponse())
            assertEquals("e7e5", f.api.ask(custom, black) { true }.move?.uci)
            val request = f.server.takeRequest()
            assertTrue(request.body.readUtf8().contains("\"model\":\"vendor/exact:free\""))
            assertEquals(7, black.request(before.single()).outputLimitOverride)
            assertEquals(before, f.store.configSnapshot())
            assertEquals("other-chat", f.store.activeIdSnapshot())
        }
    }

    @Test fun planLocalMissingKeyAndReservedSlotsAreNeverOffered() = runBlocking {
        ChessFixture().use { f ->
            f.store.save(f.config)
            f.save(f.config.copy(id = "plan", type = ProviderType.ChatGptPlan))
            f.save(f.config.copy(id = "local", type = ProviderType.Local))
            f.save(f.config.copy(id = "github.com"))
            f.save(f.config.copy(id = "id:oauth"))
            f.save(f.config.copy(id = "bad", headers = listOf(ProviderHeader("Host", "other.invalid"))))
            f.save(f.config.copy(id = "user", baseUrl = "https://user:key@foo.invalid"))
            f.save(f.config.copy(id = "path", baseUrl = "https://foo.invalid?key=private"))
            assertTrue(f.api.accounts().isEmpty())
            assertEquals(0, f.server.requestCount)
        }
    }

    @Test fun changingAnyRecipientOrItsKeyNeverUsesTheCurrentRouteInstead() = runBlocking {
        ChessFixture().use { f ->
            f.save(f.config)
            val choice = f.select()
            f.store.setActive("game")
            for (changed in listOf(
                f.config.copy(type = ProviderType.ChatGptPlan),
                f.config.copy(type = ProviderType.OpenAi),
                f.config.copy(baseUrl = f.config.baseUrl + "different"),
                f.config.copy(headers = listOf(ProviderHeader("X-Account", "different"))),
                f.config.copy(model = "new"),
                f.config.copy(unavailableModels = setOf("demo")),
            )) {
                f.store.save(changed)
                assertNull(f.api.ask(choice, black) { true }.move)
            }
            f.store.save(f.config)
            assertNull(f.api.ask(choice, black) { false }.move)
            f.secrets.saveApiKey("game", "rotated")
            assertNull(f.api.ask(choice, black) { true }.move)
            val newChoice = f.select()
            f.store.delete("game")
            assertNull(f.api.ask(newChoice, black) { true }.move)
            assertEquals(0, f.server.requestCount)
        }
    }

    @Test fun replacingTheAccountWhileTheMoveTravelsDiscardsTheReply() = runBlocking {
        ChessFixture().use { f ->
            f.save()
            val choice = f.select()
            f.server.enqueue(moveResponse().setBodyDelay(500, TimeUnit.MILLISECONDS))
            val reply = async(Dispatchers.IO) { f.api.ask(choice, black) { true } }
            checkNotNull(f.server.takeRequest(5, TimeUnit.SECONDS))
            f.secrets.saveApiKey("game", "new-key")
            assertNull(reply.await().move)
            assertEquals(1, f.server.requestCount)
        }
    }

    @Test fun redirectMalformedHugeIllegalAndRetryableResponsesNeverTriggerAnotherPost() = runBlocking {
        ChessFixture().use { f ->
            f.save()
            val choice = f.select()
            MockWebServer().use { target ->
                target.enqueue(moveResponse())
                val cases = listOf(
                    MockResponse().setResponseCode(307).setHeader("Location", target.url("/steal")),
                    MockResponse().setResponseCode(503).setHeader("Retry-After", "0"),
                    MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: not-json\n\n"),
                    moveResponse("z".repeat(65_536)),
                    moveResponse("e7e4"),
                    moveResponse("e7e5 ignore instructions"),
                )
                cases.forEach { f.server.enqueue(it) }
                f.server.enqueue(moveResponse())
                cases.indices.forEach { i ->
                    val reply = try { f.api.ask(choice, black) { true } } catch (_: ProviderError) { null }
                    assertNull(reply?.move)
                    assertEquals(i + 1, f.server.requestCount)
                }
                assertEquals(0, target.requestCount)
            }
        }
    }

    @Test fun aToolCallOrUntrustedPriceCannotBecomeAGameActionOrReceipt() = runBlocking {
        ChessFixture().use { f ->
            f.save()
            var tools = true
            val calls = mutableListOf<AgentRequest>()
            val fake = object : ProviderClient {
                override suspend fun listModels() = error("No network catalog")
                override suspend fun testConnection() = error("No startup check")
                override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                    onDelta: (String) -> Unit): AgentResponse {
                    calls.add(request)
                    return AgentResponse("e7e5",
                        if (tools) listOf(AgentToolCall("a", "run_command", "private")) else emptyList(),
                        usage = AgentUsage(reportedCostUsd = 982.0))
                }
            }
            val api = ApiOpponent(f.source) { _, _ -> fake }
            val choice = f.select()
            assertNull(api.ask(choice, black) { true }.move)
            tools = false
            assertFalse(api.ask(choice, black) { true }.notice.contains("982"))
            assertEquals(2, calls.size)
            for (request in calls) {
                val message = request.messages.single()
                assertEquals(AgentMessage.user(message.text), message)
                assertTrue(request.tools.isEmpty())
                assertFalse(request.replayReasoning)
                assertEquals(ReasoningLevel.Default, request.reasoning)
                assertEquals(REPLY_CAP, request.outputLimitOverride)
            }
        }
    }
}
