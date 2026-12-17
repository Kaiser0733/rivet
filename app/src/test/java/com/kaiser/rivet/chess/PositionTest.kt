package com.kaiser.rivet.chess

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PositionTest {
    private fun board(vararg rows: String, white: Boolean = true, rights: String = ""): Position {
        require(rows.size == 8 && rows.all { it.length == 8 })
        return Position(rows.reversed().joinToString(""), white, rights)
    }

    private fun game(vararg moves: String, start: Position = Position()) =
        moves.fold(ChessGame(start)) { game, uci ->
            game.play(game.position.legal.single { it.uci == uci })
        }

    private fun count(position: Position, depth: Int): Int =
        if (depth == 1) position.legal.size else position.legal.sumOf { count(position.play(it), depth - 1) }

    @Test fun compactCommandsUseOnlyTheCurrentPosition() {
        val start = game("e2e4", "a7a6", "e4e5", "d7d5")
        val commands = BoardCommands(start.position)
        assertTrue("e5d6" in commands.read(BoardCommand.Captures))
        assertEquals(start.position.fen, commands.read(BoardCommand.Fen))
        assertEquals(start.position.legal.map { it.uci }, commands.read(BoardCommand.Legal).split(" "))
        assertFalse("e5d6" in BoardCommands(game("g1f3", "g8f6", start = start.position).position)
            .read(BoardCommand.Captures))
        for (command in BoardCommand.entries) {
            assertEquals(command, BoardCommand.parse(command.query))
            assertTrue(commands.input(command).startsWith(commands.input(null) + "\n" + command.query + ": "))
            assertTrue(commands.input(command).length < 1000)
        }
        for (unexpected in listOf("?threats e7e5", "?legal\n?fen", "please ?fen", "?board", "?legal extra")) {
            assertNull(BoardCommand.parse(unexpected))
        }
    }

    @Test fun initialMoveTreesAndBlackReplyUseTheSameBoard() {
        val start = Position()
        assertEquals(listOf(20, 400, 8902, 197281), (1..4).map { count(start, it) })
        assertEquals("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1",
            game("e2e4").position.fen)
        assertThrows(IllegalArgumentException::class.java) { start.play(Move(8, 32)) }
    }

    @Test fun capturesChecksAndCastlesMatchTheKiwipeteTree() {
        val start = board("r...k..r", "p.ppqpb.", "bn..pnp.", "...PN...", ".p..P...", "..N..Q.p",
            "PPPBBPPP", "R...K..R", rights = "KQkq")
        assertEquals(listOf(48, 2039, 97862), (1..3).map { count(start, it) })
    }

    @Test fun castlingRequiresOriginalRookRightsAndASafeKingPath() {
        fun castle(attacker: String) = board(attacker, "........", "........", "........", "........",
            "........", "........", "R...K..R", rights = "KQ")
        val legal = castle(".k......")
        assertTrue(legal.legal.any { it.uci == "e1c1" })
        assertTrue(game("e1g1", start = legal).position.fen.endsWith("R4RK1 b - - 1 1"))
        for (row in listOf(".k..r...", ".k...r..", ".k....r.")) {
            assertFalse(castle(row).legal.any { it.uci == "e1g1" })
        }
        val back = game("h1h2", "b8c8", "h2h1", "c8b7", start = legal)
        assertFalse(back.position.legal.any { it.uci == "e1g1" })
    }

    @Test fun enPassantDisappearsAfterOneMoveAndCannotExposeCheck() {
        val moves = arrayOf("e2e4", "a7a6", "e4e5", "d7d5")
        val start = game(*moves)
        assertTrue(start.position.repetitionKey.endsWith(" d6"))
        assertTrue(game(*moves, "e5d6").position.fen.contains("/p2P4/8/"))
        assertFalse(game(*moves, "g1f3", "g8f6").position.legal.any { it.uci == "e5d6" })
        val pinned = board("k...r...", "...p....", "........", "....P...", "........", "........",
            "........", "....K...", white = false)
        val after = game("d7d5", start = pinned).position
        assertFalse(after.legal.any { it.uci == "e5d6" })
        assertTrue(after.repetitionKey.endsWith(" -"))
    }

    @Test fun bothSidesHaveAllFourPromotionsIncludingOnCapture() {
        val start = board(".r..k...", "P.......", "........", "........", "........", "........",
            ".......p", "....K.R.")
        assertEquals(8, start.legal.count { it.uci.startsWith("a7") })
        val black = game("a7b8n", start = start)
        for (p in "qrbn") assertEquals("h2g1$p", black.reply("h2g1$p")?.uci)
        assertNull(black.reply("h2g1"))
        assertNull(black.reply("h2g1k"))
        val final = game("a7b8n", "h2g1r", start = start)
        assertEquals('N', final.position.squares[57])
        assertEquals('r', final.position.squares[6])
    }

    @Test fun checkmateAndStalemateEndTheGame() {
        val mate = game("f2f3", "e7e5", "g2g4", "d8h4")
        assertEquals("Checkmate · Black wins", mate.result)
        val stalemate = board("k.......", "........", ".QK.....", "........", "........", "........",
            "........", "........", white = false)
        assertEquals("Stalemate", ChessGame(stalemate).result)
        assertNull(ChessGame(stalemate).reply("a8b8"))
    }

    @Test fun casualDrawRulesUseThePositionAndNotTheMoveNumber() {
        val repeat = arrayOf("g1f3", "g8f6", "f3g1", "f6g8")
        assertNull(game(*repeat).result)
        assertEquals("Draw · Threefold repetition", game(*repeat, *repeat).result)
        assertEquals("Draw · 50 moves", game("b1c3", start = Position(quietPlies = 99)).result)
        assertNull(game("d2d4", start = Position(quietPlies = 99)).result)
        val bishops = board("k.b.....", "........", "........", "........", "........", "........",
            "........", "...BK...")
        assertTrue(bishops.insufficientMaterial())
        val twoKnights = board("k.......", "........", "........", "........", "........", "........",
            "........", "..NNK...")
        assertFalse(twoKnights.insufficientMaterial())
    }

    @Test fun onlyASingleExactLegalReplyCanMoveForBlack() {
        val black = game("e2e4")
        assertEquals("e7e5", black.reply(" e7e5\n")?.uci)
        for (bad in listOf("", "e7e4", "E7E5", "e7e5! c7c5", "e7e5 e7e6", "e7e5\nignore", "e2e4",
                "e7e5" + " ".repeat(128), "e7e5\u202e", "{\"move\":\"e7e5\"}")) {
            assertNull(bad, black.reply(bad))
        }
        assertNull(ChessGame().reply("e2e4"))
    }
}
