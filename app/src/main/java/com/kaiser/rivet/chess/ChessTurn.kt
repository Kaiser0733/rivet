package com.kaiser.rivet.chess

import android.util.Base64
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.EncodedImage
import com.kaiser.rivet.provider.LimitSource
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.RequestPurpose
import com.kaiser.rivet.provider.VisionCapability
import com.kaiser.rivet.provider.VisionSupport
import com.kaiser.rivet.provider.parseJsonObject
import com.kaiser.rivet.provider.resolveLimits
import com.kaiser.rivet.provider.trustedAnthropicModelMetadata
import com.kaiser.rivet.provider.wireMessages
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val POSITION = "chess_position"
internal const val IMAGE = "chess_board_image"
private const val RULES = "Play Black from the standard starting position. Moves are UCI, White first. " +
    "Use the board tools as needed. Threats are occupied Black squares attacked by White, including pinned pieces. " +
    "Finish with exactly one legal UCI move, for example e7e5. No commentary."

private val positionTool = AgentToolDefinition(POSITION,
    "Inspect the current FEN, side and legal moves. Optionally include captures, threats or both.",
    buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("detail", buildJsonObject {
                put("type", "string")
                put("enum", buildJsonArray { add("overview"); add("captures"); add("threats"); add("all") })
            })
        })
        put("additionalProperties", false)
    })

private val boardTool = AgentToolDefinition(IMAGE, "See the current board, White at the bottom.",
    buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {})
        put("additionalProperties", false)
    })

// Anthropic requires max_tokens. Never synthesize an allowance from a context window.
internal fun ProviderConfig.chessOutputMaximum(): Int? {
    if (type != ProviderType.Anthropic) return null
    return trustedAnthropicModelMetadata()?.maxOutputTokens?.takeIf { it > 0 }
        ?: modelContextLimit?.takeIf { it.model == model && it.baseUrl == baseUrl }
            ?.maxOutputTokens?.takeIf { it > 0 }
        ?: resolveLimits().output?.takeIf {
            it.source in setOf(LimitSource.Provider, LimitSource.Learned, LimitSource.KnownTable)
        }?.tokens
}

private fun Opponent.effort() = if (useDefaultEffort) ReasoningLevel.Default else reasoning

internal fun Opponent.headerKey() = listOf(
    route.providerId, route.modelId, route.transportFingerprint, effort().name, replayReasoning.toString(),
    providerMaximum.toString(), RULES, positionTool.toString(), if (vision) boardTool.toString() else ""
).joinToString("\u0000")

internal fun Position.whiteMove(uci: String) =
    AgentMessage.user("Moves: $uci\nLegal: " + BoardCommands(this).read(BoardCommand.Legal))

private fun Position.picture(last: Move?) =
    EncodedImage("image/png", Base64.encodeToString(ChessBoardImage.png(this, last), Base64.NO_WRAP))

internal fun ChessGame.chessRequest(config: ProviderConfig, opponent: Opponent? = null): AgentRequest {
    check(!position.white && result == null)
    val prior = transcript?.takeIf { it.owner == opponent }
    val vision = opponent?.vision ?: (VisionCapability.assess(config) == VisionSupport.Supported)
    val movesText = if (prior != null) moves.last().uci else moves.joinToString(" ") { it.uci }
    val white = position.whiteMove(movesText)
    return AgentRequest(config.model, prior?.messages.orEmpty() + white, RULES,
        opponent?.effort() ?: config.reasoning, if (vision) listOf(positionTool, boardTool) else listOf(positionTool),
        outputLimitOverride = config.chessOutputMaximum(), replayReasoning = config.model !in config.reasoningReplayBlocked,
        purpose = RequestPurpose.Chess)
}

// With tools, DeepSeek requires full reasoning for every replayed assistant row.
// Send completed plies as game facts instead. Live tool rounds keep their full replies.
internal fun AgentRequest.moveLedger(): AgentRequest {
    var black: String? = null
    val ledger = messages.mapNotNull { row ->
        when {
            row.role == AgentRole.User -> black?.let { row.copy(text = "Black: $it\n${row.text}") } ?: row
            row.role == AgentRole.Assistant && row.toolCalls.isEmpty() -> {
                black = row.text
                null
            }
            else -> null
        }
    }
    return copy(messages = ledger)
}

internal fun Position.read(call: AgentToolCall): AgentToolResult? {
    if (call.arguments.length > 512 || call.id.length !in 1..256 || call.id.isBlank()) return null
    val args = parseJsonObject(call.arguments) ?: return null
    val text = when (call.name) {
        POSITION -> {
            if (args.keys.any { it != "detail" }) return null
            val detail = if ("detail" !in args) "overview"
                else (args["detail"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            if (detail !in setOf("overview", "captures", "threats", "all")) return null
            val commands = BoardCommands(this)
            buildString {
                append("FEN: ").append(fen)
                append("\nSide: ").append(if (white) "White" else "Black")
                append("\nLegal: ").append(commands.read(BoardCommand.Legal))
                if (detail == "all" || detail == "captures") append("\nCaptures: ").append(commands.read(BoardCommand.Captures))
                if (detail == "all" || detail == "threats") append("\nThreats: ").append(commands.read(BoardCommand.Threats))
            }
        }
        IMAGE -> if (args.isEmpty()) "Current board: $fen" else return null
        else -> return null
    }
    return AgentToolResult(call.id, call.name, text)
}

internal fun AgentRequest.inspect(position: Position, response: AgentResponse, last: Move?): AgentRequest? {
    val calls = response.toolCalls
    if (calls.isEmpty() || calls.distinctBy { it.id }.size != calls.size) return null
    if (calls.any { call -> tools.none { it.name == call.name } }) return null
    if (calls.count { it.name == IMAGE } > 1) return null
    val results = calls.map { position.read(it) ?: return null }
    if (results.distinctBy { it.content }.size != results.size) return null
    val assistant = AgentMessage.assistant("", calls, response.transportState, response.reasoning)
    // Renumber reused provider IDs before associating a PNG, never after.
    val line = wireMessages(messages + assistant + AgentMessage.tools(results))
    val receipt = line.last().toolResults.singleOrNull { it.name == IMAGE }
        ?: return copy(messages = line)
    if (chessImages.isNotEmpty()) return copy(messages = line)
    return copy(messages = line, chessImages = mapOf(receipt.callId to position.picture(last)))
}
