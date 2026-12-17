package com.kaiser.rivet.ui.chess

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import com.kaiser.rivet.R
import com.kaiser.rivet.chess.BoardArt
import com.kaiser.rivet.chess.Opponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun ChessMatch(
    state: ChessState, opponent: Opponent, model: ChessViewModel, chat: String, approval: Boolean,
    onChat: () -> Unit, onBack: () -> Unit,
) {
    val line = state.board.game.moves
    val sheet by produceState(ScoreSheet(), line) {
        val previous = value
        value = withContext(Dispatchers.Default) { previous.after(line) }
    }
    val rival = remember(opponent, state.accounts) { chessOpponentTitle(opponent, state.accounts).first }
    var panel by remember { mutableStateOf<MatchPanel?>(null) }
    val open: (MatchPanel) -> Unit = { panel = it }
    val white = state.board.game.position.white
    val header = @Composable { GameHeader(state, model, chat, onChat, onBack, open) }
    val top = @Composable { PlayerBar(rival, !white && state.playing, false, sheet.takenByBlack, -sheet.whiteLead) }
    val bottom = @Composable { PlayerBar("You", white && state.playing, true, sheet.takenByWhite, sheet.whiteLead) }
    val controls = @Composable { TurnControl(state, model, approval, open) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= maxHeight + 224.dp || (maxHeight < 320.dp && maxWidth >= 415.dp)) {
            // Never put the board in a scroll container. Short windows can scroll the rail.
            val boardSize = minOf(maxHeight, maxWidth - 224.dp)
            val short = maxHeight < 300.dp || LocalDensity.current.fontScale > 1.3f
            val railWidth = (maxWidth - boardSize).coerceAtMost(460.dp)
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center) {
                Box(Modifier.size(boardSize)) { ChessBoard(state) { model.tap(it) } }
                val rail = Modifier.width(railWidth)
                if (short) {
                    Column(rail.verticalScroll(rememberScrollState())) {
                        header()
                        top()
                        bottom()
                        controls()
                    }
                } else {
                    Column(rail.fillMaxHeight()) {
                        header()
                        top()
                        RailMoves(sheet.moves, Modifier.weight(1f).fillMaxWidth())
                        bottom()
                        controls()
                    }
                }
            }
        } else {
            val showMoves = maxHeight >= maxWidth + 256.dp
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                header()
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val size = minOf(maxWidth, (maxHeight - 96.dp).coerceAtLeast(1.dp))
                    Column(Modifier.width(maxOf(size, minOf(maxWidth, 280.dp))),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        top()
                        Box(Modifier.size(size)) { ChessBoard(state) { model.tap(it) } }
                        bottom()
                    }
                }
                if (showMoves) MoveStrip(sheet.moves, open)
                controls()
            }
        }
    }
    MatchDialogs(panel, state, sheet, model) { panel = null }
}

@Composable
private fun GameHeader(
    state: ChessState, model: ChessViewModel, chat: String, onChat: () -> Unit,
    onBack: () -> Unit, open: (MatchPanel) -> Unit,
) {
    var more by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), "Back") }
        Text("Chess", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (chat != "Back to chat") TextButton(onClick = onChat, modifier = Modifier.widthIn(max = 156.dp)) {
            Text(chat, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box {
            IconButton(onClick = { more = true }) {
                Icon(painterResource(R.drawable.ic_more), "Game options")
            }
            DropdownMenu(expanded = more, onDismissRequest = { more = false }, shape = RoundedCornerShape(18.dp)) {
                DropdownMenuItem(text = { Text("Switch opponent") }, enabled = state.canSwitch,
                    onClick = { more = false; model.changeOpponent() })
                DropdownMenuItem(text = { Text("Position") }, onClick = { more = false; open(MatchPanel.Position) })
                DropdownMenuItem(text = { Text("New game") }, onClick = { more = false; open(MatchPanel.New) })
                if (state.playing) DropdownMenuItem(
                    text = { Text("Resign", color = MaterialTheme.colorScheme.error) },
                    onClick = { more = false; open(MatchPanel.Resign) })
                if (chat == "Back to chat") {
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text(chat) }, onClick = { more = false; onChat() })
                }
            }
        }
    }
}

