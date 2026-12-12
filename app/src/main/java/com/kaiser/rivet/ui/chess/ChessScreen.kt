package com.kaiser.rivet.ui.chess

import android.app.Application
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kaiser.rivet.R
import com.kaiser.rivet.chat.StoredProviderRuntimeSource
import com.kaiser.rivet.chess.ApiOpponent
import com.kaiser.rivet.chess.ChessAccount
import com.kaiser.rivet.chess.MAX_API_MOVES
import com.kaiser.rivet.chess.Opponent
import com.kaiser.rivet.chess.REPLY_CAP
import com.kaiser.rivet.chess.validModelId
import com.kaiser.rivet.ui.RivetOutlinedButton
import com.kaiser.rivet.ui.RivetPageHeader
import com.kaiser.rivet.ui.UtilityRow
import com.kaiser.rivet.ui.chat.displaySafeText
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
    LazyColumn(Modifier.widthIn(max = 520.dp).fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text("Choose an opponent", style = MaterialTheme.typography.titleLarge) }
        item { Text("You play White. Only the board and legal moves go to the API. Nothing is sent until you ask.",
            style = MaterialTheme.typography.bodyMedium) }
        state.notice?.let { item { Text(it, color = MaterialTheme.colorScheme.primary) } }
        if (state.busy) item { Text("Loading saved APIs…") }
        else if (state.accounts.isEmpty()) item {
            Text("Add an API key in Settings to play. ChatGPT plans and local models aren't used here.")
            RivetOutlinedButton(onClick = model::open) { Text("Refresh") }
        }
        else for (account in state.accounts) {
            item {
                UtilityRow(R.drawable.ic_models, displaySafeText(account.label),
                    if (expanded == account) "Hide models" else "Choose model",
                    trailingIcon = if (expanded == account) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right,
                    onClick = { expanded = if (expanded == account) null else account })
            }
            if (expanded != account) continue
            item {
                OutlinedTextField(query, onValueChange = { if (it.length <= 200) query = it },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search or enter a model ID") })
            }
            if (validModelId(query) && query !in account.models) item {
                RivetOutlinedButton(onClick = { model.choose(account, query) }) { Text("Use $query") }
            }
            items(account.models.filter { it.contains(query, ignoreCase = true) }) { id ->
                RivetOutlinedButton(onClick = { model.choose(account, id) }, modifier = Modifier.fillMaxWidth()) {
                    Text(id)
                }
            }
        }
    }
}

@Composable
private fun GamePanel(state: ChessState, opponent: Opponent, model: ChessViewModel,
                      approval: Boolean, ask: () -> Unit) {
    val board = state.board
    val position = board.game.position
    var reset by remember { mutableStateOf(false) }
    Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState())
        .padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val status = when {
            state.asking -> "Waiting for Black"
            board.end != null -> board.end
            position.white -> if (position.check) "You're in check" else "Your move · White"
            position.check -> "Black is in check"
            else -> "Black to move"
        }
        Text(status, style = MaterialTheme.typography.titleLarge)
        ChessBoard(state, model::tap)
        state.notice?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        Text(opponent.route.modelId, style = MaterialTheme.typography.titleSmall)
        Text(displaySafeText(opponent.label), style = MaterialTheme.typography.bodySmall)
        Text("${opponent.rate} · ${board.requests}/$MAX_API_MOVES requests",
            style = MaterialTheme.typography.bodySmall)
        if (state.canAsk || state.asking || board.attempts != 0) {
            Text("One API call requests up to $REPLY_CAP output tokens. Data and API fees may apply, even if stopped. " +
                "This can share your chat quota.", style = MaterialTheme.typography.bodySmall)
        }
        when {
            state.asking -> RivetOutlinedButton(onClick = model::stop, modifier = Modifier.fillMaxWidth()) {
                Text("Stop chess request")
            }
            state.canAsk -> Button(onClick = ask, enabled = !approval, modifier = Modifier.fillMaxWidth()) {
                Text(when {
                    approval -> "Task approval pending"
                    board.attempts > 0 -> "Retry once · New API call"
                    else -> "Ask for one move"
                })
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = model::changeOpponent, enabled = !state.busy && board.end == null) {
                Text("Switch API")
            }
            TextButton(onClick = { reset = true }, enabled = !state.busy) { Text("New game") }
        }
        Text("Automatic draws: threefold repetition or 50 moves without a capture or pawn move.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
