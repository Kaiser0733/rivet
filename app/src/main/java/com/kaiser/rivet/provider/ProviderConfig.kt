package com.kaiser.rivet.provider

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class ProviderType(val defaultBaseUrl: String) {
    @SerialName("openai_compatible") OpenAiCompatible(""),
    @SerialName("openai") OpenAi("https://api.openai.com/v1"),
    @SerialName("anthropic") Anthropic("https://api.anthropic.com"),
    @SerialName("gemini") Gemini("https://generativelanguage.googleapis.com"),
    @SerialName("openrouter") OpenRouter("https://openrouter.ai/api/v1"),
    @SerialName("chatgpt_plan") ChatGptPlan("https://api.openai.com/v1"),
    /** An installed GGUF run by Rivet's llama.cpp JNI layer. No API key exists. */
    @SerialName("local") Local("local://"),
}

@Serializable
enum class ReasoningLevel(val wireName: String) {
    Default("off"),
    Low("low"),
    Medium("medium"),
    High("high"),
    XHigh("xhigh"),
    Max("max"),
    Ultra("ultra"),
}

val ALL_REASONING_LEVELS: List<ReasoningLevel> = listOf(
    ReasoningLevel.Default,
    ReasoningLevel.Low,
    ReasoningLevel.Medium,
    ReasoningLevel.High,
    ReasoningLevel.XHigh,
    ReasoningLevel.Max,
    ReasoningLevel.Ultra,
)

fun recommendedFallbackReasoning(failed: ReasoningLevel): ReasoningLevel? = when (failed) {
    ReasoningLevel.Ultra -> ReasoningLevel.Max
    ReasoningLevel.XHigh -> ReasoningLevel.Max
    ReasoningLevel.Max -> ReasoningLevel.High
    ReasoningLevel.High -> ReasoningLevel.Medium
    ReasoningLevel.Medium -> ReasoningLevel.Low
    ReasoningLevel.Low -> ReasoningLevel.Default
    ReasoningLevel.Default -> null
}

/** Legacy 256K guess. Kept for decoding old UI/test expectations only. */
const val DEFAULT_CONTEXT_WINDOW_TOKENS = 262_144

@Serializable
data class ProviderHeader(val name: String, val value: String)

@Serializable
enum class LimitKind {
    @SerialName("input_only") InputOnly,
    @SerialName("total_window") TotalWindow,
    @SerialName("unknown") Unknown,
}

@Serializable
data class ModelContextLimit(
    val model: String,
    val baseUrl: String,
    val inputLimitTokens: Int,
    val maxOutputTokens: Int? = null,
    val supportsVision: Boolean? = null,
    /** The field was an input-only cap, not a total window. */
    val inputLimitKind: LimitKind = LimitKind.Unknown,
    /** When this snapshot was fetched, so a newer error can win. */
    val fetchedAt: Long = 0,
    val inputModalities: Map<InputModality, Boolean> = emptyMap(),
)

@Serializable
data class ModelLimitLearning(
    val baseUrl: String = "",
    val contextWindowTokens: Int? = null,
    /** Whether the reported context number covers input only or input plus generation. */
    val contextKind: LimitKind = LimitKind.Unknown,
    val maxOutputTokens: Int? = null,
    val attemptedTokens: Long? = null,
    val observedInputTokens: Long? = null,
    val confirmations: Int = 1,
    val firstSeenAt: Long = 0,
    val lastSeenAt: Long = 0,
    val expiresAt: Long = 0,
)

@Serializable
data class ModelTokenSettings(
    val manualContextWindowTokens: Int? = null,
    val manualMaxOutputTokens: Int? = null,
    val supportsVision: Boolean? = null,
    val inputModalities: Map<InputModality, Boolean> = emptyMap(),
)

@Serializable
data class VisionLearning(
    val baseUrl: String,
    val supportsVision: Boolean,
    val expiresAt: Long,
)

/** A learned ceiling on how many images one request may carry to an endpoint. */
@Serializable
data class ImageCountLearning(
    val baseUrl: String,
    val maxImages: Int,
    val expiresAt: Long,
)

@Serializable
data class AnthropicModelMetadata(
    val model: String,
    val baseUrl: String,
    val maxOutputTokens: Int? = null,
    val thinkingSupported: Boolean? = null,
    val adaptiveThinkingSupported: Boolean? = null,
    val manualThinkingSupported: Boolean? = null,
)

