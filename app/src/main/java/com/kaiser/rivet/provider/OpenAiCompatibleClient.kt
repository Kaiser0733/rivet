package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentReasoning
import com.kaiser.rivet.agent.AgentReasoningBlock
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.agent.ToolCallJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

// Covers OpenAI, OpenRouter, and custom OpenAI-compatible endpoints.
// Optional reasoning fields are limited to presets with documented support;
// a custom endpoint receives the baseline chat-completions shape.
internal class OpenAiCompatibleClient(
    private val config: ProviderConfig,
    private val apiKey: String,
) : ProviderClient {
    private var attempts: ProviderAttemptScope? = null

    internal fun tracking(scope: ProviderAttemptScope) =
        OpenAiCompatibleClient(config, apiKey).also {
            it.attempts = scope
            it.visionConfig = visionConfig
            it.onVisionObserved = onVisionObserved
            it.onImageCapObserved = onImageCapObserved
        }

    private var visionConfig = config
    var onVisionObserved: suspend (String, Boolean, Long) -> Unit = { _, _, _ -> }
    var onImageCapObserved: suspend (String, Int, Long) -> Unit = { _, _, _ -> }

    fun visionSupport(model: String): VisionSupport = VisionCapability.assess(visionConfig, model)

    override suspend fun listModels(): List<ModelInfo> {
        val request = base(Endpoints.openAiModels(config.baseUrl)).get().build()
        http.quick().await(request).use { r ->
            if (!r.isSuccessful) throw httpError(r.code, r.errorText(), r.header("Retry-After"), r.headers.retryAfterMs())
            val text = r.readBoundedBody() ?: throw ProviderError.InvalidResponse("no body")
            val data = parseJsonObject(text)?.get("data")?.arr() ?: throw ProviderError.InvalidResponse("not a JSON object")
            return data.asSequence().mapNotNull { el ->
                val model = el.obj() ?: return@mapNotNull null
                val id = model["id"]?.str() ?: return@mapNotNull null
                val inputLimit = extractModelContextWindow(model)
                val outputLimit = extractModelOutputLimit(model)
                ModelInfo(
                    id, id, inputLimit,
                    outputLimitTokens = outputLimit,
                    supportsVision = VisionCapability.openAiVisionSupport(model),
                    inputModalities = InputCapability.metadata(model),
                )
            }.take(MAX_RETAINED_MODELS).sortedBy { it.id.lowercase() }.toList()
        }
    }

    override suspend fun testConnection(): TestResult {
        try {
            val models = listModels()
            return TestResult(true, "Reachable and authenticated. ${models.size} models listed.")
        } catch (e: ProviderError) {
            return when (e) {
                is ProviderError.UnsupportedEndpoint -> TestResult(
                    false,
                    "Provider reachable, but does not expose a model list. Set the model manually.",
                )
                else -> TestResult(false, e.text())
            }
        }
    }

    override suspend fun streamAgent(
        request: AgentRequest,
        onReasoning: (String) -> Unit,
        onDelta: (String) -> Unit,
    ): AgentResponse = providerTrafficTracked(config, request) {
        streamAgentInner(request, onReasoning, onDelta)
    }

    private suspend fun streamAgentInner(
        request: AgentRequest,
        onReasoning: (String) -> Unit,
        onDelta: (String) -> Unit,
    ): AgentResponse {
        val source = withContext(Dispatchers.IO) {
            ProviderMediaAttachments.prepare(wireMessages(request.messages), config, request.model).messages
        }
        val support = visionSupport(request.model)
        val learnable = VisionCapability.canLearn(config, request.model)
        val imageCap = VisionCapability.learnedImageCap(visionConfig, request.model)
        val response = try {
            stream(request, source, if (support == VisionSupport.Unknown) VisionSupport.Supported else support,
                onReasoning, onDelta, imageCap)
        } catch (e: ImageInputRejected) {
            if (request.purpose == RequestPurpose.Chess || !learnable) throw e.providerError
            observeVision(request.model, false)
            val note = VisionCapability.CANNOT_VIEW_IMAGES
            val withoutImages = stream(request, source, VisionSupport.Unsupported(note), onReasoning, onDelta).reply
            return withoutImages.copy(text = listOf(note, withoutImages.text).filter(String::isNotBlank).joinToString("\n\n"))
        } catch (e: ImageInputCountRejected) {
            if (request.purpose == RequestPurpose.Chess || e.imageCount <= 1) throw e.providerError
            val retryLimit = minOf(VisionCapability.RETRY_IMAGE_LIMIT, e.imageCount - 1).coerceAtLeast(1)
            val retry = try {
                stream(request, source,
                    if (support == VisionSupport.Unknown) VisionSupport.Supported else support,
                    onReasoning, onDelta, retryLimit, reactiveRetry = true)
            } catch (e: ImageInputRejected) {
                throw e.providerError
            } catch (e: ImageInputCountRejected) {
                throw e.providerError
            }
            if (learnable && retry.imageCount > 0) observeVision(request.model, true)
            if (VisionCapability.canLearnImageCap(config, request.model) && retry.imageCount > 0) {
                observeImageCap(request.model, retry.imageCount)
            }
            return retry.reply
        }
        if (learnable && response.imageCount > 0) observeVision(request.model, true)
        return response.reply
    }

    private data class ImageResponse(val reply: AgentResponse, val imageCount: Int)

    private class ImageInputRejected(val providerError: ProviderError) : Exception()

    private class ImageInputCountRejected(val providerError: ProviderError, val imageCount: Int) : Exception()

    private suspend fun observeVision(model: String, supportsVision: Boolean) {
        val now = System.currentTimeMillis()
        if (supportsVision && visionConfig.visionLearning[model]?.let {
                it.baseUrl == config.baseUrl && it.supportsVision && now < it.expiresAt
            } == true) return
        visionConfig = VisionCapability.learn(visionConfig, model, config.baseUrl, supportsVision, now)
        try {
            onVisionObserved(model, supportsVision, now)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A failed settings write should leave the current turn usable.
        }
    }

    private suspend fun observeImageCap(model: String, maxImages: Int) {
        val now = System.currentTimeMillis()
        visionConfig = VisionCapability.learnImageCap(visionConfig, model, config.baseUrl, maxImages, now)
        try {
            onImageCapObserved(model, maxImages, now)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A failed settings write should leave the current turn usable.
        }
    }

    private suspend fun stream(
        request: AgentRequest,
        source: List<AgentMessage>,
        support: VisionSupport,
        onReasoning: (String) -> Unit,
        onDelta: (String) -> Unit,
        videoFrameLimit: Int? = null,
        reactiveRetry: Boolean = false,
    ): ImageResponse {
        val (messages, images) = if (request.purpose == RequestPurpose.Chess) {
            source to request.chessImages
        } else {
            withContext(Dispatchers.IO) {
                val prepared = if (ProviderVisionAttachments.needsPreparation(source)) {
                    ProviderVisionAttachments.prepare(source, support, videoFrameLimit = videoFrameLimit)
                } else source to emptyMap()
                if (videoFrameLimit != null &&
                    ProviderVisionAttachments.trailingUserMediaOmittedUnderCap(source, prepared.second)) {
                    val detail = if (reactiveRetry) {
                        "The provider rejected this request because of its image limit. Remove an image, start a new chat, or choose another model."
                    } else {
                        "This model's image limit ($videoFrameLimit) is too small to include the new image. Start a new chat or switch to a model with a higher image limit."
                    }
                    throw ProviderError.InvalidResponse("image_limit", detail)
                }
                prepared
            }
        }
        val scope = EndpointCatalog.scope(config)
        val chess = request.purpose == RequestPurpose.Chess
        fun createHttpRequest(includeStreamOptions: Boolean): Request {
            val body = buildJsonObject {
                put("model", request.model)
                put("stream", true)
                (if (chess) request.outputLimitOverride
                    else request.outputLimitOverride ?: config.requestOutputLimit(request.model))?.let {
                    put(if (chess && scope == "deepseek") "max_tokens" else "max_completion_tokens", it)
                }
                if (includeStreamOptions) {
                    put("stream_options", buildJsonObject { put("include_usage", true) })
                }
                put("messages", buildJsonArray {
                    if (request.system.isNotEmpty()) add(buildJsonObject {
                        put("role", "system")
                        put("content", request.system)
                    })
                    messages.forEach { message ->
                        openAiMessages(message, images, request.replayReasoning,
                            reasoningProvider(config.type, request.model, config.baseUrl), request.model).forEach(::add)
                    }
                })
                if (request.tools.isNotEmpty()) put("tools", buildJsonArray {
                    request.tools.forEach { tool -> add(buildJsonObject {
                        put("type", "function")
                        put("function", buildJsonObject {
                            put("name", tool.name); put("description", tool.description)
                            put("parameters", tool.parameters)
                        })
                    }) }
                })
                reasoningEffort(config.type, request.model, request.reasoning)?.let {
                    put("reasoning_effort", it)
                }
            }
            return base(Endpoints.openAiChat(config.baseUrl))
                .post(request.wireBody(body).toString().toRequestBody("application/json".toMediaType()))
                .build()
        }
        val includeStreamOptions = config.baseUrl !in streamOptionsRejected
        val (initialRequest, shot) = withContext(Dispatchers.Default) {
            createHttpRequest(includeStreamOptions) to BrowserShotDelivery.attached(messages, images)
        }
        val stream = OpenAiAgentStream(
            onReasoning = onReasoning,
            onDelta = onDelta,
            chess = chess,
            documentedCacheWrites = config.type == ProviderType.OpenRouter || scope == "openrouter",
            billingScope = scope,
            model = request.model,
            provider = reasoningProvider(config.type, request.model, config.baseUrl),
        )
        return attempts.attempt(config, request, shot) { transport, facts ->
            stream.facts = facts
            val completed = try {
                withFinalUsage({ stream.finalUsage }) {
                    try {
                        transport.sseWithProgress(initialRequest, allowJson = chess,
                            onEvent = stream::acceptProgress)
                    } catch (e: ProviderError) {
                        if (e.billedUsage != null) throw e
                        if (includeStreamOptions && stream.canRetryWithoutUsage && isStreamOptionsRejection(e)) {
                            streamOptionsRejected += config.baseUrl
                            val fallbackRequest = withContext(Dispatchers.Default) { createHttpRequest(false) }
                            transport.sseWithProgress(fallbackRequest, allowJson = chess,
                                reuseClaim = true, onEvent = stream::acceptProgress)
                        } else {
                            if (VisionCapability.imageCountRejection(
                                    e, images.size, videoFrameLimit ?: VisionCapability.RETRY_IMAGE_LIMIT,
                                )) {
                                throw ImageInputCountRejected(e, images.size)
                            }
                            VisionCapability.visionRejection(e, images.isNotEmpty())?.let { throw ImageInputRejected(it) }
                            throw e
                        }
                    }
                }
            } catch (e: ProviderError) {
                if (e.billedUsage != null) throw e
                if (VisionCapability.imageCountRejection(e, images.size, videoFrameLimit ?: VisionCapability.RETRY_IMAGE_LIMIT)) {
                    throw ImageInputCountRejected(e, images.size)
                }
                VisionCapability.visionRejection(e, images.isNotEmpty())?.let { throw ImageInputRejected(it) }
                throw e
            }
            if (!completed) facts?.markInterrupted()
            ImageResponse(stream.response(completed), images.size)
        }
    }

    companion object {
        // Providers that rejected stream_options once keep the baseline body for the process.
        private val streamOptionsRejected = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

        private fun isStreamOptionsRejection(error: ProviderError): Boolean {
            val message = error as? ProviderError.ProviderMessage ?: return false
            val status = message.statusCode ?: return false
            if (status !in 400..499) return false
            val text = message.text.lowercase()
            return "stream_options" in text || "include_usage" in text || "stream options" in text
        }
    }

    private fun base(url: String): Request.Builder {
        val b = requestBuilder(url)
            .header("Authorization", "Bearer $apiKey")
        config.headers.sanitized().forEach { b.header(it.name, it.value) }
        return b
    }
}

