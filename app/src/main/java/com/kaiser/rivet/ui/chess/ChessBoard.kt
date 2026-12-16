package com.kaiser.rivet.ui.chess

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import com.kaiser.rivet.chess.BoardArt
import com.kaiser.rivet.chess.squareName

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
    val targets = remember(board, state.selected) {
        board.legal.filter { it.from == state.selected }.map { it.to }
    }
    val art = remember { BoardArt() }
    val enabled = state.playing && !state.busy && board.white && state.promotion.isEmpty()
    // Files always go a..h from the left for White, independent of the UI locale.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.fillMaxWidth().aspectRatio(1f).testTag("chess.board")) {
            for (rank in 7 downTo 0) Row(Modifier.fillMaxWidth().weight(1f)) {
                for (file in 0..7) {
                    val index = rank * 8 + file
                    val piece = board.squares[index]
                    val color = if (piece == '.') "" else if (piece.isUpperCase()) "White " else "Black "
                    val target = index in targets
                    val tile = animateColorAsState(
                        Color(art.color(index, board, last, state.selected)),
                        animationSpec = tween(150), label = "Square"
                    )
                    Box(Modifier.weight(1f).fillMaxHeight()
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
                        .drawBehind {
                            drawIntoCanvas {
                                art.square(it.nativeCanvas, size.width, size.height, index, piece, tile.value.toArgb(), target)
                            }
                        }
                        .clickable(enabled = enabled, role = Role.Button) { onSquare(index) })
                }
            }
        }
    }
}
