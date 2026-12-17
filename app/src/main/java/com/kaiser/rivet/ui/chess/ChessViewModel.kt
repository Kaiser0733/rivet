package com.kaiser.rivet.ui.chess

import android.content.SharedPreferences
import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.chess.ApiOpponent
import com.kaiser.rivet.chess.ChessAccount
import com.kaiser.rivet.chess.ChessGame
import com.kaiser.rivet.chess.ChessTranscript
import com.kaiser.rivet.chess.Move
import com.kaiser.rivet.chess.Opponent
import com.kaiser.rivet.provider.ProviderError
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

internal data class Board(
    val game: ChessGame = ChessGame(),
    val requests: Int = 0,
    val attempts: Int = 0,
    val resigned: Boolean = false,
) {
    val end = if (resigned) "You resigned" else game.result

    fun encode() = (if (resigned) "R:" else "") +
        "$requests:$attempts:" + game.moves.joinToString(" ") { it.uci }

    companion object {
        fun restore(saved: String): Board? = runCatching {
            require(saved.length <= 100_000)
            val (count, tries, moves) = saved.removePrefix("R:").split(':', limit = 3)
            val requests = count.toInt()
            val attempts = tries.toInt()
            val line = if (moves.isEmpty()) emptyList() else moves.split(' ')
            require(requests in 0 until Int.MAX_VALUE && line.size <= 16_000)
            require(attempts in 0..requests && (line.size % 2 == 1 || attempts == 0))
            val completed = line.size / 2
            require(requests - attempts >= completed && (completed > 0 || requests == attempts))
            val game = line.fold(ChessGame()) { game, move ->
                game.play(game.position.legal.single { it.uci == move })
            }
            Board(game, requests, attempts, saved.startsWith("R:"))
        }.getOrNull()
    }
}

internal data class ChessState(
    val board: Board = Board(),
    val accounts: List<ChessAccount> = emptyList(),
    val opponent: Opponent? = null,
    val selected: Int? = null,
    val promotion: List<Move> = emptyList(),
    val busy: Boolean = false,
    val notice: String? = null,
    val thinkingSince: Long? = null,
    val requestNumber: Int = 0,
) {
    val playing get() = opponent != null && board.end == null
    val asking get() = thinkingSince != null
    val canAsk get() = !busy && playing && !board.game.position.white
    val canSwitch get() = opponent != null && board.end == null && (!busy || asking)
}

