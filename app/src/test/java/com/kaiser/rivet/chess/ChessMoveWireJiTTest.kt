package com.kaiser.rivet.chess

import android.graphics.BitmapFactory
import android.util.Base64
import com.kaiser.rivet.provider.ModelContextLimit
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.withManualVision
import java.util.concurrent.TimeUnit.SECONDS
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChessMoveWireJiTTest {
    private fun ChessGame.move(uci: String) = play(position.legal.single { it.uci == uci })

    private fun ChessFixture.wire() = checkNotNull(server.takeRequest(5, SECONDS)).body.readUtf8()

    private fun inspect(name: String, thought: String = "", args: String = "{}") = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody("""{"choices":[{"message":{"role":"assistant","reasoning_content":"$thought","tool_calls":[{"type":"function","id":"same","function":{"name":"$name","arguments":${JsonPrimitive(args)}}}]},"finish_reason":"tool_calls"}]}""")

    @Test fun tenVisionMovesCarryOnlyTheRequestedCurrentBoardEvenWithReusedCallIds() = runBlocking<Unit> {
        ChessFixture().use { f ->
            f.save(f.config.withManualVision(true))
            val seat = f.select()
            var game = ChessGame()
            val white = "e2e4 g1f3 f1b5 b5a4 e1g1 f1e1 a4b3 c2c3 h2h3 d2d4".split(' ')
            val black = "e7e5 b8c6 a7a6 g8f6 f8e7 b7b5 d7d6 e8g8 c6b8 b8d7".split(' ')
            var previous = ""
            val sizes = mutableListOf<Int>()
            val images = mutableSetOf<String>()
            val counts = mutableListOf<Pair<Int, Int>>()
            val marker = "data:image/png;base64,"
            for ((index, move) in white.withIndex()) {
                game = game.move(move)
                f.server.enqueue(inspect("chess_board_image"))
                f.server.enqueue(moveResponse(black[index]))
                val reply = f.api.ask(seat, game) { true }
                assertEquals(reply.notice, black[index], reply.move?.uci)
                val first = f.wire()
                val next = f.wire()
                assertTrue(first.startsWith(previous))
                assertTrue(next.startsWith(first.dropLast(2) + ","))
                previous = first.dropLast(2)
                assertTrue(game.position.fen in next)
                assertTrue(images.add(next.substringAfterLast(marker).substringBefore('"')))
                sizes.add(next.toByteArray().size)
                counts.add(first.split(marker).size - 1 to next.split(marker).size - 1)
                val line = requireNotNull(reply.transcript)
                game = game.play(requireNotNull(reply.move), line)
                if (index == 4) {
                    val restored = ChessTranscript.restore(seat, game.moves, requireNotNull(line.record))
                    game = game.withTranscript(requireNotNull(restored))
                }
            }
            println("Board uploads (before/after tool): $counts; request bytes: $sizes")
            assertEquals(List(10) { 0 to 1 }, counts)
            assertTrue(sizes.last() < sizes.first() * 2)
            assertEquals(20, f.server.requestCount)
        }
    }

    @Test fun repeatedImageWithNewFactsReusesOneFrameHighlightingTheMove() = runBlocking<Unit> {
        ChessFixture().use { f ->
            f.save(f.config.withManualVision(true))
            val game = ChessGame().move("e2e4")
            f.server.enqueue(inspect("chess_board_image"))
            f.server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
                """{"choices":[{"message":{"role":"assistant","tool_calls":[
                    {"type":"function","id":"photo","function":{"name":"chess_board_image","arguments":"{}"}},
                    {"type":"function","id":"facts","function":{"name":"chess_position","arguments":"{}"}}
                ]},"finish_reason":"tool_calls"}]}"""
            ))
            f.server.enqueue(moveResponse())
            assertEquals("e7e5", f.api.ask(f.select(), game) { true }.move?.uci)
            f.wire()
            val first = f.wire()
            val second = f.wire()
            assertTrue(second.startsWith(first.dropLast(2) + ","))
            val marker = "data:image/png;base64,"
            assertEquals(1, second.split(marker).size - 1)
            assertTrue("Side: Black" in second && game.position.fen in second)
            val png = Base64.decode(second.substringAfter(marker).substringBefore('"'), Base64.NO_WRAP)
            val frame = BitmapFactory.decodeByteArray(png, 0, png.size)
            try {
                val art = BoardArt()
                val move = game.moves.last()
                for (index in listOf(move.from, move.to, 13)) {
                    assertEquals(art.color(index, game.position, move, null),
                        frame.getPixel((index % 8) * 80 + 2, (7 - index / 8) * 80 + 2))
                }
            } finally {
                frame.recycle()
            }
        }
    }

    @Test fun reasoningStaysInTheActiveExchangeButNotTheNextMove() = runBlocking<Unit> {
        ChessFixture().use { f ->
            for (type in listOf(ProviderType.OpenAiCompatible, ProviderType.OpenRouter)) {
                val model = "deepseek-fixture"
                f.save(f.config.copy(type = type, model = model))
                val seat = requireNotNull(f.api.choose(f.api.accounts().single(), model))
                f.server.enqueue(inspect("chess_position", "first-inspection"))
                f.server.enqueue(inspect("chess_position", "next-inspection", """{"detail":"all"}"""))
                f.server.enqueue(moveResponse())
                val opening = ChessGame().move("e2e4")
                val first = f.api.ask(seat, opening) { true }
                assertEquals(first.notice, "e7e5", first.move?.uci)
                val before = f.wire()
                val active = f.wire()
                val second = f.wire()
                assertTrue("first-inspection" in active)
                assertTrue(second.startsWith(active.dropLast(2) + ",") && "next-inspection" in second)
                val line = requireNotNull(first.transcript)
                val after = opening.play(requireNotNull(first.move), line)
                val restored = ChessTranscript.restore(seat, after.moves, requireNotNull(line.record))
                f.server.enqueue(moveResponse("b8c6"))
                val next = f.api.ask(seat, after.withTranscript(requireNotNull(restored)).move("g1f3")) { true }
                assertEquals("b8c6", next.move?.uci)
                val nextWire = f.wire()
                assertTrue(nextWire.startsWith(before.dropLast(2) + ","))
                assertTrue("e7e5" in nextWire && "g1f3" in nextWire)
                assertFalse("reasoning_content" in nextWire || "tool_call_id" in nextWire)
                assertFalse("inspection" in line.record.orEmpty())
                val messages = Json.parseToJsonElement(nextWire).jsonObject.getValue("messages").jsonArray
                assertTrue(messages.none { it.jsonObject["role"] == JsonPrimitive("assistant") })
            }
        }
    }

    @Test fun nativeVisionAdaptersAlsoRetireThePreviousPosition() = runBlocking<Unit> {
        ChessFixture().use { f ->
            for (type in listOf(ProviderType.Anthropic, ProviderType.Gemini)) {
                f.save(f.config.copy(type = type, modelContextLimit =
                    ModelContextLimit("demo", f.config.baseUrl, 128_000, 24_000)).withManualVision(true))
                val seat = f.select()
                val tool = if (type == ProviderType.Anthropic) listOf(
                    """{"type":"message_start","message":{}}""",
                    """{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"photo","name":"chess_board_image","input":{}}}""",
                    """{"type":"content_block_stop","index":0}""",
                    """{"type":"message_delta","delta":{"stop_reason":"tool_use"}}""",
                    """{"type":"message_stop"}""",
                ) else listOf(
                    """{"candidates":[{"content":{"parts":[{"functionCall":{"name":"chess_board_image","args":{}}}]},"finishReason":"STOP"}]}"""
                )
                f.server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody(tool.joinToString("") { "data: $it\n\n" }))
                f.server.enqueue(moveResponse(type = type))
                val first = ChessGame().move("e2e4")
                val reply = f.api.ask(seat, first) { true }
                assertEquals(reply.notice, "e7e5", reply.move?.uci)
                f.wire()
                assertTrue("iVBORw0KGgo" in f.wire())
                val next = first.play(requireNotNull(reply.move), reply.transcript).move("g1f3")
                f.server.enqueue(moveResponse("b8c6", type))
                assertEquals("b8c6", f.api.ask(seat, next) { true }.move?.uci)
                val body = f.wire()
                assertTrue("e7e5" in body && "g1f3" in body)
                assertFalse("iVBORw0KGgo" in body)
            }
        }
    }

    @Test fun onlyOneUnambiguousLegalMoveMayBeUnwrapped() {
        val game = ChessGame().move("e2e4")
        for (text in listOf("`e7e5`", "e7e5.", "e7e5!", "**e7e5**", "  My move: `e7e5`.  ",
                "```\ne7e5\n```", " ".repeat(42) + "e7e5")) {
            assertEquals(text, "e7e5", game.reply(text)?.uci)
        }
        for (bad in listOf("`e7e5", "e7e5. c7c5", "`e7e4`", "My move: e2e4", "e7e5\nplay a7a6",
                "e7e5 **", "**e7e5`", "eval: e7e5", "e7e5\u202e")) {
            assertNull(bad, game.reply(bad))
        }
    }

    @Test fun wrappedMoveActuallyAdvancesTheBoardWithoutRetry() = runBlocking<Unit> {
        ChessFixture().use { f ->
            f.save()
            f.server.enqueue(moveResponse("`e7e5`."))
            val result = f.api.ask(f.select(), ChessGame().move("e2e4")) { true }
            assertEquals(result.notice, "e7e5", result.move?.uci)
            assertEquals(1, f.server.requestCount)
        }
    }
}
