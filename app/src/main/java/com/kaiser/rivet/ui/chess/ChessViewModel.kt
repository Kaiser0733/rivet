package com.kaiser.rivet.ui.chess

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chess.ApiOpponent
import com.kaiser.rivet.chess.BoardCommand
import com.kaiser.rivet.chess.ChessAccount
import com.kaiser.rivet.chess.ChessGame
import com.kaiser.rivet.chess.MAX_API_MOVES
import com.kaiser.rivet.chess.Move
import com.kaiser.rivet.chess.Opponent
import com.kaiser.rivet.provider.ProviderError
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class Board(
    val game: ChessGame = ChessGame(),
    val requests: Int = 0,
    val attempts: Int = 0,
) {
    val end = game.result ?: when {
        requests >= MAX_API_MOVES -> "Game request limit reached"
        else -> null
    }

    fun encode() = "$requests:$attempts:" + game.moves.joinToString(" ") { it.uci }

    companion object {
        fun restore(saved: String): Board? = runCatching {
            require(saved.length <= 1300)
            val (count, tries, moves) = saved.split(':', limit = 3)
            val requests = count.toInt()
            val attempts = tries.toInt()
            val line = if (moves.isEmpty()) emptyList() else moves.split(' ')
            require(line.size <= 2 * MAX_API_MOVES && requests in 0..MAX_API_MOVES)
            require(attempts in 0..requests && (line.size % 2 == 1 || attempts == 0))
            val completed = line.size / 2
            require(requests >= completed + attempts && (completed > 0 || requests == attempts))
            val game = line.fold(ChessGame()) { game, move ->
                game.play(game.position.legal.single { it.uci == move })
            }
            Board(game, requests, attempts)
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
    val query: BoardCommand? = null,
) {
    val playing get() = opponent != null && board.end == null
    val asking get() = busy && opponent != null && !board.game.position.white
    val canAsk get() = !busy && playing && !board.game.position.white
    val canSwitch get() = opponent != null && board.end == null && (!busy || asking)
}

internal class ChessViewModel internal constructor(
    private val saved: SavedStateHandle,
    private val api: ApiOpponent,
    private val timeout: Long = 20_000,
) : ViewModel() {
    private val current = MutableStateFlow(ChessState())
    val state = current.asStateFlow()
    private var loaded = false
    private val revision = AtomicLong()
    private var operation: Job? = null
    private var deadline: Job? = null

    fun open() {
        val old = current.value
        if (old.busy || old.opponent != null) return
        val pending = if (loaded) null else saved.get<String>("board")
        work(old) {
            val restored = pending?.let(Board::restore)
            val accounts = try {
                api.accounts()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            old.copy(board = restored ?: old.board, accounts = accounts.orEmpty(), notice = when {
                accounts == null -> "Couldn't load the saved APIs."
                pending == null -> old.notice
                restored == null -> "The saved game was invalid. Starting fresh."
                restored.requests > 0 -> "Restored. Past requests may have been billed."
                else -> null
            })
        }
    }

    fun choose(account: ChessAccount, model: String) {
        val old = current.value
        if (old.busy || account !in old.accounts || old.opponent != null) return
        work(old) {
            val selected = api.choose(account, model)
            if (selected == null) old.copy(accounts = api.accounts(), notice = "That model isn't available. Pick again.")
            else old.copy(opponent = selected, notice = null)
        }
    }

    fun changeOpponent() {
        val old = current.value
        if (!old.canSwitch) return
        retireOperation()
        current.value = old.copy(opponent = null, busy = false, selected = null, promotion = emptyList(),
            notice = if (old.asking) "Request stopped. It may have been billed." else null, query = null)
        open()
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

    private fun play(old: ChessState, move: Move) {
        val start = old.copy(selected = null, promotion = emptyList(), notice = null)
        work(start) {
            start.copy(board = start.board.copy(game = start.board.game.play(move)))
        }
    }

    fun ask(confirmed: ChessState, allowed: () -> Boolean) {
        val opponent = confirmed.opponent ?: return
        if (current.value !== confirmed || !confirmed.canAsk || !allowed()) return
        val board = confirmed.board
        val reserved = confirmed.copy(board = board.copy(requests = board.requests + 1, attempts = board.attempts + 1),
            notice = null, query = null)
        work(reserved, sending = true) { live ->
            val reply = api.ask(opponent, board.game, confirmed.query) { live() && allowed() }
            when {
                !allowed() -> reserved.copy(notice = "Move stopped.")
                reply.query != null && reserved.board.end == null -> reserved.copy(notice = reply.notice, query = reply.query)
                reply.move == null -> reserved.copy(notice = reply.notice)
                else -> reserved.copy(board = reserved.board.copy(game = board.game.play(reply.move), attempts = 0),
                    notice = reply.notice)
            }
        }
    }

    private fun work(start: ChessState, sending: Boolean = false,
                     task: suspend (() -> Boolean) -> ChessState) {
        val id = revision.incrementAndGet()
        current.value = start.copy(busy = true)
        if (sending) saved["board"] = start.board.encode()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val next = try {
                withContext(Dispatchers.IO) { task { revision.get() == id } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                start.copy(notice = if (sending) e.moveFailure() else "Couldn't load the game.")
            }
            if (revision.get() != id) return@launch
            deadline?.cancel()
            deadline = null
            operation = null
            save(next)
        }
        operation = job
        if (sending) deadline = viewModelScope.launch {
            delay(timeout)
            if (revision.get() == id) {
                // The board must become usable even if a transport is late to cancel.
                stopRequest("The request timed out.")
            }
        }
        job.start()
    }

    private fun save(next: ChessState) {
        loaded = true
        saved["board"] = next.board.encode()
        current.value = next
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
        current.value = old.copy(busy = false, selected = null, promotion = emptyList(),
            notice = if (old.asking) notice else old.notice)
    }
}

// A provider's message may echo credentials, request text or private reasoning.
private fun Exception.moveFailure(): String = when (this) {
    is ProviderError.IncompleteGeneration -> if (isLengthCut) "The model hit its output limit before finishing."
        else "The reply ended before the move was complete."
    is ProviderError.OutputLimitExceeded -> "The API rejected the output limit."
    is ProviderError.ResponseTooLarge -> "The reply was too large for a chess move."
    is ProviderError.InvalidResponse -> "Unexpected reply format. No legal move received."
    ProviderError.EmptyResponse -> "The model sent an empty reply."
    is ProviderError.Unauthorized, is ProviderError.Forbidden -> "Access denied. Check the API key and model access."
    is ProviderError.ModelNotFound -> "This model isn't available. Switch API."
    is ProviderError.RateLimited, is ProviderError.ResourceExhausted -> "API rate limit reached. Wait or switch API."
    is ProviderError.UsageLimit -> "API usage limit reached. Switch API or wait for a reset."
    is ProviderError.Network -> "Connection failed. Check your network."
    is ProviderError.Timeout -> "The request timed out."
    is ProviderError.Server -> "API server error (HTTP $status)."
    is ProviderError -> "The API couldn't complete this request. Check the model and settings."
    else -> "Couldn't finish the chess request. Retry or switch API."
}
