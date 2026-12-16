package com.kaiser.rivet.ui.chess

import com.kaiser.rivet.chess.ChessGame
import org.junit.Assert.assertEquals
import org.junit.Test

class ScoreSheetTest {
    private fun game(line: String) = line.split(" ").fold(ChessGame()) { game, move ->
        game.play(game.position.legal.single { it.uci == move })
    }

    @Test fun capturesAndLeadUseRealEnPassantNotOnlyTheDestinationSquare() {
        val ledger = ScoreSheet().after(game("e2e4 a7a6 e4e5 d7d5 e5d6").moves)
        assertEquals(listOf("e4", "a6", "e5", "d5", "exd6"), ledger.moves)
        assertEquals(listOf('p'), ledger.takenByWhite)
        assertEquals(1, ledger.whiteLead)
        val recaptured = ledger.after(game("e2e4 a7a6 e4e5 d7d5 e5d6 c7d6").moves)
        assertEquals(0, recaptured.whiteLead)
        assertEquals(listOf('P'), recaptured.takenByBlack)
    }

    @Test fun promotionChangesMaterialAndNewGameClearsEveryEntry() {
        val game = game("a2a4 b7b5 a4b5 c7c6 b5c6 d7d6 c6c7 a7a6 c7b8q")
        val ledger = ScoreSheet().after(game.moves)
        assertEquals("cxb8=Q", ledger.moves.last())
        assertEquals(listOf('p', 'p', 'n'), ledger.takenByWhite)
        assertEquals(13, ledger.whiteLead)
        assertEquals(emptyList<Char>(), ledger.after(emptyList()).takenByWhite)
        assertEquals(emptyList<String>(), ledger.after(emptyList()).moves)
    }

    @Test fun notationKeepsCastlingAndCheckmate() {
        val castled = game("e2e4 e7e5 g1f3 b8c6 f1b5 a7a6 b5a4 g8f6 e1g1")
        val ledger = ScoreSheet().after(castled.moves)
        assertEquals("O-O", ledger.moves.last())
        assertEquals("Qh4#", ledger.after(game("f2f3 e7e5 g2g4 d8h4").moves).moves.last())
    }
}
