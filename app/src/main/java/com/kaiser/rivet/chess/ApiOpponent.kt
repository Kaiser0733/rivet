package com.kaiser.rivet.chess

import com.kaiser.rivet.agent.ActionAuthority
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.agent.SpendAccounting
import com.kaiser.rivet.chat.StoredProviderRuntimeSource
import com.kaiser.rivet.chat.apiKeyRoute
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.EndpointCatalog
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.RequestPurpose
import com.kaiser.rivet.provider.SingleReply
import com.kaiser.rivet.provider.inActionScope
import com.kaiser.rivet.provider.providerClient
import com.kaiser.rivet.provider.requestOutputLimit
import com.kaiser.rivet.provider.resolvedMaxOutputTokens
import com.kaiser.rivet.provider.trustedAnthropicModelMetadata
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val REPLY_CAP = 1024
private const val STREAM_CAP = 512 * 1024

internal data class ChessAccount(val pin: ComposerRoutePin, val label: String, val models: List<String>)

internal data class Opponent(
    val route: ComposerRoutePin,
    val typed: Boolean,
    val label: String,
    val rate: String,
    val outputLimit: Int,
)

internal data class MoveReply(val move: Move?, val notice: String, val query: BoardCommand? = null)

private val modelSegment = Regex("[A-Za-z0-9_][A-Za-z0-9_:@.+-]*")

internal fun validModelId(id: String) =
    id.length in 1..200 && id.split('/').all { modelSegment.matches(it) }

private fun ProviderConfig.apiLabel(pin: ComposerRoutePin): String? {
    val url = baseUrl.trim().toHttpUrlOrNull() ?: return null
    if ((!url.isHttps && url.host !in setOf("localhost", "127.0.0.1", "::1")) ||
        url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null ||
        headers.any { it.name.equals("Host", ignoreCase = true) }) return null
    val host = if (url.port == 443 && url.isHttps) url.host else "${url.host}:${url.port}"
    return "${name.take(64).filterNot(Char::isISOControl)} · $host · ${pin.transportFingerprint.take(6)}"
}

private fun ProviderConfig.rate(): String {
    val price = EndpointCatalog.lookup(this)?.pricing ?: return "Price unknown"
    return "Est. $${price.inputPerMillionUsd} in / $${price.outputPerMillionUsd} out per 1M tokens"
}

private fun ProviderConfig.moveBudget(): Int {
    // A completion cap pays for hidden thinking before the first visible square.
    val plain = trustedAnthropicModelMetadata()?.thinkingSupported == false ||
        EndpointCatalog.scope(this) == "openai" && (model.startsWith("gpt-4") || model.startsWith("gpt-3.5"))
    val ceiling = if (plain) 64 else REPLY_CAP
    return minOf(ceiling, requestOutputLimit() ?: ceiling, resolvedMaxOutputTokens() ?: ceiling)
}

private fun ProviderConfig.moveEffort(): ReasoningLevel {
    if (type != ProviderType.OpenAiCompatible) return ReasoningLevel.Default
    val url = baseUrl.trim().toHttpUrlOrNull() ?: return ReasoningLevel.Default
    val meta = url.isHttps && url.host == "api.meta.ai" && url.port == 443 &&
        url.encodedPath.trimEnd('/').removeSuffix("/chat/completions") == "/v1" &&
        (model.startsWith("muse-ember-") || model.startsWith("muse-spark-") || model.startsWith("muse-wonder-"))
    val deepSeek = EndpointCatalog.scope(this) == "deepseek" && !url.encodedPath.startsWith("/anthropic") &&
        (model == "deepseek-flash" || model == "deepseek-v4-pro")
    return if (meta || deepSeek) ReasoningLevel.Low else ReasoningLevel.Default
}

internal fun ChessGame.request(config: ProviderConfig, query: BoardCommand? = null): AgentRequest {
    check(!position.white && result == null)
    val input = BoardCommands(position).input(query) +
        "\nMoves: " + moves.joinToString(" ") { it.uci }
    return AgentRequest(config.model, listOf(AgentMessage.user(input)),
        "Play Black. Threats = your attacked squares with a piece, including attacks by pinned pieces. " +
            "Check for mate, captures and replies. Return one Legal UCI move only. " +
            "If needed, request one detail instead: ?fen (pieces), ?legal (checks), ?captures (recaptures), " +
            "?threats (moves from attacked squares). After a detail, move only.",
        config.moveEffort(), tools = emptyList(), outputLimitOverride = config.moveBudget(), replayReasoning = false,
        purpose = RequestPurpose.Chess)
}

internal class ApiOpponent(
    private val source: StoredProviderRuntimeSource,
    private val client: (ProviderConfig, String) -> ProviderClient = ::providerClient,
) {
    suspend fun accounts(): List<ChessAccount> = source.configs().mapNotNull { config ->
        if (!config.apiKeyRoute()) return@mapNotNull null
        val pin = source.composerRoutePin(config) ?: return@mapNotNull null
        val label = config.apiLabel(pin) ?: return@mapNotNull null
        val models = (listOf(config.model) + config.rememberedModels.keys).distinct()
            .filter { validModelId(it) && it !in config.unavailableModels }
        ChessAccount(pin, label, models)
    }

    suspend fun choose(account: ChessAccount, model: String): Opponent? {
        if (!validModelId(model)) return null
        val route = account.pin.copy(modelId = model)
        val typed = model !in account.models
        val config = source.pinnedApiConfig(route, typed) ?: return null
        if (config.apiLabel(route) != account.label) return null
        return Opponent(route, typed, account.label, config.rate(), config.moveBudget())
    }

    suspend fun ask(opponent: Opponent, game: ChessGame, query: BoardCommand? = null, live: () -> Boolean): MoveReply {
        val changed = MoveReply(null, "API, rate or limit changed. Choose an opponent again.")
        val (route, typed, label, rate, outputLimit) = opponent
        fun current(config: ProviderConfig) = config.apiLabel(route) == label && config.rate() == rate &&
            config.moveBudget() == outputLimit
        val authority = ActionAuthority(live, { source.pinnedApiConfig(route, typed)?.let(::current) == true })
        if (!live()) return changed
        val ready = source.loadPinnedApi(route, typed) ?: return changed
        val config = ready.config
        if (!current(config) || !authority.isLive()) return changed
        val request = game.request(config, query)
        val response = withContext(SingleReply(STREAM_CAP)) {
            client(config, ready.apiKey).inActionScope(authority).streamAgent(request, onDelta = {})
        }
        if (!authority.isLive()) return changed
        if (response.toolCalls.isNotEmpty()) return MoveReply(null, "No legal move received.")
        if (response.text.isBlank()) return MoveReply(null, "The model sent an empty reply.")
        val move = game.reply(response.text)
        val detail = if (query == null) BoardCommand.parse(response.text) else null
        if (move == null && detail == null) return MoveReply(null, "No legal move received.")
        val cost = response.usage?.let {
            it.reportedCostUsd?.takeIf { EndpointCatalog.scope(config) == "openrouter" }
                ?: SpendAccounting.cost(it, EndpointCatalog.lookup(config)?.pricing, config.type)
        }?.takeIf { it.isFinite() && it > 0 }
        val receipt = SpendAccounting.liveLabel(cost)?.let { "Est. $it" } ?: "Cost not confirmed"
        if (detail != null) return MoveReply(null, "Black asked for ${detail.label.lowercase()} · $receipt", detail)
        return MoveReply(move, "Black played ${checkNotNull(move).uci} · $receipt")
    }
}
