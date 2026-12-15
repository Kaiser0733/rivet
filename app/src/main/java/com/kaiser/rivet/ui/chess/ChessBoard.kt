package com.kaiser.rivet.ui.chess

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaiser.rivet.chess.squareName

private val ink = Color(0xff1b2934)
private val ivory = Color(0xfffffcf3)

private fun path(data: String) = PathParser().parsePathString(data).toPath()

private val silhouettes = mapOf(
    'p' to path("M11 32 L12 28 Q17 26 17 19 C10 14 14 7 20 7 C26 7 30 14 23 19 Q23 26 28 28 L29 32 Z"),
    'r' to path("M8 32 L8 28 L12 25 L13 16 L9 13 V6 H14 V10 H18 V6 H22 V10 H26 V6 H31 V13 " +
        "L27 16 L28 25 L32 28 V32 Z"),
    'n' to path("M8 32 L9 28 C10 24 20 23 20 16 L11 21 L6 18 L13 9 L17 8 L17 4 L22 7 " +
        "C32 8 32 24 30 27 L32 32 Z"),
    'b' to path("M8 32 L10 28 Q17 27 17 22 Q6 17 20 5 Q34 17 23 22 Q23 27 30 28 L32 32 Z"),
    'q' to path("M8 32 L10 28 L13 26 L6 10 L15 16 L13 6 L20 14 L27 6 L25 16 L34 10 " +
        "L27 26 L30 28 L32 32 Z"),
    'k' to path("M8 32 L10 27 L13 24 C6 16 7 9 18 14 L18 10 L15 10 V7 H18 V4 H22 V7 H25 " +
        "V10 H22 V14 C33 9 34 16 27 24 L30 27 L32 32 Z"),
)

private val details = mapOf(
    'p' to path("M13 28 H27"),
    'r' to path("M13 16 H27 M12 25 H28"),
    'n' to path("M14 12 H17 M12 27 H29"),
    'b' to path("M24 10 L19 16 M16 22 H24 M12 28 H28"),
    'q' to path("M12 23 H28 M13 26 H27"),
    'k' to path("M13 24 Q20 20 27 24 M11 27 H29 M20 14 V19"),
)

internal fun pieceName(piece: Char) = when (piece.lowercaseChar()) {
    'p' -> "pawn"
    'r' -> "rook"
    'n' -> "knight"
    'b' -> "bishop"
    'q' -> "queen"
    'k' -> "king"
    else -> "empty"
}

@Composable
internal fun ChessBoard(state: ChessState, onSquare: (Int) -> Unit) {
    val board = state.board.game.position
    val last = state.board.game.moves.lastOrNull()
    val targets = board.legal.filter { it.from == state.selected }.map { it.to }
    val enabled = state.playing && !state.busy && board.white
    Column(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp))) {
        for (rank in 7 downTo 0) Row(Modifier.fillMaxWidth().weight(1f)) {
            for (file in 0..7) {
                val index = rank * 8 + file
                val piece = board.squares[index]
                val color = if (piece == '.') "" else if (piece.isUpperCase()) "White " else "Black "
                val target = index in targets
                val dark = (file + rank) % 2 == 0
                val tile = animateColorAsState(when {
                    index == state.selected -> Color(0xfff9ca62)
                    board.check && piece == (if (board.white) 'K' else 'k') -> Color(0xffef9384)
                    index == last?.from || index == last?.to -> if (dark) Color(0xff91c1ee) else Color(0xffc0e1ff)
                    dark -> Color(0xff8098ae)
                    else -> Color(0xffe1eaf2)
                }, label = "Square")
                Box(Modifier.weight(1f).fillMaxHeight().background(tile.value)
                    .semantics {
                        contentDescription = "${squareName(index)} · $color${pieceName(piece)}"
                        selected = index == state.selected
                        when {
                            target -> stateDescription = "Legal destination"
                            board.check && piece == (if (board.white) 'K' else 'k') -> stateDescription = "In check"
                            index == last?.to -> stateDescription = "Last move to ${squareName(index)}"
                            index == last?.from -> stateDescription = "Last move from ${squareName(index)}"
                        }
                    }
                    .clickable(enabled = enabled, role = Role.Button) { onSquare(index) }
                    .drawBehind {
                        if (target) {
                            if (piece == '.') drawCircle(ink.copy(alpha = 0.45f), size.minDimension * 0.13f)
                            else drawCircle(Color(0xffa04a31), size.minDimension * 0.45f, style = Stroke(2.dp.toPx()))
                        }
                        if (piece != '.') {
                            val type = piece.lowercaseChar()
                            scale(size.minDimension / 40f, pivot = Offset.Zero) {
                                val outline = silhouettes.getValue(type)
                                drawPath(outline, if (piece.isUpperCase()) ivory else ink)
                                drawPath(outline, ink, style = Stroke(1.7f, join = StrokeJoin.Round))
                                drawPath(details.getValue(type), if (piece.isUpperCase()) ink else ivory,
                                    style = Stroke(1.6f))
                            }
                        }
                    }) {
                    val label = ink.copy(alpha = 0.85f)
                    if (file == 0) Text("${rank + 1}", Modifier.padding(start = 1.dp), color = label,
                        fontSize = 9.sp, lineHeight = 10.sp)
                    if (rank == 0) Text("${'a' + file}", Modifier.align(Alignment.BottomEnd).padding(end = 2.dp),
                        color = label, fontSize = 9.sp, lineHeight = 10.sp)
                }
            }
        }
    }
}
