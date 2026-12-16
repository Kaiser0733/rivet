package com.kaiser.rivet.ui.chess

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chess.ChessFixture
import com.kaiser.rivet.chess.Move
import com.kaiser.rivet.chess.Position
import com.kaiser.rivet.chess.moveResponse
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.withManualVision
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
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
class ChessTurnJiTTest {
    @Before fun setup() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun tearDown() = Dispatchers.resetMain()

    private suspend fun ChessViewModel.idle() = withTimeout(10_000) { state.first { !it.busy } }

    private fun game(vision: Boolean = false, timeout: Long = 10_000,
                     block: suspend ChessFixture.(ChessViewModel) -> Unit) = runBlocking<Unit> {
        ChessFixture().use { f ->
            f.save(f.config.withManualVision(vision).copy(reasoning = ReasoningLevel.High))
            val vm = ChessViewModel(SavedStateHandle(), f.api, timeout)
            try {
                vm.open()
                vm.choose(vm.idle().accounts.single(), "demo")
                checkNotNull(vm.idle().opponent)
                f.block(vm)
            } finally {
                vm.viewModelScope.coroutineContext[Job]!!.cancelAndJoin()
            }
        }
    }

    private suspend fun ChessViewModel.move(from: Int, to: Int): ChessState {
        tap(from)
        tap(to)
        val after = idle()
        // Parent does not automatically reply. Let it reach the same wire assertions.
        if (after.canAsk && after.board.attempts == 0) ask(after) { true }
        return idle()
    }

