package com.kaiser.rivet.chess

import android.util.Base64
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentReasoning
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.wireMessages
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Keep the prefs record small. An oversized or obsolete cache must never cost a game.
private const val MAX_RECORD = 512 * 1024

@Serializable
private data class Check(
    val turn: Int,
    val tools: List<AgentToolCall>,
    val signatures: String?,
    val reasoning: AgentReasoning?,
)

@Serializable
private data class Line(
    val seat: String,
    val rounds: Int,
    val checks: List<Check>,
    val digest: String,
)

private fun MessageDigest.finish() = Base64.encodeToString(digest(), Base64.NO_WRAP)

private fun Opponent.seat() = MessageDigest.getInstance("SHA-256").run {
    update(this@seat.headerKey().toByteArray())
    finish()
}

// Only verified text survives a move. A PNG belongs to one position, not the game.
internal class ChessTranscript private constructor(
    val owner: Opponent,
    val messages: List<AgentMessage>,
) {
    constructor(owner: Opponent, request: AgentRequest, move: Move) :
        this(owner, request.messages + AgentMessage.assistant(move.uci))

    val record: String? = encode()

    private fun encode(): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        val checks = mutableListOf<Check>()
        var round = 0
        var size = 0L
        for (row in messages) {
            if (row.reasoning != null || row.transportState != null) return null
            if (row.role == AgentRole.User) round++
            if (row.toolCalls.isNotEmpty()) {
                checks.add(Check(round, row.toolCalls, null, null))
            }
            val bytes = Json.encodeToString(AgentMessage.serializer(), row).toByteArray()
            size += bytes.size
            if (size > MAX_RECORD) return null
            digest.update(bytes)
        }
        val line = Line(owner.seat(), round, checks, digest.finish())
        return Json.encodeToString(Line.serializer(), line).takeIf { it.toByteArray().size <= MAX_RECORD }
    }

    companion object {
        fun restore(owner: Opponent, moves: List<Move>, record: String): ChessTranscript? {
            if (record.length !in 1..MAX_RECORD) return null
            return try {
                val line = Json.decodeFromString(Line.serializer(), record)
                if (line.seat != owner.seat() || line.rounds !in 1..moves.size / 2) return null
                val start = moves.size / 2 - line.rounds
                val rows = mutableListOf<AgentMessage>()
                var position = Position()
                var index = 0
                for (pair in 0 until moves.size / 2) {
                    val ply = pair * 2
                    position = position.play(moves[ply])
                    if (pair >= start) {
                        val uci = if (pair == start) moves.take(ply + 1).joinToString(" ") { it.uci } else moves[ply].uci
                        rows.add(position.whiteMove(uci))
                        while (line.checks.getOrNull(index)?.turn == pair - start + 1) {
                            val check = line.checks[index++]
                            val results = check.tools.map { position.read(it) ?: return null }
                            if (!owner.vision && results.any { it.name == IMAGE }) return null
                            if (check.reasoning != null || check.signatures != null) return null
                            rows.add(AgentMessage.assistant("", check.tools))
                            rows.add(AgentMessage.tools(results))
                        }
                        rows.add(AgentMessage.assistant(moves[ply + 1].uci))
                    }
                    position = position.play(moves[ply + 1])
                }
                if (index != line.checks.size || wireMessages(rows) != rows) return null
                ChessTranscript(owner, rows).takeIf { it.record == record }
            } catch (_: Exception) {
                null
            }
        }
    }
}