internal class ChessViewModel internal constructor(
    private val saved: SavedStateHandle,
    private val api: ApiOpponent,
    private val timeout: Long = 120_000L,
    private val archive: SharedPreferences? = null,
) : ViewModel() {
    private val current = MutableStateFlow(ChessState())
    val state = current.asStateFlow()
    private var loaded = false
    private val revision = AtomicLong()
    private var operation: Job? = null
    private var deadline: Job? = null

    @Volatile private var uiPermit: () -> Boolean = { true }

    fun setUiPermit(allowed: () -> Boolean) {
        uiPermit = allowed
    }

    fun open() {
        val old = current.value
        if (expired(old.thinkingSince)) {
            stopRequest("The request timed out.")
            return
        }
        if (old.busy || old.opponent != null) return
        val handle = saved.get<String>("board")
        val first = !loaded
        work(old) {
            // Black may have played after Android froze the activity's saved state.
            val archived = if (first) archive?.getString("board", null) else null
            val pending = if (first) archived ?: handle else null
            val restored = pending?.let(Board::restore)
                ?: if (archived != null && archived != handle) handle?.let(Board::restore) else null
            val accounts = try {
                api.accounts()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val opponent = if (restored != null && accounts != null && restored.encode() == archived) {
                restoreSeat(accounts)
            } else null
            val record = if (opponent != null) archive?.getString("line", null) else null
            val line = if (restored != null && opponent != null && record != null) {
                ChessTranscript.restore(opponent, restored.game.moves, record)
            } else null
            val board = if (line != null && restored != null) {
                restored.copy(game = restored.game.withTranscript(line))
            } else restored ?: old.board
            old.copy(board = board, accounts = accounts.orEmpty(), opponent = opponent, notice = when {
                accounts == null -> "Couldn't load the saved APIs."
                pending == null -> old.notice
                restored == null -> "The saved game was invalid. Starting fresh."
                record != null && line == null -> "Board restored. The model history starts fresh."
                restored.requests > 0 && opponent == null -> "Game restored."
                else -> null
            })
        }
    }

    private suspend fun restoreSeat(accounts: List<ChessAccount>): Opponent? {
        val seat = archive?.getString("opponent", null) ?: return null
        val route = runCatching { Json.decodeFromString(ComposerRoutePin.serializer(), seat) }.getOrNull() ?: return null
        val account = accounts.singleOrNull { it.pin.copy(modelId = route.modelId) == route } ?: return null
        if (route.modelId !in account.models && archive.getBoolean("typed", false) != true) return null
        return api.choose(account, route.modelId, archive.getBoolean("apiDefaultEffort", false))?.takeIf {
            it.route == route && it.rate == archive.getString("rate", null)
        }
    }

    fun choose(account: ChessAccount, model: String, useDefaultEffort: Boolean = false) {
        val old = current.value
        if (old.busy || account !in old.accounts || old.opponent != null) return
        work(old) {
            val selected = api.choose(account, model, useDefaultEffort)
            if (selected == null) old.copy(accounts = api.accounts(), notice = "That model isn't available. Pick again.")
            else old.copy(opponent = selected, notice = null)
        }
    }

    fun changeOpponent() {
        val old = current.value
        if (!old.canSwitch) return
        retireOperation()
        save(old.copy(opponent = null, busy = false, selected = null, promotion = emptyList(),
            board = old.board.copy(game = old.board.game.withoutTranscript()),
            notice = if (old.asking) "Move cancelled." else null, thinkingSince = null, requestNumber = 0))
        open()
    }

    fun resign() {
        val old = current.value
        if (!old.playing || old.busy && !old.asking) return
        retireOperation()
        save(old.copy(board = old.board.copy(resigned = true, game = old.board.game.withoutTranscript()),
            busy = false, selected = null, promotion = emptyList(), thinkingSince = null, requestNumber = 0, notice = null))
    }

    fun newGame() {
        stop()
        val next = ChessState(opponent = current.value.opponent, accounts = current.value.accounts)
        save(next)
    }

    fun tap(square: Int) {
        val old = current.value
        val position = old.board.game.position
        if (old.busy || !old.playing || !position.white || old.promotion.isNotEmpty()) return
        val moves = position.legal.filter { it.from == old.selected && it.to == square }
        when {
            moves.size > 1 -> current.value = old.copy(promotion = moves)
            moves.size == 1 -> play(old, moves.single())
            else -> current.value = old.copy(selected = square.takeIf { square != old.selected &&
                position.legal.any { it.from == square } })
        }
    }

    fun promote(move: Move?) {
        val old = current.value
        if (move == null) current.value = old.copy(promotion = emptyList())
        else if (!old.busy && move in old.promotion) play(old, move)
    }

    // Only a committed White move starts a turn. Rebinding a screen never posts.
    private fun play(old: ChessState, move: Move) {
        val next = old.copy(board = old.board.copy(game = old.board.game.play(move)),
            selected = null, promotion = emptyList(), notice = null)
        if (next.canAsk && uiPermit()) send(next) { true } else save(next)
    }

    fun ask(confirmed: ChessState, allowed: () -> Boolean) {
        if (current.value !== confirmed || !confirmed.canAsk || !uiPermit() || !allowed()) return
        send(confirmed, allowed)
    }

    private fun send(confirmed: ChessState, allowed: () -> Boolean) {
        val opponent = checkNotNull(confirmed.opponent)
        val board = confirmed.board
        val reserved = confirmed.copy(board = board.copy(requests = board.requests + 1, attempts = board.attempts + 1),
            notice = null)
        work(reserved, sending = true) { live ->
            val reply = api.ask(opponent, board.game, onRequest = { number ->
                current.update { if (it.asking && live()) it.copy(requestNumber = number) else it }
            }) { live() && uiPermit() && allowed() }
            when {
                !uiPermit() || !allowed() -> reserved.copy(notice = "Move cancelled.")
                reply.move == null -> reserved.copy(notice = reply.notice)
                else -> reserved.copy(board = reserved.board.copy(
                    game = board.game.play(reply.move, reply.transcript), attempts = 0))
            }
        }
    }

    // Main-looper delays use uptime. Recheck elapsed time after sleep and before accepting a reply.
    private fun expired(started: Long?) = started != null && SystemClock.elapsedRealtime() - started >= timeout

    private fun work(start: ChessState, sending: Boolean = false,
                     task: suspend (() -> Boolean) -> ChessState) {
        val id = revision.incrementAndGet()
        val started = if (sending) SystemClock.elapsedRealtime() else null
        current.value = start.copy(busy = true, thinkingSince = started, requestNumber = 0)
        if (sending) persist(start)
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val next = try {
                withContext(Dispatchers.IO) { task { revision.get() == id && !expired(started) } }
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
                start.copy(notice = if (sending) "Move cancelled." else "Couldn’t load the game.")
            } catch (e: Exception) {
                start.copy(notice = if (sending) e.moveFailure() else "Couldn't load the game.")
            }
            if (revision.get() != id) return@launch
            deadline?.cancel()
            deadline = null
            operation = null
            save(if (expired(started)) start.copy(notice = "The request timed out.") else next)
        }
        operation = job
        if (started != null) deadline = viewModelScope.launch {
            delay(timeout - (SystemClock.elapsedRealtime() - started))
            if (revision.get() == id) {
                // The board must become usable even if a transport is late to cancel.
                stopRequest("The request timed out.")
            }
        }
        job.start()
    }

    private fun save(next: ChessState) {
        loaded = true
        persist(next)
        current.value = next
    }

    private fun persist(state: ChessState) {
        val moves = state.board.encode()
        saved["board"] = moves
        val player = state.opponent
        archive?.edit()?.putString("board", moves)
            ?.putString("line", state.board.game.transcript?.let { it.record.orEmpty() })
            ?.putString("opponent", player?.let { Json.encodeToString(ComposerRoutePin.serializer(), it.route) })
            ?.putBoolean("typed", player?.typed == true)
            ?.putBoolean("apiDefaultEffort", player?.useDefaultEffort == true)
            ?.putString("rate", player?.rate)
            ?.apply()
    }

    private fun retireOperation() {
        revision.incrementAndGet()
        deadline?.cancel()
        deadline = null
        operation?.cancel()
        operation = null
    }

    fun stop() = stopRequest("Request stopped.")

    private fun stopRequest(notice: String) {
        val old = current.value
        retireOperation()
        current.value = old.copy(busy = false, selected = null, promotion = emptyList(), thinkingSince = null,
            requestNumber = 0, notice = if (old.asking) notice else old.notice)
    }
}

// A provider's message may echo credentials, request text or private reasoning.
private fun Exception.moveFailure(): String = when (this) {
    is ProviderError.IncompleteGeneration -> "The reply ended before the move was complete."
    is ProviderError.ResponseTooLarge -> "The reply was too large."
    is ProviderError.InvalidResponse -> "The reply format didn't contain a legal move."
    ProviderError.EmptyResponse -> "The model sent an empty reply."
    is ProviderError.Unauthorized, is ProviderError.Forbidden -> "Check the API key and model access."
    is ProviderError.ModelNotFound -> "This model isn’t available."
    is ProviderError.RateLimited, is ProviderError.ResourceExhausted -> "The provider’s rate limit was reached."
    is ProviderError.UsageLimit -> "The provider’s usage limit was reached."
    is ProviderError.Network -> "The connection was lost."
    is ProviderError.Timeout -> "The request timed out."
    is ProviderError.Server -> "The provider is unavailable."
    else -> "The model couldn’t complete this move."
}