internal fun openAiMessages(
    message: AgentMessage,
    images: Map<String, EncodedImage> = emptyMap(),
    replayReasoning: Boolean = true,
    provider: String? = null,
    model: String? = null,
): List<JsonObject> = when (message.role) {
    AgentRole.Context -> throw ProviderError.InvalidResponse("unprojected internal context")
    AgentRole.User -> listOf(buildJsonObject {
        put("role", "user")
        val attachments = ProviderVisionAttachments.userImages(message, images)
        if (attachments.isEmpty()) put("content", message.text) else put("content", buildJsonArray {
            add(buildJsonObject { put("type", "text"); put("text", message.text) })
            attachments.forEach { image ->
                add(buildJsonObject {
                    put("type", "image_url")
                    put("image_url", buildJsonObject { put("url", "data:${image.mime};base64,${image.base64}") })
                })
            }
        })
    })
    AgentRole.Assistant -> listOf(buildJsonObject {
        put("role", "assistant"); put("content", message.text)
        val reasoning = message.reasoning
        val wireProvider = provider ?: reasoning?.provider
        if (replayReasoning && reasoning != null && reasoning.text.isNotBlank() &&
            wireProvider in setOf("deepseek", "openrouter") &&
            (model == null || reasoning.model == model)) {
            put("reasoning_content", reasoning.text)
        }
        if (message.toolCalls.isNotEmpty()) put("tool_calls", buildJsonArray {
            message.toolCalls.forEach { call -> add(buildJsonObject {
                put("id", call.id); put("type", "function")
                put("function", buildJsonObject { put("name", call.name); put("arguments", ToolCallJson.replayText(call.arguments)) })
            }) }
        })
    })
    AgentRole.Tool -> buildList {
        message.toolResults.forEach { result -> add(buildJsonObject {
            put("role", "tool"); put("tool_call_id", result.callId); put("content", result.content)
        }) }
        val attached = message.toolResults.flatMap { ProviderVisionAttachments.toolImages(it, images) }
        if (attached.isNotEmpty()) add(buildJsonObject {
            put("role", "user")
            put("content", buildJsonArray {
                attached.forEach { (label, image) ->
                    add(buildJsonObject { put("type", "text"); put("text", label) })
                    add(buildJsonObject {
                        put("type", "image_url")
                        put("image_url", buildJsonObject {
                            put("url", "data:${image.mime};base64,${image.base64}")
                        })
                    })
                }
            })
        })
    }
}