// API keys never live in this structure. ProviderStore encrypts custom
// header values before persisting this otherwise provider-neutral config.
@Serializable
data class ProviderConfig(
    val id: String,
    val type: ProviderType,
    val name: String,
    val baseUrl: String,
    val model: String,
    val reasoning: ReasoningLevel = ReasoningLevel.Default,
    val headers: List<ProviderHeader> = emptyList(),
    val modelContextLimit: ModelContextLimit? = null,
    val anthropicModelMetadata: AnthropicModelMetadata? = null,
    val manualContextWindowTokens: Int? = null,
    val manualMaxOutputTokens: Int? = null,
    val modelTokenSettings: Map<String, ModelTokenSettings> = emptyMap(),
    val modelLimitLearning: Map<String, ModelLimitLearning> = emptyMap(),
    /**
     * Local models only. The smaller of the GGUF training context and the
     * device budget; a manual value cannot raise the native context above it.
     */
    val localContextCeilingTokens: Int? = null,
    val visionLearning: Map<String, VisionLearning> = emptyMap(),
    val imageCountLearning: Map<String, ImageCountLearning> = emptyMap(),
    val rememberedModels: Map<String, ModelInfo> = emptyMap(),
    val unavailableModels: Set<String> = emptySet(),
    val inputLearning: Map<String, Map<InputModality, VisionLearning>> = emptyMap(),
    /** Models that answered a replayed reasoning block with a request error. */
    val reasoningReplayBlocked: Set<String> = emptySet(),
    val chatModelIds: Set<String>? = null,
)

fun parseTokenCount(raw: String): Int? {
    val cleaned = raw.trim().replace(",", "").replace("_", "").replace(" ", "")
    if (cleaned.isEmpty()) return null
    val suffix = cleaned.last().lowercaseChar()
    val multiplier = when (suffix) {
        'k' -> 1024L
        'm' -> 1024L * 1024L
        else -> 1L
    }
    val numberPart = if (multiplier > 1L) cleaned.dropLast(1) else cleaned
    if (numberPart.isEmpty()) return null
    val tokens = if ('.' in numberPart && multiplier > 1L) {
        val d = numberPart.toDoubleOrNull() ?: return null
        if (!d.isFinite() || d <= 0.0) return null
        (d * multiplier).toLong()
    } else {
        val n = numberPart.toLongOrNull() ?: return null
        if (n <= 0L || n > Int.MAX_VALUE / multiplier) return null
        n * multiplier
    }
    return tokens.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()
}

fun ProviderConfig.manualContextWindowForModel(targetModel: String = model): Int? =
    (modelTokenSettings[targetModel]?.manualContextWindowTokens
        ?: manualContextWindowTokens?.takeIf { targetModel == model })
        ?.takeIf { it > 0 }

fun ProviderConfig.detectedContextWindowForModel(targetModel: String = model): Int? =
    modelContextLimit?.takeIf {
        it.model == targetModel && it.baseUrl == baseUrl && it.inputLimitTokens > 0
    }?.inputLimitTokens

fun ProviderConfig.manualMaxOutputForModel(targetModel: String = model): Int? =
    (modelTokenSettings[targetModel]?.manualMaxOutputTokens
        ?: manualMaxOutputTokens?.takeIf { targetModel == model })
        ?.takeIf { it > 0 }

fun ProviderConfig.resolveLimits(
    targetModel: String = model,
    table: KnownModelLimits = KnownModelLimits.bundled,
    now: Long = System.currentTimeMillis(),
): ResolvedModelLimits = ModelLimits.resolve(this, targetModel, table, now)

/**
 * A number the rest of the app may present as measured. Falls back to null
 * for the 32K guess, so the meter and editor never print a default as fact.
 */
fun ProviderConfig.trustedInputLimitTokens(targetModel: String = model): Int? {
    val resolved = resolveLimits(targetModel)
    return resolved.input.tokens.takeIf { resolved.windowKnown }
}

fun ProviderConfig.resolvedContextWindowTokens(targetModel: String = model): Int =
    resolveLimits(targetModel).input.tokens

fun ProviderConfig.resolvedMaxOutputTokens(targetModel: String = model): Int? =
    resolveLimits(targetModel).output?.tokens?.takeIf { it > 0 }

fun ProviderConfig.resolvedManualMaxOutputTokens(targetModel: String = model): Int? =
    manualMaxOutputForModel(targetModel)

