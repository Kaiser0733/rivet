package com.kaiser.rivet.ui.chess

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.chess.ApiOpponent
import com.kaiser.rivet.chess.ChessFixture
import com.kaiser.rivet.chess.moveResponse
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ProviderClient
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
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
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ChessViewModelTest {
    private val games = mutableListOf<ChessViewModel>()

    @Before fun setup() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun reset() {
        runBlocking { games.forEach { it.viewModelScope.coroutineContext[Job]!!.cancelAndJoin() } }
        Dispatchers.resetMain()
    }

    private suspend fun ChessViewModel.idle(): ChessState = withTimeout(10_000) { state.first { !it.busy } }

    private suspend fun black(api: ApiOpponent, saved: SavedStateHandle = SavedStateHandle(),
                              timeout: Long = 20_000): ChessViewModel {
        saved["board"] = "0:0:e2e4"
        val game = ChessViewModel(saved, api, timeout).also { games.add(it) }
        game.open()
        game.choose(game.idle().accounts.single(), "demo")
        game.idle()
        assertTrue(game.idle().canAsk)
        return game
    }

    @Test fun duplicateTapAndBadMoveDoNotCreateAHiddenRetry() = runBlocking {
        ChessFixture().use { f ->
            f.save()
            f.server.enqueue(moveResponse("private data"))
            f.server.enqueue(moveResponse("e7e4"))
            f.server.enqueue(moveResponse())
            val game = black(f.api)
            val consent = game.idle()
            game.ask(consent) { false }
            assertEquals(0, f.server.requestCount)
            game.ask(consent) { true }
            game.ask(consent) { true }
            val failed = game.idle()
            assertEquals(1, failed.board.requests)
            assertEquals(1, f.server.requestCount)
            assertEquals(1, failed.board.game.moves.size)
            assertFalse(failed.toString().contains("private data"))
            game.ask(consent) { true }
            assertEquals(1, f.server.requestCount)
            game.ask(failed) { true }
            val blockedMove = game.idle()
            assertEquals(2, f.server.requestCount)
            assertEquals(1, blockedMove.board.game.moves.size)
            assertTrue(blockedMove.canAsk)
            assertNull(blockedMove.board.end)
        }
    }

    @Test fun aLateResponseCannotMoveOnAReplacementBoard() = runBlocking {
        ChessFixture().use { f ->
            f.save()
            val release = CompletableDeferred<Unit>()
            val started = CompletableDeferred<Unit>()
            val calls = AtomicInteger()
            val fake = object : ProviderClient {
                override suspend fun listModels() = error("no")
                override suspend fun testConnection() = error("no")
                override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                    onDelta: (String) -> Unit): AgentResponse {
                    calls.incrementAndGet()
                    started.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                    return AgentResponse("e7e5")
                }
            }
            val game = black(ApiOpponent(f.source) { _, _ -> fake })
            val confirmed = game.idle()
            try {
                game.ask(confirmed) { true }
                withTimeout(5000) { started.await() }
                game.stop()
                assertEquals(1, game.idle().board.attempts)
                game.newGame()
                game.setUiPermit { false }
                game.tap(12)
                game.tap(28)
                game.idle()
                game.ask(confirmed) { true }
            } finally {
                release.complete(Unit)
            }
            game.viewModelScope.coroutineContext[Job]!!.children.forEach { it.join() }
            assertEquals(1, calls.get())
            assertEquals(listOf("e2e4"), game.idle().board.game.moves.map { it.uci })
            assertEquals(0, game.idle().board.requests)
        }
    }

    @Test fun restoredBoardKeepsThePossibleChargeButNeverRestoresPermissionToSend() = runBlocking {
        ChessFixture().use { f ->
            f.save()
            val saved = SavedStateHandle()
            f.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val game = black(f.api, saved)
            game.ask(game.idle()) { true }
            checkNotNull(f.server.takeRequest(5, TimeUnit.SECONDS))
            val encoded: String = checkNotNull(saved["board"])
            assertEquals("1:1:e2e4", encoded)
            game.stop()
            val restored = ChessViewModel(SavedStateHandle(mapOf("board" to encoded)), f.api).also { games.add(it) }
            restored.open()
            val state = restored.idle()
            assertNull(state.opponent)
            assertFalse(state.canAsk)
            assertEquals(1, state.board.attempts)
            restored.choose(state.accounts.single(), "demo")
            assertTrue(restored.idle().canAsk)
            assertEquals(1, f.server.requestCount)
            f.server.enqueue(moveResponse())
            restored.ask(restored.idle()) { true }
            assertEquals(listOf("e2e4", "e7e5"), restored.idle().board.game.moves.map { it.uci })
            assertEquals(2, f.server.requestCount)
            assertEquals(2, restored.idle().board.requests)
        }
    }

    @Test fun timeoutStopsAtTheSamePositionWithoutAnotherRequest() = runBlocking {
        ChessFixture().use { f ->
            f.save()
            f.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val game = black(f.api, timeout = 1200)
            game.ask(game.idle()) { true }
            val state = game.idle()
            assertEquals("The request timed out.", state.notice)
            assertEquals(1, state.board.requests)
            assertEquals(1, state.board.game.moves.size)
            assertEquals(1, f.server.requestCount)
        }
    }

    @Test fun corruptOrInconsistentRestorationNeverCreatesARemoteMove() {
        for (value in listOf("", "0:0:e7e5", "1:0:e2e4 e7e4", "0:0:e2e4 e7e5", "1:1:",
                "200:0:", "1:0:e2e4 e7e5 garbage", "1:0:" + "x".repeat(1300))) {
            assertNull(value, Board.restore(value))
        }
        val valid = "2:0:e2e4 e7e5"
        assertEquals(valid, Board.restore(valid)?.encode())
    }
}