internal class OpenAiAgentStream(
    private val onReasoning: (String) -> Unit = {},
    private val onDelta: (String) -> Unit,
    private val documentedCacheWrites: Boolean = false,
    private val model: String = "",
    private val provider: String = "openai",
    private val billingScope: String? = null,
    private val chess: Boolean = false,
) {
    private data class Pending(
        var id: String? = null,
        val name: StringBuilder = StringBuilder(),
        val arguments: StringBuilder = StringBuilder(),
    )
    private val text = StringBuilder()
    private val reasoning = StringBuilder()
    private val tools = sortedMapOf<Int, Pending>()
    private var usage: com.kaiser.rivet.agent.AgentUsage? = null
    private var finishReason: String? = null
    private var sawChoice = false
    internal val finalUsage get() = usage?.takeIf { finishReason != null || it.reportedCostUsd != null }
    internal val canRetryWithoutUsage: Boolean
        get() = usage == null && finishReason == null && text.isEmpty() && reasoning.isEmpty() && tools.isEmpty()

    fun accept(payload: String) {
        acceptProgress(payload)
    }

    internal var facts: AttemptFacts? = null

    fun acceptProgress(payload: String): Boolean {
        val root = parseJsonObject(payload) ?: throw ProviderError.InvalidResponse("invalid stream event")
        facts?.accept(root)
        openAiUsage(root, documentedCacheWrites, billingScope)?.let { usage = mergeUsage(usage, it) }
        root["error"]?.takeUnless { chess && it == JsonNull }?.let { error ->
            root.quotaFailure()?.let { throw it }
            val message = error.obj()?.get("message")?.str()
                ?: throw ProviderError.InvalidResponse("invalid stream error")
            throw providerMessage(message, error.obj()?.get("code")?.str())
        }
        val choices = root["choices"]?.arr() ?: return false
        val choice = choices.firstOrNull()?.obj()
        if (choice == null) {
            if (chess && choices.isNotEmpty()) throw ProviderError.InvalidResponse("invalid chess choice")
            return false
        }
        val delta = if (chess) {
            if (choices.size != 1 || finishReason != null) throw ProviderError.InvalidResponse("ambiguous chess reply")
            moveContent(choice).also { sawChoice = true }
        } else choice["delta"]?.obj()
        var progress = false
        choice["finish_reason"]?.str()?.let {
            progress = finishReason != it
            finishReason = it
        }
        if (delta == null) return progress
        (delta["reasoning_content"]?.str()?.takeIf { it.isNotEmpty() }
            ?: delta["reasoning"]?.str()?.takeIf { it.isNotEmpty() })?.let { value ->
            if (value.isNotBlank()) progress = true
            reasoning.append(value); onReasoning(value)
        }
        delta["content"]?.str()?.takeIf { it.isNotEmpty() }?.let { value ->
            if (value.isNotBlank()) progress = true
            text.append(value); onDelta(value)
        }
        delta["tool_calls"]?.arr()?.forEachIndexed { ordinal, element ->
            val value = element.obj() ?: throw ProviderError.InvalidResponse("invalid tool delta")
            val index = if (chess && choice["message"]?.obj() != null && "index" !in value) ordinal
                else value["index"]?.jsonPrimitive?.intOrNull
                    ?: throw ProviderError.InvalidResponse("tool index missing")
            val pending = tools.getOrPut(index) { Pending() }
            value["id"]?.str()?.takeIf { it.isNotBlank() }?.let {
                if (pending.id != it) progress = true
                pending.id = it
            }
            value["function"]?.obj()?.let { function ->
                function["name"]?.str()?.let {
                    if (it.isNotBlank()) progress = true
                    pending.name.append(it)
                }
                function["arguments"]?.str()?.let {
                    if (it.isNotBlank()) progress = true
                    pending.arguments.append(it)
                }
            }
        }
        return progress
    }

    private fun JsonObject.field(key: String) = get(key)?.takeUnless { it == JsonNull }

    // Some gateways return a complete message on the original stream request.
    private fun moveContent(choice: JsonObject): JsonObject? {
        val index = choice["index"]
        if (index != null && (index as? JsonPrimitive)?.intOrNull != 0) {
            throw ProviderError.InvalidResponse("unexpected chess choice")
        }
        val message = choice.field("message")
        val delta = choice.field("delta")
        if (message != null && (sawChoice || delta != null || choice["finish_reason"]?.str() == null)) {
            throw ProviderError.InvalidResponse("mixed chess reply")
        }
        val value = message ?: delta ?: return null
        val part = value.obj() ?: throw ProviderError.InvalidResponse("invalid chess content")
        if (part.field("role")?.let { it.str() != "assistant" } == true ||
            part.field("content")?.let { it.str() == null } == true ||
            part.field("refusal")?.let { it.str()?.isBlank() != true } == true ||
            part.field("function_call") != null ||
            part.field("tool_calls")?.arr() == null && part.field("tool_calls") != null) {
            throw ProviderError.InvalidResponse("not a chess answer")
        }
        return part
    }

    fun response(completed: Boolean = true): AgentResponse = withFinalUsage({ finalUsage }) {
        val reason = finishReason
        val expectedReason = if (tools.isEmpty()) "stop" else "tool_calls"
        if (reason != expectedReason) {
            val truncatedCalls = if (reason in setOf("length", "max_tokens") && tools.isNotEmpty()) {
                tools.entries.mapIndexed { idx, (_, pending) ->
                    val rawArgs = pending.arguments.toString()
                    val safeArgs = rawArgs.takeIf {
                        it.isNotBlank() && jsonNestingWithinLimit(it, 32) && parseJsonObject(it) != null
                    } ?: "{}"
                    AgentToolCall(
                        id = pending.id?.takeIf { it.isNotBlank() } ?: "_rivet_truncated_${idx + 1}",
                        name = pending.name.toString().takeIf { it.isNotBlank() } ?: "unknown_tool",
                        arguments = safeArgs,
                    )
                }
            } else emptyList()
            throw ProviderError.IncompleteGeneration(
                reason = reason ?: "missing finish reason",
                partialText = text.toString(),
                truncatedToolCalls = truncatedCalls,
            )
        }
        if (!completed && text.isEmpty() && tools.isEmpty()) {
            throw ProviderError.IncompleteGeneration("incomplete stream")
        }
        AgentResponse(
            text = text.toString(),
            toolCalls = tools.values.map { pending ->
                AgentToolCall(
                    pending.id?.takeIf { it.isNotBlank() }
                        ?: throw ProviderError.InvalidResponse("tool id missing"),
                    pending.name.toString().takeIf { it.isNotBlank() }
                        ?: throw ProviderError.InvalidResponse("tool name missing"),
                    pending.arguments.toString(),
                )
            },
            usage = usage,
            reasoning = reasoning.takeIf { it.isNotEmpty() }?.let { text ->
                AgentReasoning(provider, model,
                    listOf(AgentReasoningBlock(text.toString())))
            },
        )
    }
}