internal fun ProviderConfig.manualVisionForModel(targetModel: String = model): Boolean? =
    modelTokenSettings[targetModel]?.supportsVision

internal fun ProviderConfig.manualInput(input: InputModality, targetModel: String = model): Boolean? =
    if (input == InputModality.Image) manualVisionForModel(targetModel)
    else modelTokenSettings[targetModel]?.inputModalities?.get(input)

internal fun ProviderConfig.withManualInput(input: InputModality, value: Boolean?): ProviderConfig {
    if (input == InputModality.Image) return withManualVision(value)
    if (model.isBlank()) return this
    val settings = modelTokenSettings[model] ?: ModelTokenSettings()
    val inputs = if (value == null) settings.inputModalities - input else settings.inputModalities + (input to value)
    return withModelTokenSettings(settings.copy(inputModalities = inputs))
}

internal fun ProviderConfig.withManualVision(supportsVision: Boolean?): ProviderConfig {
    if (model.isBlank()) return this
    val settings = (modelTokenSettings[model] ?: ModelTokenSettings()).copy(supportsVision = supportsVision)
    return withModelTokenSettings(settings)
}

private fun ProviderConfig.withModelTokenSettings(settings: ModelTokenSettings): ProviderConfig = copy(
    modelTokenSettings = if (settings == ModelTokenSettings()) modelTokenSettings - model
    else modelTokenSettings + (model to settings),
)

fun ProviderConfig.withManualContextWindow(tokens: Int?): ProviderConfig {
    val normalized = tokens?.takeIf { it > 0 }
    val config = copy(manualContextWindowTokens = normalized)
    if (model.isBlank()) return config
    val settings = modelTokenSettings[model] ?: ModelTokenSettings()
    return config.withModelTokenSettings(settings.copy(manualContextWindowTokens = normalized))
}

fun ProviderConfig.withManualMaxOutputTokens(tokens: Int?): ProviderConfig {
    val normalized = tokens?.takeIf { it > 0 }
    val config = copy(manualMaxOutputTokens = normalized)
    if (model.isBlank()) return config
    val settings = modelTokenSettings[model] ?: ModelTokenSettings()
    return config.withModelTokenSettings(settings.copy(manualMaxOutputTokens = normalized))
}

internal fun ProviderConfig.openRouterOutputCeiling(targetModel: String = model): Int? {
    if (type != ProviderType.OpenRouter) return null
    val known = trustedInputLimitTokens(targetModel) ?: return null
    val planned = minOf(known, maxOf(2048, minOf(12_000, known / 3)))
    val cap = modelContextLimit?.takeIf { it.model == targetModel && it.baseUrl == baseUrl }
        ?.maxOutputTokens?.takeIf { it > 0 }
    return minOf(planned, cap ?: planned)
}

/** The value to put on the wire, gated by where it came from. */
internal fun ProviderConfig.requestOutputLimit(targetModel: String = model): Int? {
    if (type == ProviderType.OpenRouter && manualMaxOutputForModel(targetModel) == null) {
        return openRouterOutputCeiling(targetModel)
    }
    val output = resolveLimits(targetModel).output ?: return null
    val trusted = output.source == LimitSource.Manual ||
        output.source == LimitSource.Provider ||
        output.source == LimitSource.Learned ||
        output.source == LimitSource.Local
    if (!trusted) return null
    // A generic gateway may reject max_completion_tokens; only a value the
    // user set or an error taught us is worth that risk. Provider lists are
    // sent for the first-party types, where the field is documented.
    if (type == ProviderType.OpenAiCompatible && output.source == LimitSource.Provider) return null
    if (output.source == LimitSource.Manual) {
        // Manual wins for planning, but sending a value the provider has
        // already named as too high can only fail. Clamp the wire value.
        val cap = modelContextLimit?.takeIf { it.model == targetModel && it.baseUrl == baseUrl }
            ?.maxOutputTokens?.takeIf { it > 0 }
            ?: modelLimitLearning[targetModel]?.maxOutputTokens?.takeIf { it > 0 }
            ?: localContextCeilingTokens?.takeIf { type == ProviderType.Local }?.let {
                localOutputCap(it)
            }
        if (cap != null && output.tokens > cap) return cap
    }
    return output.tokens.takeIf { it > 0 }
}

private fun localOutputCap(context: Int): Int = (context / 4).coerceIn(256, 1_024)

