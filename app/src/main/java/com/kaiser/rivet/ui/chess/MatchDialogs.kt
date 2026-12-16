package com.kaiser.rivet.ui.chess

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.chess.BoardCommand
import com.kaiser.rivet.chess.BoardCommands
import com.kaiser.rivet.chess.Position

internal enum class MatchPanel { New, Resign, Moves, Position }

@Composable
internal fun MatchDialogs(
    panel: MatchPanel?, state: ChessState, sheet: ScoreSheet, model: ChessViewModel, dismiss: () -> Unit,
) {
    if (state.promotion.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { model.promote(null) },
            title = { Text("Promote pawn") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (move in state.promotion) {
                        TextButton(onClick = { model.promote(move) }) {
                            Text(pieceName(requireNotNull(move.promotion)).replaceFirstChar { it.uppercase() })
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { model.promote(null) }) { Text("Cancel") } },
        )
        return
    }
    when (panel) {
        MatchPanel.New, MatchPanel.Resign -> {
            val resign = panel == MatchPanel.Resign
            AlertDialog(
                onDismissRequest = dismiss,
                title = { Text(if (resign) "Resign this game?" else "Start a new game?") },
                text = { Text(if (resign) "Black wins by resignation." else "This replaces the current game.") },
                confirmButton = {
                    TextButton(onClick = { dismiss(); if (resign) model.resign() else model.newGame() }) {
                        Text(if (resign) "Resign" else "Start over")
                    }
                },
                dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
            )
        }
        MatchPanel.Moves, MatchPanel.Position -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(if (panel == MatchPanel.Moves) "Moves" else "Position") },
            text = {
                if (panel == MatchPanel.Position) PositionDetails(state.board.game.position)
                else MoveList(sheet.moves)
            },
            confirmButton = { TextButton(onClick = dismiss) { Text("Done") } },
        )
        null -> Unit
    }
}

@Composable
internal fun RailMoves(moves: List<String>, modifier: Modifier) {
    Box(modifier.padding(horizontal = 14.dp, vertical = 6.dp)
        .background(MaterialTheme.colorScheme.surfaceContainer, androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
        .padding(horizontal = 14.dp, vertical = 6.dp), contentAlignment = Alignment.TopStart) {
        MoveList(moves)
    }
}

@Composable
private fun MoveList(moves: List<String>) {
    if (moves.isEmpty()) {
        Text("Play your first move as White.")
        return
    }
    val rows = moves.chunked(2)
    val scroll = rememberLazyListState(initialFirstVisibleItemIndex = rows.lastIndex)
    LaunchedEffect(moves.size) { scroll.scrollToItem(rows.lastIndex) }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 720.dp), state = scroll) {
        itemsIndexed(rows) { index, pair ->
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Text("${index + 1}.", Modifier.weight(0.6f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                val accent = MaterialTheme.colorScheme.primary
                val normal = MaterialTheme.colorScheme.onSurface
                Text(pair[0], Modifier.weight(1f), color = if (index * 2 == moves.lastIndex) accent else normal)
                Text(pair.getOrNull(1).orEmpty(), Modifier.weight(1f),
                    color = if (index * 2 + 1 == moves.lastIndex) accent else normal)
            }
        }
    }
}

@Composable
private fun PositionDetails(position: Position) {
    val commands = remember(position) { BoardCommands(position) }
    SelectionContainer {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (command in BoardCommand.entries) {
                Text("${command.label}: ${commands.read(command)}", fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall)
            }
            Text("Threats show attacked pieces, not forced losses.", style = MaterialTheme.typography.bodySmall)
        }
    }
}
