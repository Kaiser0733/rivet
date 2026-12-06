package com.kaiser.rivet.provider

import java.util.concurrent.TimeUnit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

@Serializable
enum class InputModality(val wireName: String, val label: String) {
    @SerialName("text") Text("text", "Text"),
    @SerialName("image") Image("image", "Image"),
    @SerialName("audio") Audio("audio", "Audio"),
    @SerialName("video") Video("video", "Video"),
    @SerialName("pdf") Pdf("pdf", "PDF"),
}

internal data class ResolvedInputs(private val support: Map<InputModality, Boolean>) {
    val supported: Set<InputModality> get() = support.filterValues { it }.keys
    operator fun get(input: InputModality): Boolean? = support[input]
}

internal object InputCapability {
    private val learningTtl = TimeUnit.DAYS.toMillis(90)
    private val geminiMedia = Regex("""gemini-(?:2-0|2-5|3(?:-\d+)?|4)-(?:flash(?:-lite)?|pro|carbon|neon|hydrogen)(?:-\w+)*""")
    private val audioPreview = Regex("""gpt-4o(?:-mini)?-audio-preview""")

    fun resolve(
        config: ProviderConfig,
        model: String = config.model,
        table: KnownModelLimits = KnownModelLimits.bundled,
        now: Long = System.currentTimeMillis(),
    ): ResolvedInputs = ResolvedInputs(buildMap {
        for (input in InputModality.entries) {
            support(config, model, input, table, now)?.let { put(input, it) }
        }
    })

    private fun support(
        config: ProviderConfig, model: String, input: InputModality, table: KnownModelLimits, now: Long,
    ): Boolean? {
        if (input == InputModality.Image) return when (VisionCapability.assess(config, model, table, now)) {
            VisionSupport.Supported -> true
            is VisionSupport.Unsupported -> false
            VisionSupport.Unknown -> null
        }
        if (config.type == ProviderType.Local) return input == InputModality.Text
        return config.manualInput(input, model)
            ?: metadata(config, model, input)
            ?: config.inputLearning[model]?.get(input)?.takeIf { it.baseUrl == config.baseUrl && now < it.expiresAt }
                ?.supportsVision
            ?: table.lookupInput(model, config.knownProviderKey(), input)
            ?: likelyInput(model, input)
    }

    private fun likelyInput(model: String, input: InputModality): Boolean? {
        if (input == InputModality.Text) return true
        val id = ModelIdNormalizer.normalize(model)
        if (geminiMedia.matches(id) && listOf("-tts", "-image", "-embedding", "-live").none { it in id }) return true
        if (input == InputModality.Audio && audioPreview.matches(id)) return true
        return null
    }

    private fun metadata(config: ProviderConfig, model: String, input: InputModality): Boolean? =
        config.modelContextLimit?.takeIf { it.model == model && it.baseUrl == config.baseUrl }?.inputModalities?.get(input)

    fun canLearn(config: ProviderConfig, model: String, input: InputModality): Boolean =
        if (input == InputModality.Image) VisionCapability.canLearn(config, model)
        else config.type != ProviderType.Local && config.manualInput(input, model) == null &&
            metadata(config, model, input) == null

    fun learn(config: ProviderConfig, model: String, baseUrl: String, input: InputModality, accepted: Boolean,
              now: Long = System.currentTimeMillis()): ProviderConfig {
        if (input == InputModality.Image) return VisionCapability.learn(config, model, baseUrl, accepted, now)
        if (config.baseUrl != baseUrl || !canLearn(config, model, input)) return config
        val learned = config.inputLearning[model].orEmpty()
        val previous = learned[input]
        val observation = VisionLearning(baseUrl, accepted, now + learningTtl)
        if (previous?.baseUrl == baseUrl && previous.expiresAt > observation.expiresAt) return config
        return config.copy(inputLearning = config.inputLearning + (model to (learned + (input to observation))))
    }

    fun metadata(model: JsonObject): Map<InputModality, Boolean> = buildMap {
        val architecture = model["architecture"] as? JsonObject
        val capabilities = model["capabilities"] as? JsonObject
        val modalities = (model["modalities"] as? JsonObject)?.get("input") as? JsonArray
        val declared = (architecture?.get("input_modalities") as? JsonArray)?.takeIf { it.isNotEmpty() }
            ?: modalities?.takeIf { it.isNotEmpty() }
        for (input in InputModality.entries) {
            if (input == InputModality.Image) continue
            val support = (model["supports_" + input.wireName] as? JsonPrimitive)?.booleanOrNull
                ?: (capabilities?.get(input.wireName) as? JsonPrimitive)?.booleanOrNull
                ?: declared?.any { (it as? JsonPrimitive)?.content.equals(input.wireName, ignoreCase = true) }
            support?.let { put(input, it) }
        }
    }

    private val explicitInputRejections = listOf(
        "not supported", "unsupported", "cannot process", "can't process",
        "not a supported", "invalid content type", "content type is not",
    )

    fun rejectedInput(error: ProviderError, sent: Set<InputModality>): InputModality? {
        val message = error as? ProviderError.ProviderMessage ?: return null
        if (message.statusCode != 400) return null
        val text = message.text.lowercase()
        if (explicitInputRejections.none { it in text }) return null
        return sent.singleOrNull { input ->
            input != InputModality.Image && (input.wireName in text ||
                input == InputModality.Pdf && "document" in text)
        }
    }
}
