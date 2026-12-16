package com.kaiser.rivet.chess

internal class ChessGame(
    val position: Position = Position(),
    val moves: List<Move> = emptyList(),
    val transcript: ChessTranscript? = null,
    private val appearances: Map<String, Int> = mapOf(position.repetitionKey to 1),
) {
    val result: String? = when {
        position.legal.isEmpty() -> when {
            !position.check -> "Stalemate"
            position.white -> "Checkmate · Black wins"
            else -> "Checkmate · You win"
        }
        position.insufficientMaterial() -> "Draw · Not enough material"
        position.quietPlies >= 100 -> "Draw · 50 moves"
        appearances[position.repetitionKey] == 3 -> "Draw · Threefold repetition"
        else -> null
    }

    fun withTranscript(line: ChessTranscript) = ChessGame(position, moves, line, appearances)

    fun withoutTranscript() = if (transcript == null) this else ChessGame(position, moves, null, appearances)

    fun play(move: Move, line: ChessTranscript? = transcript): ChessGame {
        check(result == null)
        val next = position.play(move)
        val key = next.repetitionKey
        return ChessGame(next, moves + move, line, appearances + (key to (appearances.getOrDefault(key, 0) + 1)))
    }

    fun reply(text: String): Move? {
        if (result != null || position.white || text.length > 16) return null
        val uci = text.trim(' ', '\t', '\r', '\n')
        return position.legal.singleOrNull { it.uci == uci }
    }
}
