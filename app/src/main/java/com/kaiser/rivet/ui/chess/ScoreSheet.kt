package com.kaiser.rivet.ui.chess

import com.kaiser.rivet.chess.Move
import com.kaiser.rivet.chess.Position
import com.kaiser.rivet.chess.squareName
import kotlin.math.abs

// Only reconstruct from legal local moves. Counting missing pieces loses en passant and
// promoted pieces; material advantage instead uses the pieces actually still on the board.
internal data class ScoreSheet(
    val moves: List<String> = emptyList(),
    val takenByWhite: List<Char> = emptyList(),
    val takenByBlack: List<Char> = emptyList(),
    val whiteLead: Int = 0,
    private val line: List<Move> = emptyList(),
    private val last: Position = Position(),
) {
    fun after(history: List<Move>): ScoreSheet {
        if (line.size > history.size || history.subList(0, line.size) != line) {
            return ScoreSheet().after(history)
        }
        var position = last
        val white = takenByWhite.toMutableList()
        val black = takenByBlack.toMutableList()
        val notation = moves.toMutableList()
        for (move in history.drop(line.size)) {
            val piece = position.squares[move.from]
            val victim = when {
                position.squares[move.to] != '.' -> position.squares[move.to]
                piece.lowercaseChar() == 'p' && move.from % 8 != move.to % 8 ->
                    position.squares[move.to + if (position.white) -8 else 8]
                else -> null
            }
            if (victim != null) (if (position.white) white else black).add(victim)
            val next = position.play(move)
            notation.add(position.notation(move, piece, victim != null, next))
            position = next
        }
        val lead = position.squares.fold(0) { total, piece ->
            total + if (piece.isUpperCase()) value(piece) else -value(piece)
        }
        return ScoreSheet(notation, white.sortedBy(::value), black.sortedBy(::value), lead, history, position)
    }
}

private fun value(piece: Char) = when (piece.lowercaseChar()) {
    'q' -> 9
    'r' -> 5
    'b', 'n' -> 3
    'p' -> 1
    else -> 0
}

private fun Position.notation(move: Move, piece: Char, capture: Boolean, next: Position) = buildString {
    val start = squareName(move.from)
    when {
        piece.lowercaseChar() == 'k' && abs(move.to - move.from) == 2 ->
            append(if (move.to > move.from) "O-O" else "O-O-O")
        else -> {
            if (piece.lowercaseChar() == 'p') {
                if (capture) append(start.first())
            } else {
                append(piece.uppercaseChar())
                val others = legal.filter { it.from != move.from && it.to == move.to && squares[it.from] == piece }
                if (others.isNotEmpty()) {
                    when {
                        others.none { it.from % 8 == move.from % 8 } -> append(start.first())
                        others.none { it.from / 8 == move.from / 8 } -> append(start.last())
                        else -> append(start)
                    }
                }
            }
            if (capture) append('x')
            append(squareName(move.to))
            move.promotion?.let { append('=').append(it.uppercaseChar()) }
        }
    }
    if (next.check) append(if (next.legal.isEmpty()) '#' else '+')
}
