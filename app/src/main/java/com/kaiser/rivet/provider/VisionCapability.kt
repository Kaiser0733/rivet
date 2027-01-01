package com.kaiser.rivet.provider

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.util.concurrent.TimeUnit

/** Whether the selected provider/model can accept image input. Unknown must not be claimed as support. */
sealed interface VisionSupport {
    data object Supported : VisionSupport
    data object Unknown : VisionSupport
    data class Unsupported(val reason: String) : VisionSupport
}

data class VisionShotAttachment(
    val imagePath: String?,
    val imageMime: String?,
    val attached: Boolean,
    val note: String?,
)

internal object VisionCapability {
    const val LOCAL_TEXT_ONLY = "Local GGUF models run text-only and cannot view images."
    const val CANNOT_VIEW_IMAGES = "This model cannot view images."
    const val IMAGE_REJECTION_MESSAGE =
        "This model rejected image input. Use browser_eval, browser_read, and browser_console " +
            "instead of browser_shot vision, or switch to a vision model."

    private val visionFamilies = listOf(
        Regex("""gpt-4o(?:-mini)?|gpt-4-1(?:-mini|-nano)?"""),
        Regex("""gpt-5(?:-[1-5])?(?:-mini|-nano|-pro|-chat-latest)?"""),
        Regex("""claude-(?:3(?:-[57])?-(?:haiku|sonnet|opus)|(?:haiku|sonnet|opus)-4(?:-\d+)?)(?:-latest)?"""),
        Regex("""gemini-(?:1-5|2-0|2-5)-(?:pro|flash|flash-lite)(?:-00[12]|-latest)?"""),
        Regex(""".+-(?:vl|vision)(?:-instruct)?|llama-3-2-(?:11|90)b-vision-instruct"""),
        Regex("""pixtral-(?:12b(?:-\d{4})?|large(?:-\d{4}|-latest)?)"""),
    )
    private val learningTtl = TimeUnit.DAYS.toMillis(90)
    const val RETRY_IMAGE_LIMIT = 8
    private val imageCountRejections = listOf(
        "too many images",
        "too many image inputs",
        "number of images",
        "image count",
        "image limit",
        "images limit",
        "maximum images",
        "max images",
        "images per request",
    )
    private const val CONTENT_SCREENING = "content safety screening"

    fun assess(config: ProviderConfig): VisionSupport =
        assess(config, config.model, KnownModelLimits.bundled, System.currentTimeMillis())

    fun assess(config: ProviderConfig, model: String, table: KnownModelLimits = KnownModelLimits.bundled,
               now: Long = System.currentTimeMillis()): VisionSupport {
        if (config.type == ProviderType.Local) return VisionSupport.Unsupported(LOCAL_TEXT_ONLY)
        config.manualVisionForModel(model)?.let { return support(it, "Image input is turned off for $model.") }
        metadata(config, model)?.let {
            return support(it, "$model is marked text-only by the provider's model metadata.")
        }
        if (!config.type.usesOpenAiVisionDetection()) return VisionSupport.Unknown
        config.visionLearning[model]?.takeIf { it.baseUrl == config.baseUrl && now < it.expiresAt }?.let {
            return support(it.supportsVision, "$model rejected image input.")
        }
        table.lookupVision(model, config.knownProviderKey())?.let {
            return support(it, "$model is listed as text-only.")
        }
        return if (likelyVision(model)) VisionSupport.Supported else VisionSupport.Unknown
    }

    private fun likelyVision(model: String): Boolean {
        val id = ModelIdNormalizer.normalize(model)
        return visionFamilies.any { it.matches(id) }
    }

    fun canLearn(config: ProviderConfig, model: String): Boolean =
        config.type.usesOpenAiVisionDetection() &&
            config.manualVisionForModel(model) == null && metadata(config, model) == null

    fun learn(config: ProviderConfig, model: String, baseUrl: String, supportsVision: Boolean,
              now: Long = System.currentTimeMillis()): ProviderConfig {
        if (config.baseUrl != baseUrl || !canLearn(config, model)) return config
        val observation = VisionLearning(baseUrl, supportsVision, now + learningTtl)
        val previous = config.visionLearning[model]
        if (previous != null && previous.baseUrl == baseUrl && previous.expiresAt > observation.expiresAt) return config
        return config.copy(visionLearning = config.visionLearning + (model to observation))
    }

    /** A learned per-endpoint image ceiling; a manual image setting always wins. */
    fun learnedImageCap(config: ProviderConfig, model: String = config.model,
                        now: Long = System.currentTimeMillis()): Int? {
        if (config.manualVisionForModel(model) != null) return null
        return config.imageCountLearning[model]
            ?.takeIf { it.baseUrl == config.baseUrl && now < it.expiresAt && it.maxImages > 0 }
            ?.maxImages
    }