    private fun ChessFixture.wire() = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS)).body.readUtf8()

    private fun tool(name: String, args: String = "{}", id: String = "call_a") =
        MockResponse().setHeader("Content-Type", "application/json").setBody(
            """{"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[{"type":"function","id":"$id","function":{"name":"$name","arguments":${kotlinx.serialization.json.JsonPrimitive(args)}}}]},"finish_reason":"tool_calls"}]}"""
        )

    @Test fun userMoveStartsExactlyOneTurnWithoutAnAskEvenAfterRebind() = game { vm ->
        server.enqueue(moveResponse())
        vm.tap(12)
        vm.tap(28)
        vm.open()
        assertEquals(listOf("e2e4", "e7e5"), vm.idle().board.game.moves.map { it.uci })
        vm.open()
        assertEquals(1, server.requestCount)
    }

    @Test fun noChessCompletionAllowanceOrEffortDowngrade() = game { vm ->
        server.enqueue(moveResponse())
        vm.move(12, 28)
        val body = wire()
        assertFalse("max_completion_tokens" in body || "max_tokens" in body)
        assertTrue("\"reasoning_effort\":\"high\"" in body)
    }

    @Test fun timeoutIsRecoverableWithoutASecondAutomaticPost() = game(timeout = 1000) { vm ->
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.enqueue(moveResponse())
        vm.tap(12)
        vm.tap(28)
        val timedOut = vm.idle()
        assertEquals("The request timed out.", timedOut.notice)
        assertEquals(listOf("e2e4"), timedOut.board.game.moves.map { it.uci })
        assertTrue(timedOut.canAsk)
        assertEquals(1, server.requestCount)
        val first = wire()
        vm.ask(timedOut) { true }
        vm.ask(timedOut) { true }
        assertEquals("e7e5", vm.idle().board.game.moves.last().uci)
        assertEquals(first, wire())
        assertEquals(2, server.requestCount)
    }

    @Test fun textModelCanInspectTheExactPositionAndPlayOnItsOwn() = game { vm ->
        server.enqueue(tool("chess_position", """{"detail":"all"}"""))
        server.enqueue(moveResponse())
        val state = vm.move(12, 28)
        val first = wire()
        assertTrue("chess_position" in first && "chess_board_image" !in first)
        assertEquals("e7e5", state.board.game.moves.last().uci)
        val receipt = wire()
        val expected = Position().play(Move(12, 28))
        assertTrue("\"role\":\"tool\"" in receipt && "\"tool_call_id\":\"call_a\"" in receipt)
        assertTrue(expected.fen in receipt && "Side: Black" in receipt)
        assertTrue("Legal: " + expected.legal.joinToString(" ") { it.uci } in receipt)
        assertTrue("Captures: none" in receipt && "Threats: none" in receipt)
    }

    @Test fun visionModelHasBothToolsAndActuallyGetsAPng() = game(vision = true) { vm ->
        server.enqueue(tool("chess_board_image"))
        server.enqueue(tool("chess_position", id = "call_b"))
        server.enqueue(moveResponse())
        val done = vm.move(12, 28)
        val first = wire()
        assertTrue("chess_position" in first && "chess_board_image" in first)
        assertFalse("data:image" in first)
        assertEquals("e7e5", done.board.game.moves.last().uci)
        val second = wire()
        val data = second.substringAfter("data:image/png;base64,").substringBefore('"')
        val bytes = Base64.decode(data, Base64.DEFAULT)
        assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), bytes.take(8).toByteArray())
        val decoded = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        assertEquals(640, decoded.width)
        assertEquals(640, decoded.height)
        decoded.recycle()
        val third = wire()
        assertTrue("Side: Black" in third)
        assertPrefix(second, third)
    }

    @Test fun matchedGameAppendsInsteadOfReplacingEarlierMoves() = game { vm ->
        for (move in listOf("e7e5", "b8c6", "g8f6")) server.enqueue(moveResponse(move))
        val bodies = listOf(12 to 28, 6 to 21, 5 to 33).map { (from, to) ->
            assertEquals(0, vm.move(from, to).board.attempts)
            wire()
        }
        val counts = bodies.zipWithNext { a, b ->
            val prefix = a.dropLast(2)
            prefix.commonPrefixWith(b).length to prefix.length
        }
        assertTrue("Retained request prefix: $counts", counts.all { (matched, full) -> matched == full })
        bodies.zipWithNext(::assertPrefix)
    }

    @Test fun severalMovesRetainTheEntireSentPrefixEvenWithRepeatedToolIds() = game { vm ->
        for (move in listOf("e7e5", "b8c6", "g8f6")) {
            server.enqueue(tool("chess_position"))
            server.enqueue(moveResponse(move))
        }
        vm.move(12, 28)
        val first = wire()
        assertTrue("chess_position" in first)
        val second = wire()
        assertPrefix(first, second)
        vm.move(6, 21)
        val third = wire()
        val fourth = wire()
        vm.move(5, 33)
        val fifth = wire()
        val sixth = wire()
        listOf(second, third, fourth, fifth, sixth).zipWithNext(::assertPrefix)
        assertEquals(listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1b5", "g8f6"),
            vm.idle().board.game.moves.map { it.uci })
        assertEquals(6, server.requestCount)
    }

    private fun assertPrefix(before: String, after: String) {
        val left = Json.parseToJsonElement(before).jsonObject
        val right = Json.parseToJsonElement(after).jsonObject
        val previous = left.getValue("messages").jsonArray
        val next = right.getValue("messages").jsonArray
        assertTrue(next.size > previous.size)
        assertEquals(previous.toList(), next.take(previous.size))
        assertArrayEquals(left.getValue("tools").toString().toByteArray(), right.getValue("tools").toString().toByteArray())
        val prefix = before.dropLast(2)
        assertTrue(before.endsWith("]}") && after.startsWith(prefix + ","))
        assertArrayEquals(prefix.toByteArray(), after.take(prefix.length).toByteArray())
    }

    @Test fun repeatedIdenticalToolRequestStopsWithoutSpinningOrMoving() = game { vm ->
        server.enqueue(tool("chess_position"))
        server.enqueue(tool("chess_position", id = "different"))
        val failed = vm.move(12, 28)
        assertEquals(2, server.requestCount)
        assertTrue("repeated" in failed.notice.orEmpty())
        assertTrue(failed.canAsk)
        assertEquals(listOf("e2e4"), failed.board.game.moves.map { it.uci })
    }
}
