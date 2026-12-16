package com.kaiser.rivet.chess

internal enum class BoardCommand(val query: String, val label: String) {
    Fen("?fen", "FEN"),
    Legal("?legal", "Legal"),
    Captures("?captures", "Captures"),
    Threats("?threats", "Threats");

    companion object {
        fun parse(text: String) = if (text.length > 16) null else entries.find { it.query == text.trim() }
    }
}

internal class BoardCommands(private val board: Position) {
    private val captures by lazy {
        board.legal.filter { move ->
            board.squares[move.to] != '.' ||
                board.squares[move.from].lowercaseChar() == 'p' && move.from % 8 != move.to % 8
        }
    }

    private fun moves(list: List<Move>) = list.joinToString(" ") { it.uci }.ifEmpty { "none" }

    fun read(command: BoardCommand): String = when (command) {
        BoardCommand.Fen -> board.fen
        BoardCommand.Legal -> moves(board.legal)
        BoardCommand.Captures -> moves(captures)
        BoardCommand.Threats -> board.threatened.joinToString(" ", transform = ::squareName).ifEmpty { "none" }
    }

    private fun detail(command: BoardCommand): String = when (command) {
        BoardCommand.Fen -> board.squares.indices.filter { board.squares[it] != '.' }
            .joinToString(" ") { "${board.squares[it]}${squareName(it)}" }
        BoardCommand.Legal -> "Checks: " + moves(board.legal.filter { board.play(it).check })
        BoardCommand.Captures -> "Can be recaptured: " + moves(captures.filter { take ->
            board.play(take).legal.any { it.to == take.to }
        })
        BoardCommand.Threats -> "Moves from attacked squares: " + moves(board.legal.filter { it.from in board.threatened })
    }

    fun input(query: BoardCommand?): String = buildString {
        for (command in BoardCommand.entries) {
            if (isNotEmpty()) append('\n')
            append(command.label).append(": ").append(read(command))
        }
        if (query != null) append("\n${query.query}: ").append(detail(query))
    }
}
