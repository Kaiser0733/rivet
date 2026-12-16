package com.kaiser.rivet.ui.chess

import android.app.Application
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kaiser.rivet.R
import com.kaiser.rivet.chat.StoredProviderRuntimeSource
import com.kaiser.rivet.chess.ApiOpponent
import com.kaiser.rivet.chess.BoardCommand
import com.kaiser.rivet.chess.BoardCommands
import com.kaiser.rivet.chess.Position
import com.kaiser.rivet.chess.ChessAccount
import com.kaiser.rivet.chess.MAX_API_MOVES
import com.kaiser.rivet.chess.Opponent
import com.kaiser.rivet.chess.validModelId
import com.kaiser.rivet.ui.RivetOutlinedButton
import com.kaiser.rivet.ui.RivetPageHeader
import com.kaiser.rivet.ui.UtilityRow
import java.util.concurrent.atomic.AtomicBoolean

@Composable
internal fun ChessRoute(running: Boolean, approval: Boolean, canSend: () -> Boolean,
                        onChat: () -> Unit, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val model = viewModel<ChessViewModel> {
        ChessViewModel(createSavedStateHandle(), ApiOpponent(StoredProviderRuntimeSource(app)))
    }
    ChessScreen(model, running, approval, canSend, onChat, onBack)
}

@Composable
internal fun ChessScreen(model: ChessViewModel, running: Boolean, approval: Boolean,
                         canSend: () -> Boolean, onChat: () -> Unit, onBack: () -> Unit) {
    val state by model.state.collectAsState()
    val visible = remember(model) { AtomicBoolean() }
    LifecycleResumeEffect(model) {
        visible.set(true)
        model.open()
        onPauseOrDispose {
            visible.set(false)
            model.stop()
        }
    }
    LaunchedEffect(approval) {
        if (approval && model.state.value.asking) model.stop()
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.statusBarsPadding().navigationBarsPadding().imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { RivetPageHeader("Chess", onBack) }
                TextButton(onClick = onChat) {
                    Text(when {
                        approval -> "Review approval"
                        running -> "Return to task"
                        else -> "Back to chat"
                    })
                }
            }
            val opponent = state.opponent
            if (opponent == null) OpponentPicker(state, model)
            else GamePanel(state, opponent, model, approval) {
                model.ask(state) { visible.get() && canSend() }
            }
        }
    }
}