    fun canLearnImageCap(config: ProviderConfig, model: String): Boolean =
        config.type.usesOpenAiVisionDetection() && config.manualVisionForModel(model) == null

    fun learnImageCap(config: ProviderConfig, model: String, baseUrl: String, maxImages: Int,
                      now: Long = System.currentTimeMillis()): ProviderConfig {
        if (config.baseUrl != baseUrl || maxImages <= 0 || !canLearnImageCap(config, model)) return config
        val observation = ImageCountLearning(baseUrl, maxImages, now + learningTtl)
        val previous = config.imageCountLearning[model]
        if (previous != null && previous.baseUrl == baseUrl && previous.expiresAt > observation.expiresAt) return config
        return config.copy(imageCountLearning = config.imageCountLearning + (model to observation))
    }

    /** Only the screening message or an explicit image-count complaint qualifies. */
    fun imageCountRejection(error: ProviderError, imageCount: Int,
                            limit: Int = RETRY_IMAGE_LIMIT): Boolean {
        if (imageCount <= 0) return false
        val message = error as? ProviderError.ProviderMessage ?: return false
        if (message.statusCode != 400) return false
        val lowered = message.text.lowercase()
        if (imageCountRejections.any { it in lowered }) return true
        return imageCount > limit && CONTENT_SCREENING in lowered
    }

    private fun ProviderType.usesOpenAiVisionDetection() =
        this == ProviderType.OpenAiCompatible || this == ProviderType.OpenRouter || this == ProviderType.OpenAi

    private fun metadata(config: ProviderConfig, model: String): Boolean? =
        config.modelContextLimit?.takeIf { it.model == model && it.baseUrl == config.baseUrl }?.supportsVision

    private fun support(value: Boolean, reason: String): VisionSupport =
        if (value) VisionSupport.Supported else VisionSupport.Unsupported(reason)

    fun openAiVisionSupport(model: JsonObject): Boolean? {
        (model["supports_vision"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull?.let { return it }
        val architecture = model["architecture"]?.let { it as? JsonObject }
        imageInput(architecture?.get("input_modalities") as? JsonArray)?.let { return it }
        val modality = (architecture?.get("modality") as? JsonPrimitive)?.content
        if (modality?.contains("image", ignoreCase = true) == true) return true
        val capabilities = model["capabilities"]?.let { it as? JsonObject }
        return (capabilities?.get("vision") as? JsonPrimitive)?.booleanOrNull
            ?: imageInput((model["modalities"] as? JsonObject)?.get("input") as? JsonArray)
    }

    private fun imageInput(input: JsonArray?): Boolean? = input?.takeIf { it.isNotEmpty() }?.any {
        (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content.equals("image", ignoreCase = true)
    }

    /** Anthropic/Gemini metadata may omit vision entirely; modern models still accept it. */
    fun metadataVisionOrTrue(model: JsonObject): Boolean =
        ((model["capabilities"]?.let { it as? JsonObject }?.get("vision") as? JsonPrimitive)?.booleanOrNull)
            ?: true

    fun shotAttachment(support: VisionSupport, path: String): VisionShotAttachment = when (support) {
        VisionSupport.Supported -> VisionShotAttachment(path, "image/jpeg", attached = true, note = null)
        // Unknown is not a reason to drop evidence. Send it and let an explicit
        // capability rejection teach the negative.
        VisionSupport.Unknown -> VisionShotAttachment(path, "image/jpeg", attached = true, note = null)
        is VisionSupport.Unsupported -> VisionShotAttachment(
            imagePath = null,
            imageMime = null,
            attached = false,
            note = "Current model (${support.reason}) cannot view images. Rely on browser_eval, " +
                "browser_read, and browser_console, or switch to a vision-capable model.",
        )
    }

    private val explicitVisionRejections = listOf(
        "image_url is not supported",
        "image input is not supported",
        "image input not supported",
        "image inputs are not supported",
        "does not support image",
        "doesn't support image",
        "do not support image",
        "does not support vision",
        "doesn't support vision",
        "vision is not supported",
        "vision input is not supported",
        "multimodal is not supported",
        "not a multimodal model",
        "cannot process image",
        "can't process image",
        "cannot process images",
        "unsupported image input",
        "unsupported image content",
    )

    /** Only an explicit capability refusal teaches "text-only"; a bad/oversize image does not. */
    fun visionRejection(error: ProviderError, imagesSent: Boolean): ProviderError? {
        if (!imagesSent) return null
        val message = error as? ProviderError.ProviderMessage ?: return null
        if (message.statusCode != 400) return null
        val lowered = message.text.lowercase()
        if (explicitVisionRejections.none { it in lowered }) return null
        return ProviderError.ProviderMessage(IMAGE_REJECTION_MESSAGE, 400)
    }
}
