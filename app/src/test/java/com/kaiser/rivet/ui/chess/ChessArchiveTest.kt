package com.kaiser.rivet.ui.chess

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chess.ChessFixture
import com.kaiser.rivet.chess.moveResponse
import com.kaiser.rivet.provider.withManualVision
import okhttp3.mockwebserver.MockResponse
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ChessArchiveTest {
    private val games = mutableListOf<ChessViewModel>()

    @Before fun setup() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun reset() {
        runBlocking { games.forEach { it.viewModelScope.coroutineContext[Job]!!.cancelAndJoin() } }
        Dispatchers.resetMain()
    }

    private suspend fun ChessViewModel.idle() = withTimeout(10_000) { state.first { !it.busy } }

    @Test fun coldReopenReplaysVerifiedTextWithoutOldPngsOrAnotherPost() = runBlocking<Unit> {
        val store = RuntimeEnvironment.getApplication().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
        ChessFixture().use { f ->
            f.save(f.config.withManualVision(true))
            fun open() = ChessViewModel(SavedStateHandle(), f.api, archive = store).also {
                games.add(it)
                it.open()
            }
            for (name in listOf("chess_position", "chess_board_image")) {
                f.server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
                    """{"choices":[{"message":{"role":"assistant","tool_calls":[{"type":"function","id":"$name","function":{"name":"$name","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}"""
                ))
            }
            f.server.enqueue(moveResponse())
            val game = open()
            game.choose(game.idle().accounts.single(), "demo")
            checkNotNull(game.idle().opponent)
            game.tap(12)
            game.tap(28)
            assertEquals("e7e5", game.idle().board.game.moves.last().uci)
            game.stop()
            val record = requireNotNull(store.getString("line", null))
            assertFalse("iVBORw0" in record || "fixture-key" in record || "stored-header" in record)
            f.server.takeRequest()
            f.server.takeRequest()
            val lastWire = f.server.takeRequest().body.readUtf8()
            assertTrue("data:image/png;base64," in lastWire)
            val next = open()
            assertNull(next.idle().notice)
            assertEquals(3, f.server.requestCount)
            f.server.enqueue(moveResponse("b8c6"))
            next.tap(6)
            next.tap(21)
            assertEquals("b8c6", next.idle().board.game.moves.last().uci)
            val after = f.server.takeRequest().body.readUtf8()
            val throughReceipt = lastWire.substringBeforeLast(""",{"role":"user","content":[""")
            assertTrue("Current board:" in throughReceipt && "data:image" !in throughReceipt)
            assertTrue(after.startsWith(throughReceipt + ","))
            assertFalse("data:image" in after)
            assertTrue("e7e5" in after && "Moves: g1f3" in after)
            next.stop()
            store.edit().putString("line", record).apply()
            val corrupt = open().idle()
            assertTrue("starts fresh" in corrupt.notice.orEmpty())
            assertEquals(listOf("e2e4", "e7e5", "g1f3", "b8c6"), corrupt.board.game.moves.map { it.uci })
            assertNull(corrupt.board.game.transcript)
            assertEquals(4, f.server.requestCount)
        }
    }

    @Test fun coldReopenNeverPostsOrBindsADifferentRecipient() = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication()
        val store = app.getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
        ChessFixture().use { f ->
            f.save()
            f.server.enqueue(moveResponse("bad move"))
            fun open() = ChessViewModel(SavedStateHandle(), f.api, archive = store).also {
                games.add(it)
                it.open()
            }
            val game = open()
            game.choose(game.idle().accounts.single(), "demo")
            checkNotNull(game.idle().opponent)
            game.tap(12)
            game.tap(28)
            assertTrue(game.idle().canAsk)
            game.stop()
            val restored = open()
            assertEquals("demo", restored.idle().opponent?.route?.modelId)
            assertEquals("1:1:e2e4", restored.idle().board.encode())
            assertEquals(1, f.server.requestCount)
            assertFalse(store.all.values.any { "fixture-key" in it.toString() || "stored-header" in it.toString() })
            restored.resign()
            val resigned = open()
            assertTrue(resigned.idle().board.resigned)
            assertFalse(resigned.idle().canAsk)
            f.secrets.saveApiKey("game", "replacement")
            val other = open()
            assertNull(other.idle().opponent)
            assertEquals("R:1:1:e2e4", other.idle().board.encode())
            assertEquals(1, f.server.requestCount)
        }
    }
}
