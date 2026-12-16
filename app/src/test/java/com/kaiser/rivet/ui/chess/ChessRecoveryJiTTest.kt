package com.kaiser.rivet.ui.chess

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.chess.ApiOpponent
import com.kaiser.rivet.chess.ChessFixture
import com.kaiser.rivet.chess.moveResponse
import com.kaiser.rivet.chess.startChessLoopback
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ProviderClient
import java.util.concurrent.TimeUnit.SECONDS
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ChessRecoveryJiTTest {
    private val games = mutableListOf<ChessViewModel>()

    @Before fun setup() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After fun reset() = runBlocking {
        games.forEach { it.viewModelScope.coroutineContext[Job]!!.cancelAndJoin() }
        Dispatchers.resetMain()
    }

    private suspend fun ChessViewModel.idle(): ChessState = withTimeout(5000) { state.first { !it.busy } }

    private suspend fun select(game: ChessViewModel, id: String) {
        game.choose(game.idle().accounts.single { it.pin.providerId == id }, "demo")
        assertEquals(id, game.idle().opponent?.route?.providerId)
    }

    private suspend fun black(api: ApiOpponent, saved: SavedStateHandle = SavedStateHandle(),
                              timeout: Long = 20_000, d4: Boolean = false): ChessViewModel {
        saved["board"] = "0:0:" + if (d4) "d2d4" else "e2e4"
        val game = ChessViewModel(saved, api, timeout).also { games.add(it) }
        game.open()
        select(game, "game")
        assertTrue(game.idle().canAsk)
        return game
    }

    private suspend fun send(game: ChessViewModel): ChessState {
        val confirmed = game.idle()
        assertTrue("The current Black move should still be available", confirmed.canAsk)
        game.ask(confirmed) { true }
        game.ask(confirmed) { true }
        return game.idle()
    }

    private fun ChessState.moves() = board.game.moves.map { it.uci }

    @Test fun secondFailureDoesNotEndTheGameAndThirdPaidAttemptAdvancesOnlyOnce() = runBlocking<Unit> {
        ChessFixture().use { f ->
            f.save()
            f.server.enqueue(moveResponse("d7d5"))
            f.server.enqueue(moveResponse(""))
            f.server.enqueue(moveResponse(""))
            f.server.enqueue(moveResponse("d5e4"))
            val game = black(f.api, d4 = true)
            assertEquals(listOf("d2d4", "d7d5"), send(game).moves())
            game.tap(12)
            game.tap(28)
            repeat(2) { attempt ->
                val failed = if (attempt == 0) game.idle() else send(game)
                assertEquals(attempt + 2, failed.board.requests)
                assertEquals(listOf("d2d4", "d7d5", "e2e4"), failed.moves())
                assertEquals(attempt + 2, f.server.requestCount)
            }
            val recovered = send(game)
            assertEquals(listOf("d2d4", "d7d5", "e2e4", "d5e4"), recovered.moves())
            assertEquals(0, recovered.board.attempts)
            assertEquals(4, f.server.requestCount)
            game.ask(recovered) { true }
            assertEquals(4, f.server.requestCount)
            assertEquals("4:0:d2d4 d7d5 e2e4 d5e4", Board.restore(recovered.board.encode())?.encode())
        }
    }

    @Test fun switchCancelsWaitingRequestAndKeepsPositionWithoutPostingUntilAsked() = runBlocking<Unit> {
        ChessFixture().use { f ->
            MockWebServer().use { other ->
                f.save()
                f.save(f.config.copy(id = "other", name = "Other API", baseUrl = other.startChessLoopback()))
                f.server.enqueue(moveResponse())
                f.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
                other.enqueue(moveResponse("b8c6"))
                val game = black(f.api)
                assertEquals(listOf("e2e4", "e7e5"), send(game).moves())
                checkNotNull(f.server.takeRequest(5, SECONDS))
                game.tap(6)
                game.tap(21)
                val position = game.state.value
                checkNotNull(f.server.takeRequest(5, SECONDS))
                game.changeOpponent()
                assertNull(game.idle().opponent)
                select(game, "other")
                assertEquals(position.moves(), game.idle().moves())
                assertEquals(2, f.server.requestCount)
                assertEquals(0, other.requestCount)
                val done = send(game)
                val body = checkNotNull(other.takeRequest(5, SECONDS)).body.readUtf8()
                assertTrue(body, "Moves: e2e4 e7e5 g1f3" in body)
                assertTrue(body, "chess_position" in body && "Legal:" in body)
                assertFalse(body, "run_command" in body || "stored-header" in body)
                assertEquals(position.moves() + "b8c6", done.moves())
                assertEquals(3, done.board.requests)
                assertEquals(1, other.requestCount)
                assertTrue(done.board.game.position.white)
                game.changeOpponent()
                select(game, "game")
                assertEquals(done.moves(), game.idle().moves())
                assertFalse(game.idle().canAsk)
                assertEquals(2, f.server.requestCount)
            }
        }
    }

    @Test fun restoreAfterTwoPossibleChargesCanSwitchOrRetryButCannotSendOnOpen() = runBlocking<Unit> {
        ChessFixture().use { f ->
            f.save()
            f.server.enqueue(moveResponse())
            val saved = SavedStateHandle(mapOf("board" to "2:2:e2e4"))
            val game = ChessViewModel(saved, f.api).also { games.add(it) }
            game.open()
            val opened = game.idle()
            assertNull(opened.opponent)
            assertEquals(listOf("e2e4"), opened.moves())
            assertFalse(opened.canAsk)
            select(game, "game")
            game.changeOpponent()
            assertNull(game.idle().opponent)
            select(game, "game")
            assertEquals(0, f.server.requestCount)
            assertEquals(listOf("e2e4", "e7e5"), send(game).moves())
            assertEquals(3, game.idle().board.requests)
            assertEquals(1, f.server.requestCount)
        }
    }

    @Test fun oldHundredthAttemptDoesNotTerminateAPlayablePosition() = runBlocking<Unit> {
        ChessFixture().use { f ->
            f.save()
            val saved = SavedStateHandle(mapOf("board" to "99:99:e2e4"))
            val game = ChessViewModel(saved, f.api).also { games.add(it) }
            game.open()
            select(game, "game")
            f.server.enqueue(moveResponse(""))
            val done = send(game)
            assertNull(done.board.end)
            assertTrue(done.canAsk)
            assertEquals(listOf("e2e4"), done.moves())
            assertEquals(100, done.board.requests)
            assertEquals("100:100:e2e4", Board.restore(done.board.encode())?.encode())
            f.server.enqueue(moveResponse())
            assertEquals(listOf("e2e4", "e7e5"), send(game).moves())
            assertEquals(2, f.server.requestCount)
        }
    }

    @Test fun deadlineReleasesTheBoardEvenIfAnOldTransportIgnoresCancellation() = runBlocking<Unit> {
        ChessFixture().use { f ->
            f.save()
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val late = object : ProviderClient {
                override suspend fun listModels() = error("unused")
                override suspend fun testConnection() = error("unused")
                override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                                 onDelta: (String) -> Unit): AgentResponse {
                    started.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                    return AgentResponse("e7e5")
                }
            }
            val game = black(ApiOpponent(f.source) { _, _ -> late }, timeout = 700)
            try {
                game.ask(game.idle()) { true }
                withTimeout(2000) { started.await() }
                val timedOut = withTimeout(2000) { game.state.first { !it.busy } }
                assertEquals("The request timed out.", timedOut.notice)
                assertEquals(listOf("e2e4"), timedOut.moves())
                assertEquals(1, timedOut.board.requests)
                assertTrue(timedOut.canAsk)
                game.changeOpponent()
                assertNull(game.idle().opponent)
            } finally {
                release.complete(Unit)
            }
            game.viewModelScope.coroutineContext[Job]!!.children.forEach { it.join() }
            assertEquals(listOf("e2e4"), game.idle().moves())
            assertEquals(1, game.idle().board.requests)
        }
    }
}
