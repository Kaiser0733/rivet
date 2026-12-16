package com.kaiser.rivet.ui.chess

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chess.ChessFixture
import com.kaiser.rivet.chess.moveResponse
import com.kaiser.rivet.chess.request
import com.kaiser.rivet.provider.ProviderError
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.RequestPurpose
import com.kaiser.rivet.provider.providerClient
import com.kaiser.rivet.provider.withManualMaxOutputTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ChessFirstMoveJiTTest {
    @Before fun setup() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun reset() = Dispatchers.resetMain()

    private suspend fun ChessViewModel.idle() = withTimeout(10_000) { state.first { !it.busy } }

    private fun opening(to: Int = 28, model: String = "muse-ember-1.0",
                        test: suspend ChessFixture.(ChessViewModel) -> Unit) = runBlocking<Unit> {
        ChessFixture().use { fixture ->
            fixture.save(fixture.config.copy(model = model))
            val board = ChessViewModel(SavedStateHandle(), fixture.api)
            try {
                board.open()
                board.choose(board.idle().accounts.single(), model)
                checkNotNull(board.idle().opponent)
                board.tap(12)
                board.tap(to)
                assertTrue(board.idle().canAsk)
                fixture.test(board)
            } finally {
                board.viewModelScope.coroutineContext[Job]!!.cancelAndJoin()
            }
        }
    }

    private suspend fun ChessViewModel.askOnce(): ChessState {
        val ready = idle()
        assertTrue(ready.canAsk)
        ask(ready) { true }
        ask(ready) { true }
        return idle().also { assertEquals(ready.board.requests + 1, it.board.requests) }
    }

    private fun complete(content: String, reason: String = "stop", extra: String = "") = MockResponse()
        .setHeader("Content-Type", "application/json; charset=utf-8")
        .setBody("""{"choices":[{"message":{"role":"assistant","content":"$content"$extra},"finish_reason":"$reason"}]}""")

    private fun stream(vararg events: String) = MockResponse().setHeader("Content-Type", "text/event-stream")
        .setBody(events.joinToString("", postfix = "data: [DONE]\n\n") { "data: $it\n\n" })

    @Test fun firstReplyCanBeACompleteChatMessageOnTheSamePost() = opening(to = 20) { board ->
        server.enqueue(complete("e7e5", extra = ""","reasoning_content":"a7a5""""))
        val done = board.askOnce()
        assertEquals(done.notice, listOf("e2e3", "e7e5"), done.board.game.moves.map { it.uci })
        assertTrue(done.board.game.position.white)
        assertEquals(1, server.requestCount)
        val wire = server.takeRequest()
        assertEquals("/chat/completions", wire.path)
        val body = wire.body.readUtf8()
        assertTrue("Moves: e2e3" in body && "Legal:" in body && "muse-ember-1.0" in body)
        assertFalse("tools" in body || "reasoning_effort" in body)
    }

    @Test fun oneCompleteMessageCanAlsoArriveInAnEventStream() = opening { board ->
        server.enqueue(stream(
            """{"error":null,"choices":[{"index":0,"message":{"content":"e7e5"},"finish_reason":"stop"}]}""",
            """{"choices":[],"usage":{"prompt_tokens":200,"completion_tokens":5}}""",
        ))
        val done = board.askOnce()
        assertEquals(done.notice, listOf("e2e4", "e7e5"), done.board.game.moves.map { it.uci })
        assertEquals(1, server.requestCount)
    }

    @Test fun cappedReasoningModelCanFinish() = opening { board ->
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                if ("\"max_completion_tokens\":1024" !in body) {
                    return stream("""{"choices":[{"delta":{},"finish_reason":"length"}]}""")
                }
                return moveResponse("e7e5")
            }
        }
        val done = board.askOnce()
        assertEquals(done.notice, listOf("e2e4", "e7e5"), done.board.game.moves.map { it.uci })
        assertEquals(1, server.requestCount)
    }

    @Test fun longStreamOverheadDoesNotCrowdOutTheVisibleMove() = opening { board ->
        val thought = """{"id":"${"s".repeat(112)}","model":"fixture","created":1700000000,""" +
            """"object":"chat.completion.chunk","choices":[{"index":0,"delta":{"reasoning_content":"d7d5"}}]}"""
        server.enqueue(stream(*Array(280) { thought },
            """{"choices":[{"delta":{"content":"e7"}}]}""",
            """{"choices":[{"delta":{"content":"e5"},"finish_reason":"stop"}]}"""))
        val done = board.askOnce()
        assertEquals(done.notice, listOf("e2e4", "e7e5"), done.board.game.moves.map { it.uci })
        assertEquals(1, server.requestCount)
    }

    @Test fun garbageKeepsTheBoardAndOnlyAnExplicitRetryCanMove() = opening { board ->
        server.enqueue(complete("e7e5 or c7c5"))
        server.enqueue(moveResponse("c7c5"))
        val rejected = board.askOnce()
        assertEquals("No legal move received.", rejected.notice)
        assertTrue(rejected.canAsk && rejected.canSwitch)
        assertEquals(listOf("e2e4"), rejected.board.game.moves.map { it.uci })
        assertEquals(1, server.requestCount)
        assertEquals("c7c5", board.askOnce().board.game.moves.last().uci)
        assertEquals(2, server.requestCount)
    }

    @Test fun errorsAreDistinctAndNeverPlayPartialHiddenOrToolOutput() = opening { board ->
        val cases = listOf(
            stream("""{"choices":[{"delta":{"content":"e7e5"},"finish_reason":"length"}]}""") to "output limit",
            complete("", extra = ""","reasoning_content":"e7e5"""") to "empty",
            complete("e7e5", extra = ""","tool_calls":[{}]""") to "legal move",
            complete("e7e5", extra = ""","refusal":"private"""") to "legal move",
            stream("""{"choices":[{"delta":{"content":"e7e5","role":"user"},"finish_reason":"stop"}]}""") to "format",
            stream("""{"choices":[{"index":0,"delta":{"content":"e7"}}]}""",
                """{"choices":[{"index":1,"delta":{"content":"e5"},"finish_reason":"stop"}]}""") to "format",
            stream("""{"choices":[{"delta":{"content":"e7"}}]}""",
                """{"choices":[{"message":{"content":"e5"},"finish_reason":"stop"}]}""") to "format",
            stream("""{"choices":[{"delta":{"content":"e7e5","tool_calls":{}},"finish_reason":"stop"}]}""") to "format",
            complete("e7e5", reason = "length") to "output limit",
            moveResponse("e7e5 or c7c5") to "legal move",
            stream("bad data") to "format",
            MockResponse().setResponseCode(401).setBody("""{"error":{"message":"private"}}""") to "key",
            MockResponse().setResponseCode(429) to "rate limit",
            complete("x".repeat(65536)) to "too large",
        )
        cases.forEachIndexed { i, (response, cause) ->
            server.enqueue(response)
            val rejected = board.askOnce()
            assertTrue("$i: ${rejected.notice}", rejected.notice.orEmpty().contains(cause, ignoreCase = true))
            assertFalse(rejected.notice.orEmpty().contains("private"))
            assertEquals(listOf("e2e4"), rejected.board.game.moves.map { it.uci })
            assertTrue(rejected.canAsk && rejected.canSwitch)
            assertEquals(i + 1, server.requestCount)
        }
    }

    @Test fun lowerCapAndDirectEffortStayBoundToTheSelectedRoute() = opening { board ->
        val game = board.idle().board.game
        val meta = config.copy(baseUrl = "https://api.meta.ai/v1", model = "muse-ember-1.0")
        assertEquals(ReasoningLevel.Low, game.request(meta).reasoning)
        assertEquals(ReasoningLevel.Default, game.request(meta.copy(baseUrl = "https://api.meta.ai.example/v1")).reasoning)
        assertEquals(ReasoningLevel.Default, game.request(meta.copy(model = "muse-unknown")).reasoning)
        assertEquals(ReasoningLevel.Low, game.request(meta.copy(
            baseUrl = "https://api.deepseek.com", model = "deepseek-flash")).reasoning)
        assertEquals(64, game.request(config.copy(baseUrl = "https://api.openai.com/v1", model = "gpt-4o")).outputLimitOverride)
        val small = config.copy(model = "muse-ember-1.0").withManualMaxOutputTokens(37)
        assertEquals(37, game.request(small).outputLimitOverride)
        store.save(small)
        server.enqueue(moveResponse())
        assertTrue(board.askOnce().notice.orEmpty().contains("changed"))
        assertEquals(0, server.requestCount)
        board.changeOpponent()
        board.choose(board.idle().accounts.single(), small.model)
        assertEquals("e7e5", board.askOnce().board.game.moves.last().uci)
        assertTrue("\"max_completion_tokens\":37" in server.takeRequest().body.readUtf8())
        assertEquals(1, server.requestCount)
    }

    @Test fun ordinaryConversationStillRequiresAnEventStream() = opening { board ->
        server.enqueue(complete("e7e5"))
        val request = board.idle().board.game.request(config)
            .copy(purpose = RequestPurpose.Conversation)
        val error = runCatching { providerClient(config, "fixture-key").streamAgent(request, onDelta = {}) }
            .exceptionOrNull()
        assertTrue(error is ProviderError.InvalidResponse)
        assertEquals(1, server.requestCount)
    }
}