internal fun ProviderConfig.trustedAnthropicModelMetadata(): AnthropicModelMetadata? = anthropicModelMetadata?.takeIf {
    type == ProviderType.Anthropic && it.model == model && it.baseUrl == baseUrl
}

fun ProviderConfig.selectListedModel(info: ModelInfo): ProviderConfig {
    val savedManual = modelTokenSettings[info.id]
    val carryFromBlank = model.isBlank() && info.id.isNotBlank()
    val manualContext = savedManual?.manualContextWindowTokens
        ?: manualContextWindowTokens?.takeIf { carryFromBlank || info.id == model }
    val manualMaxOutput = savedManual?.manualMaxOutputTokens
        ?: manualMaxOutputTokens?.takeIf { carryFromBlank || info.id == model }
    val updatedSettings = if (savedManual == null && carryFromBlank &&
        (manualContext != null || manualMaxOutput != null)) {
        modelTokenSettings + (info.id to ModelTokenSettings(manualContext, manualMaxOutput))
    } else modelTokenSettings
    val detectedOutput = info.outputLimitTokens?.takeIf { it > 0 }
        ?: info.anthropicMetadata?.maxOutputTokens?.takeIf { it > 0 }
    val detectedInput = info.inputLimitTokens?.takeIf { it > 0 }
    return copy(
        model = info.id,
        modelContextLimit = if (detectedInput != null || info.supportsVision != null || info.inputModalities.isNotEmpty()) {
            ModelContextLimit(
                info.id, baseUrl, detectedInput ?: 0, detectedOutput, info.supportsVision,
                inputLimitKind = if (type == ProviderType.Anthropic || type == ProviderType.Gemini) {
                    LimitKind.InputOnly
                } else LimitKind.TotalWindow,
                fetchedAt = System.currentTimeMillis(),
                inputModalities = info.inputModalities,
            )
        } else null,
        anthropicModelMetadata = info.anthropicMetadata?.takeIf {
            type == ProviderType.Anthropic && it.model == info.id && it.baseUrl == baseUrl
        },
        manualContextWindowTokens = manualContext,
        manualMaxOutputTokens = manualMaxOutput,
        modelTokenSettings = updatedSettings,
    )
}

internal fun ProviderConfig.withChatModel(id: String): ProviderConfig? = when {
    id.isBlank() || id in unavailableModels -> null
    id == model -> this
    else -> rememberedModels[id]?.let { selectListedModel(it) }
}

internal fun ProviderConfig.selectChatModel(info: ModelInfo): ProviderConfig {
    val prior = modelContextLimit?.takeIf { it.model == model && it.baseUrl == baseUrl }
    val previous = rememberedModels[model] ?: ModelInfo(
        model, model, prior?.inputLimitTokens, trustedAnthropicModelMetadata(),
        prior?.maxOutputTokens, prior?.supportsVision, inputModalities = prior?.inputModalities.orEmpty(),
    )
    val saved = if (model.isNotBlank()) rememberedModels + (model to previous) else rememberedModels
    return selectListedModel(info).copy(
        rememberedModels = saved + (info.id to info),
        unavailableModels = unavailableModels - info.id,
    )
}

internal fun ProviderConfig.refreshRememberedModels(catalog: List<ModelInfo>): ProviderConfig {
    if (catalog.size >= MAX_RETAINED_MODELS || rememberedModels.isEmpty()) return this
    val unavailable = unavailableModels.toMutableSet()
    val refreshed = rememberedModels.mapNotNull { (id, old) ->
        val current = ModelIdNormalizer.matchListed(id, catalog)
        when {
            current != null -> {
                unavailable.remove(id)
                id to current.copy(id = id, selectedFromCatalog = true)
            }
            old.selectedFromCatalog -> {
                unavailable.add(id)
                id to old
            }
            else -> id to old
        }
    }.toMap()
    return copy(rememberedModels = refreshed, unavailableModels = unavailable)
}

