package com.kaiser.rivet.ui.chess

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kaiser.rivet.R
import com.kaiser.rivet.chat.StoredProviderRuntimeSource
import com.kaiser.rivet.chess.ApiOpponent
import com.kaiser.rivet.chess.ChessAccount
import com.kaiser.rivet.chess.validModelId
import com.kaiser.rivet.ui.RivetOutlinedButton
import com.kaiser.rivet.ui.RivetPageHeader
import com.kaiser.rivet.ui.UtilityRow

@Composable
internal fun ChessRoute(running: Boolean, approval: Boolean, canSend: () -> Boolean,
                        onChat: () -> Unit, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val model = viewModel<ChessViewModel> {
        ChessViewModel(createSavedStateHandle(), ApiOpponent(StoredProviderRuntimeSource(app)),
            archive = app.getSharedPreferences("chess-position", android.content.Context.MODE_PRIVATE))
    }
    ChessScreen(model, running, approval, canSend, onChat, onBack)
}

@Composable
internal fun ChessScreen(model: ChessViewModel, running: Boolean, approval: Boolean,
                         canSend: () -> Boolean, onChat: () -> Unit, onBack: () -> Unit) {
    val state by model.state.collectAsState()
    BackHandler(onBack = onBack)
    // The game owns the timed turn, not the visible screen. Keep checking live approvals offscreen.
    SideEffect { model.setUiPermit { !approval && canSend() } }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.open() }
    LaunchedEffect(approval) {
        if (approval && model.state.value.asking) model.stop()
    }
    val chat = when {
        approval -> "Review approval"
        running -> "Return to task"
        else -> "Back to chat"
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.statusBarsPadding().navigationBarsPadding().displayCutoutPadding().imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            val opponent = state.opponent
            if (opponent == null) {
                Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { RivetPageHeader("Chess", onBack) }
                    TextButton(onClick = onChat) { Text(chat) }
                }
                OpponentPicker(state, model)
            } else {
                ChessMatch(state, opponent, model, chat, approval, onChat, onBack)
            }
        }
    }
}

@Composable
private fun OpponentPicker(state: ChessState, model: ChessViewModel) {
    var expanded by remember(state.accounts) { mutableStateOf<ChessAccount?>(null) }
    var query by remember(expanded) { mutableStateOf("") }
    var useDefaultEffort by rememberSaveable { mutableStateOf(false) }
    val titles = remember(state.accounts) { chessAccountTitles(state.accounts) }
    LazyColumn(Modifier.widthIn(max = 600.dp).fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (state.board.game.moves.isEmpty()) "Choose an opponent" else "Switch opponent", style = MaterialTheme.typography.titleLarge)
                Text("You play White. Choose a model to reply automatically after each move. It sees the game, not your chat. API charges may apply.", style = MaterialTheme.typography.bodyMedium,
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
            item {
                Row(Modifier.fillMaxWidth().toggleable(value = useDefaultEffort, role = Role.Switch,
                    onValueChange = { useDefaultEffort = it }).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Use API default effort", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = useDefaultEffort, onCheckedChange = null)
                }
            }
            if (validModelId(query) && query !in account.models) item {
                RivetOutlinedButton(onClick = { model.choose(account, query, useDefaultEffort) }, enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth()) { Text("Use entered ID") }
            }
            val models = chessModelTitles(account.models)
            val matching = account.models.withIndex().filter { (i, id) ->
                id.contains(query, ignoreCase = true) || models[i].contains(query, ignoreCase = true)
            }
            itemsIndexed(matching) { _, (i, id) ->
                RivetOutlinedButton(onClick = { model.choose(account, id, useDefaultEffort) }, enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth()) { Text(models[i]) }
            }
        }
    }
}