@Composable
private fun PlayerBar(name: String, active: Boolean, white: Boolean, captures: List<Char>, advantage: Int) {
    val accent by animateColorAsState(
        if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        label = "Side to move"
    )
    val art = remember { BoardArt() }
    Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(23.dp).background(if (white) Color(0xfffffcf4)
            else Color(0xff7590aa), CircleShape)) {
            Canvas(Modifier.fillMaxSize().semantics { contentDescription = if (white) "White" else "Black" }) {
                drawIntoCanvas {
                    val canvas = it.nativeCanvas
                    canvas.save()
                    canvas.scale(size.width / 40f, size.height / 40f)
                    art.piece(canvas, if (white) 'K' else 'k')
                    canvas.restore()
                }
            }
        }
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        if (captures.isNotEmpty()) {
            val spoken = captures.joinToString(", ") { pieceName(it) }
            Canvas(Modifier.width((minOf(18 + captures.size * 9, 108)).dp).height(23.dp)
                .background(if (white) Color(0xffb8cde0) else Color(0xff56718b), RoundedCornerShape(6.dp))
                .padding(horizontal = 3.dp, vertical = 1.dp)
                .semantics { contentDescription = "Captured: $spoken" }) {
                drawIntoCanvas {
                    val canvas = it.nativeCanvas
                    val step = (size.width - size.height) / (captures.size - 1).coerceAtLeast(1)
                    captures.forEachIndexed { i, piece ->
                        canvas.save()
                        canvas.translate(i * step, 0f)
                        canvas.scale(size.height / 40f, size.height / 40f)
                        art.piece(canvas, piece)
                        canvas.restore()
                    }
                }
            }
        }
        if (advantage > 0) Text("+$advantage", style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.size(7.dp).background(accent, CircleShape))
    }
}

@Composable
private fun MoveStrip(moves: List<String>, open: (MatchPanel) -> Unit) {
    val scroll = rememberLazyListState()
    LaunchedEffect(moves.size) {
        if (moves.isNotEmpty()) scroll.scrollToItem(moves.lastIndex)
    }
    LazyRow(Modifier.widthIn(max = 720.dp).height(48.dp).fillMaxWidth().padding(horizontal = 12.dp), state = scroll,
        verticalAlignment = Alignment.CenterVertically) {
        itemsIndexed(moves) { index, move ->
            if (index % 2 == 0) Text("${index / 2 + 1}.", color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = { open(MatchPanel.Moves) }) {
                Text(move, color = if (index == moves.lastIndex) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun TurnControl(state: ChessState, model: ChessViewModel, approval: Boolean, open: (MatchPanel) -> Unit) {
    val board = state.board
    val position = board.game.position
    val status = when {
        board.end != null && !state.asking -> board.end
        state.canAsk && approval -> "Review the pending task first."
        state.canAsk -> state.notice ?: "Black to move"
        position.white -> if (position.check) "You're in check" else "White to move"
        position.check -> "Black is in check"
        else -> "Black to move"
    }
    Row(Modifier.widthIn(max = 720.dp).fillMaxWidth().heightIn(min = 68.dp)
        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).semantics { if (!state.asking) liveRegion = LiveRegionMode.Polite }) {
            if (state.asking) ThinkingClock(state.thinkingSince, state.requestNumber)
            else Column {
                Text(status, style = MaterialTheme.typography.bodyMedium)
                if (position.white && board.end == null) state.notice?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        when {
            state.asking -> TextButton(onClick = model::stop) { Text("Cancel") }
            state.canAsk -> Button(onClick = { model.ask(state) { true } }, enabled = !approval) { Text("Retry") }
            board.end != null -> TextButton(onClick = { open(MatchPanel.New) }) { Text("New game") }
        }
        IconButton(onClick = { open(MatchPanel.Moves) }) {
            val tint = MaterialTheme.colorScheme.onSurface
            Canvas(Modifier.size(24.dp).semantics { contentDescription = "Move list" }) {
                for (y in listOf(6f, 12f, 18f)) {
                    drawCircle(tint, 1.4.dp.toPx(), Offset(4.dp.toPx(), y.dp.toPx()))
                    drawLine(tint, Offset(9.dp.toPx(), y.dp.toPx()), Offset(20.dp.toPx(), y.dp.toPx()),
                        strokeWidth = 1.9.dp.toPx(), cap = StrokeCap.Round)
                }
            }
        }
    }
}

@Composable
private fun ThinkingClock(since: Long?, request: Int) {
    val seconds by produceState(0L, since) {
        if (since == null) return@produceState
        while (true) {
            value = (SystemClock.elapsedRealtime() - since).coerceAtLeast(0) / 1000
            delay(1000)
        }
    }
    val progress = if (request == 0) "Connecting…" else "Request $request"
    Text("Thinking · ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')} · $progress",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
}
