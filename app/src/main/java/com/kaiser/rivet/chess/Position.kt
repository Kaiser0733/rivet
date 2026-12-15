package com.kaiser.rivet.chess

import kotlin.math.abs

internal fun squareName(square: Int) = "${'a' + square % 8}${1 + square / 8}"

internal data class Move(val from: Int, val to: Int, val promotion: Char? = null) {
    val uci get() = squareName(from) + squareName(to) + (promotion?.toString() ?: "")
}

private val diagonals = listOf(1 to 1, 1 to -1, -1 to 1, -1 to -1)
private val ranksAndFiles = listOf(0 to 1, 0 to -1, 1 to 0, -1 to 0)
private val rays = ranksAndFiles + diagonals
private val knightSteps = diagonals.flatMap { (x, y) -> listOf(2 * x to y, x to 2 * y) }

private fun step(from: Int, x: Int, y: Int): Int {
    val file = from % 8 + x
    val rank = from / 8 + y
    return if (file in 0..7 && rank in 0..7) rank * 8 + file else -1
}

private fun Char.belongsTo(white: Boolean) = this != '.' && isUpperCase() == white
private fun Char.forSide(white: Boolean) = if (white) uppercaseChar() else this

// a1 is index zero. Only local, legal moves create new positions; the API never supplies a board.
internal class Position(
    val squares: String = "RNBQKBNRPPPPPPPP" + ".".repeat(32) + "pppppppprnbqkbnr",
    val white: Boolean = true,
    private val rights: String = "KQkq",
    private val enPassant: Int = -1,
    val quietPlies: Int = 0,
    val ply: Int = 0,
) {
    val check by lazy { inCheck(white) }
    val threatened by lazy {
        squares.indices.filter { squares[it].belongsTo(white) && attacked(it, !white) }
    }
    val legal by lazy {
        buildList {
            for (from in squares.indices) {
                val piece = squares[from]
                if (!piece.belongsTo(white)) continue
                when (piece.lowercaseChar()) {
                    'p' -> pawns(from)
                    'n' -> lines(from, knightSteps, single = true)
                    'b' -> lines(from, diagonals)
                    'r' -> lines(from, ranksAndFiles)
                    'q' -> lines(from, rays)
                    'k' -> {
                        lines(from, rays, single = true)
                        castles(from)
                    }
                }
            }
        }.filterNot { moved(it).inCheck(white) }
    }

    private fun MutableList<Move>.pawns(from: Int) {
        fun advance(to: Int) {
            if (to / 8 == 0 || to / 8 == 7) {
                for (piece in "qrbn") add(Move(from, to, piece))
            } else add(Move(from, to))
        }
        val dy = if (white) 1 else -1
        val next = step(from, 0, dy)
        if (next >= 0 && squares[next] == '.') {
            advance(next)
            if (from / 8 == (if (white) 1 else 6) && squares[next + dy * 8] == '.') {
                advance(next + dy * 8)
            }
        }
        for (dx in listOf(-1, 1)) {
            val to = step(from, dx, dy)
            if (to < 0) continue
            val passing = to == enPassant && squares[to] == '.' &&
                squares[to - dy * 8] == 'p'.forSide(!white)
            if (passing || canCapture(to)) advance(to)
        }
    }

    private fun canCapture(to: Int) = squares[to].belongsTo(!white) && squares[to].lowercaseChar() != 'k'

    private fun MutableList<Move>.lines(from: Int, directions: List<Pair<Int, Int>>, single: Boolean = false) {
        for ((dx, dy) in directions) {
            var to = step(from, dx, dy)
            while (to >= 0) {
                if (squares[to] != '.') {
                    if (canCapture(to)) add(Move(from, to))
                    break
                }
                add(Move(from, to))
                if (single) break
                to = step(to, dx, dy)
            }
        }
    }

    private fun MutableList<Move>.castles(from: Int) {
        if (from != (if (white) 4 else 60) || check) return
        for (sign in listOf(-1, 1)) {
            val right = (if (sign > 0) 'k' else 'q').forSide(white)
            val rook = from + (if (sign > 0) 3 else -4)
            if (right !in rights || squares[rook] != 'r'.forSide(white)) continue
            if ((1 until abs(rook - from)).any { squares[from + sign * it] != '.' }) continue
            if (!attacked(from + sign, !white)) add(Move(from, from + 2 * sign))
        }
    }

    private fun inCheck(side: Boolean) = attacked(squares.indexOf('k'.forSide(side)), !side)

    private fun attacked(target: Int, byWhite: Boolean): Boolean {
        for ((x, y) in knightSteps) {
            if (squares.getOrNull(step(target, x, y)) == 'n'.forSide(byWhite)) return true
        }
        for ((x, y) in rays) {
            val diagonal = x != 0 && y != 0
            val adjacent = step(target, x, y)
            var origin = adjacent
            while (origin >= 0 && squares[origin] == '.') origin = step(origin, x, y)
            if (origin < 0 || !squares[origin].belongsTo(byWhite)) continue
            when (squares[origin].lowercaseChar()) {
                'q' -> return true
                'r' -> if (!diagonal) return true
                'b' -> if (diagonal) return true
                'k' -> if (origin == adjacent) return true
                'p' -> if (origin == adjacent && diagonal && y == (if (byWhite) -1 else 1)) return true
            }
        }
        return false
    }

    fun play(move: Move): Position {
        require(move in legal)
        return moved(move)
    }

    private fun moved(move: Move): Position {
        val (from, to, promotion) = move
        val piece = squares[from]
        val pawn = piece.lowercaseChar() == 'p'
        val next = squares.toCharArray()
        next[from] = '.'
        next[to] = promotion?.forSide(white) ?: piece
        if (pawn && to == enPassant) next[to + (if (white) -8 else 8)] = '.'
        if (piece.lowercaseChar() == 'k' && abs(to - from) == 2) {
            val rook = if (to > from) from + 3 else from - 4
            next[(from + to) / 2] = next[rook]
            next[rook] = '.'
        }
        val remaining = rights.filter { right ->
            val king = if (right.isUpperCase()) 4 else 60
            val rook = if (right.lowercaseChar() == 'k') king + 3 else king - 4
            king != from && rook != from && rook != to
        }
        return Position(
            next.concatToString(), !white, remaining,
            if (pawn && abs(to - from) == 16) (from + to) / 2 else -1,
            if (pawn || squares[to] != '.') 0 else quietPlies + 1, ply + 1,
        )
    }

    private fun key(ep: Int): String {
        val pieces = (7 downTo 0).joinToString("/") { rank ->
            buildString {
                var empty = 0
                for (file in 0..7) {
                    val piece = squares[rank * 8 + file]
                    if (piece == '.') empty++ else {
                        if (empty > 0) append(empty)
                        empty = 0
                        append(piece)
                    }
                }
                if (empty > 0) append(empty)
            }
        }
        val turn = if (white) "w" else "b"
        val capture = if (ep < 0) "-" else squareName(ep)
        return "$pieces $turn ${rights.ifEmpty { "-" }} $capture"
    }

    val fen get() = "${key(enPassant)} $quietPlies ${1 + ply / 2}"

    // An en passant target only distinguishes positions if the capture is actually legal.
    val repetitionKey get() = key(if (enPassant >= 0 && legal.any {
        it.to == enPassant && squares[it.from].lowercaseChar() == 'p'
    }) enPassant else -1)

    fun insufficientMaterial(): Boolean {
        val pieces = squares.indices.filter { squares[it] !in ".Kk" }
        if (pieces.size == 1 && squares[pieces.single()] in "Nn") return true
        return pieces.all { squares[it] in "Bb" } && pieces.map { (it / 8 + it % 8) % 2 }.distinct().size <= 1
    }
}
