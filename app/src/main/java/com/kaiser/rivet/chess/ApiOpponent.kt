package com.kaiser.rivet.chess

import com.kaiser.rivet.agent.ActionAuthority
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.chat.StoredProviderRuntimeSource
import com.kaiser.rivet.chat.apiKeyRoute
import com.kaiser.rivet.provider.EndpointCatalog
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.SingleReply
import com.kaiser.rivet.provider.inActionScope
import com.kaiser.rivet.provider.providerClient
import com.kaiser.rivet.provider.reasoningProvider
import com.kaiser.rivet.provider.MAX_SSE_RESPONSE_BYTES
import com.kaiser.rivet.provider.VisionCapability
import com.kaiser.rivet.provider.VisionSupport
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class ChessAccount(val pin: ComposerRoutePin, val label: String, val models: List<String>)

internal data class Opponent(
    val route: ComposerRoutePin,
    val typed: Boolean,
    val label: String,
    val rate: String,
    val reasoning: ReasoningLevel,
    val vision: Boolean,
    val replayReasoning: Boolean,
    val providerMaximum: Int?,
    val useDefaultEffort: Boolean = false,
)

internal data class MoveReply(val move: Move?, val notice: String, val transcript: ChessTranscript? = null)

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

private fun ProviderConfig.opponent(route: ComposerRoutePin, typed: Boolean, label: String) =
    Opponent(route, typed, label, rate(), reasoning, VisionCapability.assess(this) == VisionSupport.Supported,
        model !in reasoningReplayBlocked, chessOutputMaximum())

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

    suspend fun choose(account: ChessAccount, model: String, useDefaultEffort: Boolean = false): Opponent? {
        if (!validModelId(model)) return null
        val route = account.pin.copy(modelId = model)
        val typed = model !in account.models
        val config = source.pinnedApiConfig(route, typed) ?: return null
        if (config.apiLabel(route) != account.label) return null
        return config.opponent(route, typed, account.label).copy(useDefaultEffort = useDefaultEffort)
    }

    suspend fun ask(
        opponent: Opponent,
        game: ChessGame,
        onRequest: (Int) -> Unit = {},
        live: () -> Boolean,
    ): MoveReply {
        val changed = MoveReply(null, "The opponent’s settings changed; pick the model again.")
        val (route, typed, label) = opponent
        fun current(config: ProviderConfig) = config.apiLabel(route) == label &&
            config.opponent(route, typed, label).copy(useDefaultEffort = opponent.useDefaultEffort) == opponent
        val authority = ActionAuthority(live, { source.pinnedApiConfig(route, typed)?.let(::current) == true })
        if (!live()) return changed
        val ready = source.loadPinnedApi(route, typed) ?: return changed
        val config = ready.config
        if (!current(config) || !authority.isLive()) return changed
        if (config.type == ProviderType.Anthropic && opponent.providerMaximum == null) {
            return MoveReply(null, "Refresh this model’s output range in Providers.")
        }
        val transport = client(config, ready.apiKey).inActionScope(authority)
        val opening = game.chessRequest(config, opponent)
        val ledger = reasoningProvider(config.type, config.model, config.baseUrl) in setOf("deepseek", "openrouter")
        var request = if (ledger) opening.moveLedger() else opening
        val inspected = mutableSetOf<String>()
        var round = 0
        while (true) {
            if (!authority.isLive()) return changed
            onRequest(++round)
            val response = withContext(SingleReply(MAX_SSE_RESPONSE_BYTES)) {
                transport.streamAgent(request, onDelta = {})
            }
            if (!authority.isLive()) return changed
            if (response.toolCalls.isEmpty()) {
                if (response.text.isBlank()) return MoveReply(null, "The model sent an empty reply.")
                val move = game.reply(response.text) ?: return MoveReply(null, "No legal move received.")
                // Signed thought/tool exchanges are indivisible. Never archive half of one.
                val transient = ledger || request.messages.any { it.reasoning != null || it.transportState != null }
                val transcript = ChessTranscript(opponent, if (transient) opening else request, move)
                return MoveReply(move, "Black played ${move.uci}.", transcript)
            }
            request = request.inspect(game.position, response, game.moves.lastOrNull())
                ?: return MoveReply(null, "The model asked for an invalid board detail.")
            // Repeating a query without learning anything new cannot advance an immutable position.
            val facts = request.messages.last().toolResults.map { it.content }
            if (!inspected.addAll(facts)) {
                return MoveReply(null, "The model repeated a board check without playing.")
            }
        }
    }
}