fun ProviderConfig.withModelId(newModel: String, listedModels: List<ModelInfo> = emptyList()): ProviderConfig {
    val matched = ModelIdNormalizer.matchListed(newModel, listedModels)
    if (matched != null && matched.id.equals(newModel, ignoreCase = true)) return selectListedModel(matched)
    if (matched != null) return withMatchedLimits(newModel, matched)
    val savedManual = modelTokenSettings[newModel]
    val carryFromBlank = model.isBlank() && newModel.isNotBlank()
    val manualContext = savedManual?.manualContextWindowTokens
        ?: manualContextWindowTokens?.takeIf { carryFromBlank }
    val manualMaxOutput = savedManual?.manualMaxOutputTokens
        ?: manualMaxOutputTokens?.takeIf { carryFromBlank }
    val updatedSettings = if (savedManual == null && carryFromBlank &&
        (manualContext != null || manualMaxOutput != null)) {
        modelTokenSettings + (newModel to ModelTokenSettings(manualContext, manualMaxOutput))
    } else modelTokenSettings
    return copy(
        model = newModel,
        modelContextLimit = modelContextLimit?.takeIf { it.model == newModel && it.baseUrl == baseUrl },
        anthropicModelMetadata = anthropicModelMetadata?.takeIf { it.model == newModel && it.baseUrl == baseUrl },
        manualContextWindowTokens = manualContext,
        manualMaxOutputTokens = manualMaxOutput,
        modelTokenSettings = updatedSettings,
    )
}

/**
 * Attaches the limits of a listed model but keeps the id the user typed. A
 * gateway may accept `openai/gpt-4o` while listing `gpt-4o`; rewriting the
 * id would change what is sent on the wire.
 */
internal fun ProviderConfig.withMatchedLimits(typedModel: String, info: ModelInfo): ProviderConfig {
    val detectedInput = info.inputLimitTokens?.takeIf { it > 0 }
    val detectedOutput = info.outputLimitTokens?.takeIf { it > 0 }
        ?: info.anthropicMetadata?.maxOutputTokens?.takeIf { it > 0 }
    if (detectedInput == null && info.supportsVision == null && info.inputModalities.isEmpty()) return copy(model = typedModel)
    return copy(
        model = typedModel,
        modelContextLimit = ModelContextLimit(
            typedModel, baseUrl, detectedInput ?: 0, detectedOutput, info.supportsVision,
            inputLimitKind = if (type == ProviderType.Anthropic || type == ProviderType.Gemini) {
                LimitKind.InputOnly
            } else LimitKind.TotalWindow,
            fetchedAt = System.currentTimeMillis(),
            inputModalities = info.inputModalities,
        ),
        anthropicModelMetadata = info.anthropicMetadata?.takeIf {
            type == ProviderType.Anthropic && it.model == typedModel && it.baseUrl == baseUrl
        },
    )
}

/** Endpoint edits invalidate everything that was measured against the old one. */
fun ProviderConfig.withEndpoint(type: ProviderType, baseUrl: String): ProviderConfig = copy(
    type = type,
    baseUrl = baseUrl,
    modelContextLimit = null,
    anthropicModelMetadata = null,
    modelLimitLearning = emptyMap(),
    visionLearning = emptyMap(),
    imageCountLearning = emptyMap(),
    rememberedModels = emptyMap(),
    chatModelIds = null,
    unavailableModels = emptySet(),
    inputLearning = emptyMap(),
    reasoningReplayBlocked = emptySet(),
    localContextCeilingTokens = if (type == ProviderType.Local) localContextCeilingTokens else null,
)

fun ProviderConfig.withReasoningReplayBlocked(model: String): ProviderConfig =
    copy(reasoningReplayBlocked = reasoningReplayBlocked + model)

fun ProviderConfig.withLimitLearning(model: String, learning: ModelLimitLearning?): ProviderConfig {
    val next = if (learning == null) modelLimitLearning - model
    else modelLimitLearning + (model to learning)
    return copy(modelLimitLearning = next)
}


/** The wire family whose replay metadata this provider can validate. */
fun reasoningProvider(type: ProviderType, model: String, baseUrl: String): String = when (type) {
    ProviderType.Anthropic -> "anthropic"
    ProviderType.Gemini -> "gemini"
    ProviderType.OpenRouter -> "openrouter"
    ProviderType.ChatGptPlan -> "chatgpt"
    ProviderType.Local -> "local"
    ProviderType.OpenAi -> "openai"
    ProviderType.OpenAiCompatible ->
        if (model.contains("deepseek", ignoreCase = true) || baseUrl.contains("deepseek", ignoreCase = true))
            "deepseek" else "openai"
}

internal enum class AnthropicThinkingMode { Unsupported, Manual, Adaptive }