// Streaming providers often report prompt and cache counts on one chunk and output
// counts on a later chunk; merging keeps earlier cache evidence instead of erasing it.
internal fun mergeUsage(previous: AgentUsage?, next: AgentUsage): AgentUsage =
    if (previous == null) next else AgentUsage(
        inputTokens = next.inputTokens ?: previous.inputTokens,
        outputTokens = next.outputTokens ?: previous.outputTokens,
        cacheReadTokens = next.cacheReadTokens ?: previous.cacheReadTokens,
        reasoningTokens = next.reasoningTokens ?: previous.reasoningTokens,
        totalTokens = next.totalTokens ?: previous.totalTokens,
        cacheCreationTokens = next.cacheCreationTokens ?: previous.cacheCreationTokens,
        reportedCostUsd = next.reportedCostUsd ?: previous.reportedCostUsd,
    )

private fun reasoningEffort(
    type: ProviderType,
    model: String,
    level: ReasoningLevel,
): String? {
    if (level == ReasoningLevel.Default) return null
    if (type == ProviderType.OpenAi && !openAiSupportsReasoning(model)) return null
    // OpenRouter's accepted efforts stop at xhigh, so the two top steps of the ladder
    // share that value instead of being dropped or sent as names it refuses.
    if (type == ProviderType.OpenRouter &&
        (level == ReasoningLevel.Max || level == ReasoningLevel.Ultra)) return "xhigh"
    return level.wireEffort
}

