package com.kaiser.rivet.provider

import java.util.Locale

data class KnownModelLimit(
    val contextTokens: Int, val outputTokens: Int?, val supportsVision: Boolean? = null,
    val inputModalities: Map<InputModality, Boolean> = emptyMap(),
)

/**
 * Bundled, offline known-model data. The resource is generated from
 * models.dev by scripts/generate_model_limits.py and shipped with the APK.
 *
 * Rows are `provider<TAB>model<TAB>context<TAB>output`; `*` is the canonical
 * row. Canonical rows use the smallest context/output seen across providers,
 * so an unknown gateway is never planned above the smallest known route.
 */
interface KnownModelLimits {
    fun lookup(model: String, providerKey: String?): KnownModelLimit?
    fun lookupVision(model: String, providerKey: String?): Boolean? =
        lookup(model, providerKey)?.supportsVision
    fun lookupInput(model: String, providerKey: String?, input: InputModality): Boolean? =
        if (input == InputModality.Image) lookupVision(model, providerKey)
        else lookup(model, providerKey)?.inputModalities?.get(input)

    companion object {
        val bundled: KnownModelLimits by lazy { BundledModelLimits.load() }
        val empty: KnownModelLimits = object : KnownModelLimits {
            override fun lookup(model: String, providerKey: String?): KnownModelLimit? = null
        }
    }
}

internal class BundledModelLimits private constructor(
    private val rows: Map<String, Map<String, KnownModelLimit>>,
    private val ambiguous: Set<String>,
    private val canonicalVision: Map<String, Boolean>,
    private val canonicalInputs: Map<String, Map<InputModality, Boolean>>,
) : KnownModelLimits {

    override fun lookup(model: String, providerKey: String?): KnownModelLimit? {
        val exactKey = model.trim().lowercase(Locale.ROOT)
        val normalized = ModelIdNormalizer.normalize(model)
        val scoped = providerRow(exactKey, normalized, providerKey)
        val vision = scoped?.supportsVision ?: canonicalVision[normalized]
        val inputs = canonicalInputs[normalized].orEmpty() + scoped?.inputModalities.orEmpty()
        return (scoped ?: canonicalRow(exactKey, normalized))?.copy(supportsVision = vision, inputModalities = inputs)
    }

    override fun lookupVision(model: String, providerKey: String?): Boolean? {
        val exactKey = model.trim().lowercase(Locale.ROOT)
        val normalized = ModelIdNormalizer.normalize(model)
        return providerRow(exactKey, normalized, providerKey)?.supportsVision ?: canonicalVision[normalized]
    }

    override fun lookupInput(model: String, providerKey: String?, input: InputModality): Boolean? {
        if (input == InputModality.Image) return lookupVision(model, providerKey)
        val exactKey = model.trim().lowercase(Locale.ROOT)
        val normalized = ModelIdNormalizer.normalize(model)
        return providerRow(exactKey, normalized, providerKey)?.inputModalities?.get(input)
            ?: canonicalInputs[normalized]?.get(input)
    }

    private fun providerRow(exactKey: String, normalized: String, providerKey: String?): KnownModelLimit? {
        val providerRows = providerKey?.let { rows[it] }
        providerRows?.get(exactKey)?.let { return it }
        if (normalized.isEmpty()) return null
        providerRows?.get(normalized)?.let { return it }
        return providerRows?.entries?.firstOrNull { ModelIdNormalizer.normalize(it.key) == normalized }?.value
    }

    private fun canonicalRow(exactKey: String, normalized: String): KnownModelLimit? {
        if (normalized.isEmpty()) return null
        rows["*"]?.get(exactKey)?.let { return it }
        rows["*"]?.get(normalized)?.let { return it }
        if (normalized in ambiguous) return null
        return rows["*"]?.entries?.firstOrNull { ModelIdNormalizer.normalize(it.key) == normalized }?.value
    }

    companion object {
        private const val RESOURCE = "/model-limits.tsv"

        fun load(): KnownModelLimits = runCatching {
            val stream = BundledModelLimits::class.java.getResourceAsStream(RESOURCE)
                ?: return@runCatching KnownModelLimits.empty
            parse(stream.bufferedReader(Charsets.UTF_8).readLines())
        }.getOrDefault(KnownModelLimits.empty)

        internal fun parse(lines: List<String>): KnownModelLimits {
            val rows = linkedMapOf<String, MutableMap<String, KnownModelLimit>>()
            val normalizedValues = mutableMapOf<String, MutableSet<Pair<Int, Int?>>>()
            val visionVotes = mutableMapOf<String, MutableSet<Boolean?>>()
            val inputVotes = mutableMapOf<String, MutableMap<InputModality, MutableSet<Boolean?>>>()
            val canonicalIds = mutableSetOf<String>()
            for (line in lines) {
                if (line.isBlank() || line.startsWith("#")) continue
                val parts = line.split('\t')
                if (parts.size < 4) continue
                val provider = parts[0].trim().lowercase(Locale.ROOT)
                val model = parts[1].trim().lowercase(Locale.ROOT)
                if (provider.isEmpty() || model.isEmpty()) continue
                val context = parts[2].trim().toIntOrNull()?.takeIf { it > 0 } ?: continue
                val output = parts[3].trim().toIntOrNull()?.takeIf { it > 0 }
                val vision = when (parts.getOrNull(4)?.trim()) {
                    "1" -> true
                    "0" -> false
                    else -> null
                }
                val inputs = listOf(InputModality.Text, InputModality.Audio, InputModality.Video, InputModality.Pdf)
                    .mapIndexedNotNull { index, input ->
                        when (parts.getOrNull(index + 5)?.trim()) {
                            "1" -> input to true
                            "0" -> input to false
                            else -> null
                        }
                    }.toMap()
                rows.getOrPut(provider) { linkedMapOf() }[model] = KnownModelLimit(context, output, vision, inputs)
                val normalized = ModelIdNormalizer.normalize(model)
                if (normalized.isEmpty()) continue
                val byInput = inputVotes.getOrPut(normalized) { mutableMapOf() }
                for (input in InputModality.entries) {
                    if (input != InputModality.Image) byInput.getOrPut(input) { mutableSetOf() }.add(inputs[input])
                }
                visionVotes.getOrPut(normalized) { mutableSetOf() }.add(vision)
                if (provider == "*") {
                    canonicalIds.add(normalized)
                    normalizedValues.getOrPut(normalized) { linkedSetOf() }.add(context to output)
                }
            }
            // A normalised key that maps to more than one canonical id is not a
            // match; the model is genuinely ambiguous (for example two dated
            // snapshots with different windows).
            val ambiguous = normalizedValues.filterValues { it.size > 1 }.keys
            val canonicalVision = canonicalIds.mapNotNull { model ->
                visionVotes[model]?.singleOrNull()?.let { model to it }
            }.toMap()
            val canonicalInputs = inputVotes.filterKeys { it in canonicalIds }.mapValues { (_, votes) ->
                votes.mapNotNull { (input, values) -> values.singleOrNull()?.let { input to it } }.toMap()
            }
            return BundledModelLimits(rows, ambiguous, canonicalVision, canonicalInputs)
        }
    }
}

