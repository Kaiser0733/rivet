package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.local.LocalProviderClient
import com.kaiser.rivet.local.LocalRuntime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

@Serializable
data class ModelInfo(
    val id: String,
    val label: String,
    val inputLimitTokens: Int? = null,
    val anthropicMetadata: AnthropicModelMetadata? = null,
    val outputLimitTokens: Int? = null,
    /** null = unknown, true = image input, false = text-only. */
    val supportsVision: Boolean? = null,
    val selectedFromCatalog: Boolean = false,
    val inputModalities: Map<InputModality, Boolean> = emptyMap(),
)

data class TestResult(val ok: Boolean, val message: String)

enum class RequestPurpose { Conversation, Archive, Compaction, Chess, Title }

data class AgentRequest(
    val model: String,
    val messages: List<AgentMessage>,
    val system: String,
    val reasoning: ReasoningLevel,
    val tools: List<AgentToolDefinition>,
    /** A same-turn output-limit retry may clamp the request below the configured cap. */
    val outputLimitOverride: Int? = null,
    /** False after this provider+model refused replayed reasoning. */
    val replayReasoning: Boolean = true,
    /** App-owned. Text may mention the local wire marker without being preassembled. */
    val localWirePrepared: Boolean = false,
    val localExactPrompt: Boolean = false,
    val purpose: RequestPurpose = RequestPurpose.Conversation,
    /** Ephemeral, board-only PNGs. The chat attachment paths are never consulted. */
    internal val chessImages: Map<String, EncodedImage> = emptyMap(),
) {
    // Memoized per exact request instance; excluded from copy()/equals()/hashCode()
    // so compacted or modified requests always recompute.
    @Volatile
    internal var cachedRawTokenEstimate: Long? = null
}

// Chess grows only at the end, including across exchanges that return a board image.
internal fun AgentRequest.wireBody(fields: JsonObject, history: String = "messages"): JsonObject {
    if (purpose != RequestPurpose.Chess) return fields
    return buildJsonObject {
        fields.forEach { (key, value) -> if (key != history) put(key, value) }
        put(history, fields.getValue(history))
    }
}

interface ProviderClient {
    suspend fun listModels(): List<ModelInfo>

    suspend fun testConnection(): TestResult

    suspend fun streamAgent(
        request: AgentRequest,
        onReasoning: (String) -> Unit = {},
        onDelta: (String) -> Unit,
    ): AgentResponse
}

fun providerClient(config: ProviderConfig, apiKey: String): ProviderClient =
    when (config.type) {
        ProviderType.OpenAiCompatible, ProviderType.OpenAi, ProviderType.OpenRouter ->
            OpenAiCompatibleClient(config, apiKey)
        ProviderType.Anthropic -> AnthropicClient(config, apiKey)
        ProviderType.Gemini -> GeminiClient(config, apiKey)
        ProviderType.ChatGptPlan -> ChatGptPlanClient(config, apiKey)
        ProviderType.Local -> {
            val manager = LocalRuntime.models()
            if (manager == null) UnavailableLocalClient else
                LocalProviderClient(config, manager, manager.app)
        }
    }

private object UnavailableLocalClient : ProviderClient {
    private fun unavailable(): Nothing =
        throw ProviderError.ProviderMessage("Local models aren't available in this build.")
    override suspend fun listModels(): List<ModelInfo> = unavailable()
    override suspend fun testConnection(): TestResult = unavailable()
    override suspend fun streamAgent(
        request: AgentRequest,
        onReasoning: (String) -> Unit,
        onDelta: (String) -> Unit,
    ): AgentResponse = unavailable()
}