@Composable
private fun OpponentPicker(state: ChessState, model: ChessViewModel) {
    var expanded by remember(state.accounts) { mutableStateOf<ChessAccount?>(null) }
    var query by remember(expanded) { mutableStateOf("") }
    val titles = remember(state.accounts) { chessAccountTitles(state.accounts) }
    LazyColumn(Modifier.widthIn(max = 600.dp).fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Choose an opponent", style = MaterialTheme.typography.titleLarge)
                Text("You play White. Rivet sends the position only when you ask for a move.", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        state.notice?.let { item { Text(it, color = MaterialTheme.colorScheme.primary) } }
        if (state.busy) item { Text("Loading saved APIs…") }
        else if (state.accounts.isEmpty()) item {
            Text("Add an API key in Settings to play. ChatGPT plans and local models aren't used here.")
            RivetOutlinedButton(onClick = model::open) { Text("Refresh") }
        }
        else for ((index, account) in state.accounts.withIndex()) {
            val open = expanded == account
            item {
                Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    val count = account.models.size
                    UtilityRow(R.drawable.ic_models, titles[index],
                        when {
                            open -> "Hide models"
                            count == 0 -> "Enter a model ID"
                            count == 1 -> "1 saved model"
                            else -> "$count saved models"
                        },
                        modifier = Modifier.padding(horizontal = 8.dp), divider = false,
                        enabled = !state.busy,
                        trailingIcon = if (open) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right,
                        onClick = { expanded = if (open) null else account })
                }
            }
            if (!open) continue
            item {
                OutlinedTextField(query, onValueChange = { if (it.length <= 200) query = it },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search or enter a model ID") })
            }
            if (validModelId(query) && query !in account.models) item {
                RivetOutlinedButton(onClick = { model.choose(account, query) }, enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth()) { Text("Use entered ID") }
            }
            val models = chessModelTitles(account.models)
            val matching = account.models.withIndex().filter { (i, id) ->
                id.contains(query, ignoreCase = true) || models[i].contains(query, ignoreCase = true)
            }
            itemsIndexed(matching) { _, (i, id) ->
                RivetOutlinedButton(onClick = { model.choose(account, id) }, enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth()) { Text(models[i]) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GamePanel(state: ChessState, opponent: Opponent, model: ChessViewModel,
                      approval: Boolean, ask: () -> Unit) {
    val board = state.board
    val position = board.game.position
    var reset by remember { mutableStateOf(false) }
    var inspect by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    val (modelTitle, providerTitle) = remember(opponent, state.accounts) { chessOpponentTitle(opponent, state.accounts) }
    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState())
        .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val status = when {
            state.asking -> "Waiting for Black"
            board.end != null -> board.end
            position.white -> if (position.check) "You're in check" else "White to move"
            position.check -> "Black is in check"
            else -> "Black to move"
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(status, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(12.dp)) {
                Text("Move ${position.ply / 2 + 1}", Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Box(Modifier.padding(4.dp)) { ChessBoard(state, model::tap) }
        }
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Black · $modelTitle", style = MaterialTheme.typography.titleSmall)
                Text(providerTitle, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                state.notice?.let { notice ->
                    Text(notice, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }
                val sending = state.canAsk || state.asking
                if (sending) {
                    Text("${opponent.rate}. Up to ${opponent.outputLimit} output tokens including reasoning. " +
                        "Each request may be billed.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                when {
                    state.asking -> RivetOutlinedButton(onClick = model::stop, modifier = Modifier.fillMaxWidth()) {
                        Text("Stop chess request")
                    }
                    state.canAsk -> Button(onClick = ask, enabled = !approval, modifier = Modifier.fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)) {
                        Text(when {
                            approval -> "Task approval pending"
                            state.query != null -> "Send ${state.query.query.drop(1)} · New API call"
                            board.attempts > 0 -> "Retry move · New API call"
                            else -> "Ask for one move"
                        })
                    }
                }
                TextButton(onClick = { details = !details }) {
                    Text(if (details) "Hide request details" else "Request details")
                }
                AnimatedVisibility(visible = details) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${board.requests}/$MAX_API_MOVES requests",
                            style = MaterialTheme.typography.bodySmall)
                        if (!sending) Text(opponent.rate, style = MaterialTheme.typography.bodySmall)
                        Text("Fees and shared quota can apply even if stopped.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                HorizontalDivider()
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RivetOutlinedButton(onClick = { inspect = !inspect }) {
                        Text(if (inspect) "Hide position" else "Position")
                    }
                    RivetOutlinedButton(onClick = model::changeOpponent, enabled = state.canSwitch) { Text("Switch API") }
                    TextButton(onClick = { reset = true }, enabled = !state.busy) { Text("New game") }
                }
            }
        }
        AnimatedVisibility(visible = inspect) { PositionDetails(position) }
    }
    if (state.promotion.isNotEmpty()) AlertDialog(
        onDismissRequest = { model.promote(null) },
        title = { Text("Promote pawn") },
        text = { Column {
            for (move in state.promotion) {
                TextButton(onClick = { model.promote(move) }) {
                    Text(pieceName(requireNotNull(move.promotion)).replaceFirstChar { it.uppercase() })
                }
            }
        } },
        confirmButton = { TextButton(onClick = { model.promote(null) }) { Text("Cancel") } },
    )
    if (reset) AlertDialog(
        onDismissRequest = { reset = false },
        title = { Text("Start a new game?") },
        text = { Text("This replaces the board. Earlier API charges still apply.") },
        confirmButton = { TextButton(onClick = { reset = false; model.newGame() }) { Text("Start over") } },
        dismissButton = { TextButton(onClick = { reset = false }) { Text("Cancel") } },
    )
}

@Composable
private fun PositionDetails(position: Position) {
    val commands = remember(position) { BoardCommands(position) }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow) {
        SelectionContainer {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (command in BoardCommand.entries) {
                    Text("${command.label}: ${commands.read(command)}", fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall)
                }
                Text("Threats are attacked pieces of the side to move, not forced losses.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Draws: threefold repetition or 50 moves without a capture or pawn move.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