/** Which provider key the bundled table should be consulted under. */
internal fun ProviderConfig.knownProviderKey(): String? = when (type) {
    ProviderType.OpenAi, ProviderType.ChatGptPlan -> "openai"
    ProviderType.Anthropic -> "anthropic"
    ProviderType.Gemini -> "google"
    ProviderType.OpenRouter -> "openrouter"
    ProviderType.Local -> null
    ProviderType.OpenAiCompatible -> hostProviderKey(baseUrl)
}

private fun hostProviderKey(baseUrl: String): String? {
    val host = runCatching {
        java.net.URI(baseUrl.trim()).host?.lowercase(Locale.ROOT)
    }.getOrNull() ?: return null
    return when {
        host == "api.openai.com" -> "openai"
        host == "api.anthropic.com" -> "anthropic"
        host == "generativelanguage.googleapis.com" -> "google"
        host.endsWith("openrouter.ai") -> "openrouter"
        host == "api.deepseek.com" -> "deepseek"
        host == "api.mistral.ai" -> "mistral"
        host == "api.groq.com" -> "groq"
        host == "api.together.xyz" -> "togetherai"
        host == "api.fireworks.ai" -> "fireworks-ai"
        host == "api.cerebras.ai" -> "cerebras"
        host == "api.x.ai" -> "xai"
        host.endsWith("moonshot.ai") || host.endsWith("moonshot.cn") -> "moonshotai"
        host == "open.bigmodel.cn" || host == "api.z.ai" -> "zai"
        host == "api.cohere.com" -> "cohere"
        host == "api.perplexity.ai" -> "perplexity"
        host == "api.ai21.com" -> "ai21"
        host == "integrate.api.nvidia.com" -> "nvidia"
        else -> null
    }
}