private val ReasoningLevel.wireEffort: String
    get() = when (this) {
        ReasoningLevel.Low -> "low"
        ReasoningLevel.Medium -> "medium"
        ReasoningLevel.High -> "high"
        ReasoningLevel.XHigh -> "xhigh"
        ReasoningLevel.Max -> "max"
        ReasoningLevel.Ultra -> "ultra"
        ReasoningLevel.Default -> "off"
    }

internal fun extractModelContextWindow(model: JsonObject): Int? =
    listOfNotNull(
        model["context_length"].positiveInt(),
        model["top_provider"]?.obj()?.get("context_length").positiveInt(),
    ).minOrNull()
        ?: model["context_window"].positiveInt()
        ?: model["contextLength"].positiveInt()
        ?: model["max_context_length"].positiveInt()
        ?: model["max_model_len"].positiveInt()
        ?: model["max_input_tokens"].positiveInt()
        ?: model["input_token_limit"].positiveInt()
        ?: model["limits"]?.obj()?.let { limits ->
            limits["context_length"].positiveInt()
                ?: limits["context_window"].positiveInt()
                ?: limits["max_input_tokens"].positiveInt()
        }
        ?: model["architecture"]?.obj()?.get("context_length").positiveInt()

internal fun extractModelOutputLimit(model: JsonObject): Int? =
    model["top_provider"]?.obj()?.get("max_completion_tokens").positiveInt()
        ?: model["max_completion_tokens"].positiveInt()
        ?: model["max_output_tokens"].positiveInt()
        ?: model["maxOutputTokens"].positiveInt()
        ?: model["maxCompletionTokens"].positiveInt()
        ?: model["outputTokenLimit"].positiveInt()
        ?: model["output_token_limit"].positiveInt()
        ?: model["max_tokens"].positiveInt()
        ?: model["limits"]?.obj()?.let { limits ->
            limits["max_output_tokens"].positiveInt()
                ?: limits["max_completion_tokens"].positiveInt()
        }