// Every provider offers the full ladder; the request carries the level in the form
// that provider accepts. The two exceptions are models known not to think at all:
// offering them an effort can only produce the rejection this ladder exists to avoid.
fun offeredReasoning(type: ProviderType, model: String): List<ReasoningLevel> = when (type) {
    // Gemini's transport emits no reasoning configuration, so a level here would be
    // a control that changes nothing when it is chosen.
    ProviderType.Gemini -> listOf(ReasoningLevel.Default)
    ProviderType.Anthropic ->
        if (anthropicThinkingMode(model) == AnthropicThinkingMode.Unsupported)
            listOf(ReasoningLevel.Default) else ALL_REASONING_LEVELS
    ProviderType.OpenAi ->
        if (openAiSupportsReasoning(model)) ALL_REASONING_LEVELS else listOf(ReasoningLevel.Default)
    else -> ALL_REASONING_LEVELS
}

internal fun offeredReasoning(config: ProviderConfig): List<ReasoningLevel> =
    if (config.type == ProviderType.Anthropic) {
        when (anthropicThinkingMode(config)) {
            AnthropicThinkingMode.Manual -> if (
                anthropicThinkingBudget(config.copy(reasoning = ReasoningLevel.Low)) >= 1024
            ) ALL_REASONING_LEVELS else listOf(ReasoningLevel.Default)
            AnthropicThinkingMode.Adaptive -> ALL_REASONING_LEVELS
            AnthropicThinkingMode.Unsupported -> listOf(ReasoningLevel.Default)
        }
    } else offeredReasoning(config.type, config.model)

internal fun openAiSupportsReasoning(model: String): Boolean {
    val id = model.lowercase().substringAfterLast('/')
    return id == "o1" || id.startsWith("o1-") ||
        id == "o3" || id.startsWith("o3-") ||
        id == "o4" || id.startsWith("o4-") ||
        id == "gpt-5" || id.startsWith("gpt-5-") || id.startsWith("gpt-5.")
}

private val anthropicAdaptiveModels = setOf(
    "claude-fable-5-1",
    "claude-mythos-5-1",
    "claude-fable-5",
    "claude-mythos-5",
    "claude-mythos-preview",
    "claude-opus-5",
    "claude-sonnet-5",
    "claude-opus-4-8",
    "claude-opus-4-7",
    "claude-opus-4-6",
    "claude-sonnet-4-6",
)

private val anthropicManualModel =
    Regex("^claude-(?:opus|sonnet|haiku)-4-5(?:-\\d{8})?$")

internal fun anthropicThinkingMode(model: String): AnthropicThinkingMode {
    val id = model.lowercase().substringAfterLast('/')
    return when {
        id in anthropicAdaptiveModels -> AnthropicThinkingMode.Adaptive
        anthropicManualModel.matches(id) -> AnthropicThinkingMode.Manual
        else -> AnthropicThinkingMode.Unsupported
    }
}

internal fun anthropicThinkingMode(config: ProviderConfig): AnthropicThinkingMode {
    val metadata = config.trustedAnthropicModelMetadata()
    val hasCapabilityMetadata = metadata?.let {
        it.thinkingSupported != null || it.adaptiveThinkingSupported != null || it.manualThinkingSupported != null
    } == true
    if (hasCapabilityMetadata) {
        if (metadata?.thinkingSupported == false) return AnthropicThinkingMode.Unsupported
        return when {
            metadata?.adaptiveThinkingSupported == true -> AnthropicThinkingMode.Adaptive
            metadata?.manualThinkingSupported == true -> AnthropicThinkingMode.Manual
            else -> AnthropicThinkingMode.Unsupported
        }
    }
    val normalizedBase = config.baseUrl.trim().trimEnd('/').removeSuffix("/v1")
    return if (normalizedBase == ProviderType.Anthropic.defaultBaseUrl) {
        anthropicThinkingMode(config.model)
    } else {
        AnthropicThinkingMode.Unsupported
    }
}

// Free-form headers may never override a transport's auth headers or pass
// invalid names/control characters that crash OkHttp's Request.Builder.
fun List<ProviderHeader>.sanitized(): List<ProviderHeader> = filter {
    ProviderHeaderPolicy.isPermittedCustomHeader(it.name, it.value)
}

fun parseHeaders(text: String): List<ProviderHeader> =
    text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .mapNotNull { line ->
            val idx = line.indexOf(':')
            if (idx <= 0) null
            else ProviderHeader(line.substring(0, idx).trim(), line.substring(idx + 1).trim())
        }
        .toList()
