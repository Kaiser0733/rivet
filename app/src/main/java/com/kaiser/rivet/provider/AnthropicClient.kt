package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentReasoning
import com.kaiser.rivet.agent.AgentReasoningBlock
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.ToolCallJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

// Anthropic Messages API in its native shape. Selected model metadata controls
// manual versus adaptive reasoning; legacy official-provider configs retain
// their documented model-family defaults.
internal class AnthropicClient(
    private val config: ProviderConfig,
    private val apiKey: String,
) : ProviderClient {
    private var attempts: ProviderAttemptScope? = null

    internal fun tracking(scope: ProviderAttemptScope) =
        AnthropicClient(config, apiKey).also {
            it.attempts = scope
        }

    override suspend fun listModels(): List<ModelInfo> {
        val root = requestBuilder(Endpoints.anthropicModels(config.baseUrl)).build().url
        val models = linkedMapOf<String, ModelInfo>()
        var afterId: String? = null
        repeat(10) {
            val url = root.newBuilder().addQueryParameter("limit", "1000").apply {
                afterId?.let { addQueryParameter("after_id", it) }
            }.build()
            val request = base(url.toString()).get().build()
            http.quick().await(request).use { r ->
                if (!r.isSuccessful) throw httpError(r.code, r.errorText(), r.header("Retry-After"), r.headers.retryAfterMs())
                val text = r.readBoundedBody() ?: throw ProviderError.InvalidResponse("no body")
                val page = parseJsonObject(text) ?: throw ProviderError.InvalidResponse("not a JSON object")
                val data = page["data"]?.arr() ?: throw ProviderError.InvalidResponse("missing model data")
                data.forEach { element ->
                    val model = element.obj() ?: return@forEach
                    val id = model["id"]?.str() ?: return@forEach
                    if (models.size >= MAX_RETAINED_MODELS && id !in models) return@forEach
                    val thinking = model["capabilities"]?.obj()?.get("thinking")?.obj()
                    val types = thinking?.get("types")?.obj()
                    models[id] = ModelInfo(
                        id,
                        model["display_name"]?.str() ?: id,
                        model["max_input_tokens"].positiveInt(),
                        AnthropicModelMetadata(
                            model = id,
                            baseUrl = config.baseUrl,
                            maxOutputTokens = model["max_tokens"].positiveInt(),
                            thinkingSupported = thinking?.get("supported").booleanValue(),
                            adaptiveThinkingSupported = types?.get("adaptive")?.obj()
                                ?.get("supported").booleanValue(),
                            manualThinkingSupported = types?.get("enabled")?.obj()
                                ?.get("supported").booleanValue(),
                        ),
                        supportsVision = VisionCapability.metadataVisionOrTrue(model),
                        inputModalities = InputCapability.metadata(model),
                    )
                }
                if (models.size >= MAX_RETAINED_MODELS || page["has_more"]?.jsonPrimitive?.booleanOrNull != true) {
                    return models.values.sortedBy { it.id.lowercase() }
                }
                val next = page["last_id"]?.str()
                    ?: throw ProviderError.InvalidResponse("missing model cursor")
                if (next == afterId) throw ProviderError.InvalidResponse("repeated model cursor")
                afterId = next
            }
        }
        throw ProviderError.InvalidResponse("model listing exceeds page limit")
    }

    override suspend fun testConnection(): TestResult {
        try {
            val models = listModels()
            return TestResult(true, "Reachable and authenticated. ${models.size} models listed.")
        } catch (e: ProviderError) {
            return when (e) {
                is ProviderError.UnsupportedEndpoint -> TestResult(
                    false,
                    "Provider reachable, but model listing is not available. Set the model manually.",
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
        val (messages, images) = withContext(Dispatchers.IO) {
            val source = ProviderMediaAttachments.prepare(wireMessages(request.messages), config, request.model).messages
            if (request.purpose == RequestPurpose.Chess) {
                source to request.chessImages
            } else if (ProviderVisionAttachments.needsPreparation(source)) {
                ProviderVisionAttachments.prepare(source, VisionCapability.assess(config))
            } else source to emptyMap()
        }
        val (httpRequest, shot) = withContext(Dispatchers.Default) {
            val body = requestBody(request.copy(messages = messages), images)
            val built = base(Endpoints.anthropicChat(config.baseUrl))
                .post(request.wireBody(body).toString().toRequestBody("application/json".toMediaType()))
                .build()
            built to BrowserShotDelivery.attached(messages, images)
        }
        val stream = AnthropicAgentStream(onReasoning, onDelta, request.model)
        return attempts.attempt(config, request, shot) { transport, facts ->
            stream.facts = facts
            val completed = withFinalUsage({ stream.finalUsage }) { transport.sse(httpRequest, onEvent = stream::accept) }
            stream.response(completed)
        }
    }

    internal fun requestBody(
        request: AgentRequest,
        images: Map<String, EncodedImage> = emptyMap(),
    ): JsonObject = buildJsonObject {
        put("model", request.model)
        put("stream", true)
        // Automatic five-minute caching is documented for the native Claude
        // endpoint. Unknown proxies retain their existing request contract.
        val endpoint = requestBuilder(Endpoints.anthropicChat(config.baseUrl)).build().url
        if (config.type == ProviderType.Anthropic && endpoint.scheme == "https" &&
            endpoint.host == "api.anthropic.com" && endpoint.port == 443 && endpoint.encodedPath == "/v1/messages" &&
            request.model.startsWith("claude-")) {
            put("cache_control", buildJsonObject { put("type", "ephemeral") })
        }
        val modelConfig = if (config.model == request.model) config else config.copy(
            model = request.model,
            anthropicModelMetadata = null,
            modelContextLimit = null,
            manualContextWindowTokens = config.manualContextWindowForModel(request.model),
            manualMaxOutputTokens = config.resolvedManualMaxOutputTokens(request.model),
        )
        val turnConfig = modelConfig.copy(reasoning = request.reasoning)
        val thinkingMode = if (request.reasoning == ReasoningLevel.Default) {
            AnthropicThinkingMode.Unsupported
        } else {
            anthropicThinkingMode(modelConfig)
        }
        val budget = if (thinkingMode == AnthropicThinkingMode.Manual)
            anthropicThinkingBudget(turnConfig) else 0
        if (thinkingMode == AnthropicThinkingMode.Manual && budget < MIN_MANUAL_THINKING_BUDGET) {
            throw ProviderError.UnsupportedConfiguration()
        }
        put("max_tokens", request.outputLimitOverride ?: anthropicOutputCeiling(turnConfig))
        if (request.system.isNotEmpty()) put("system", request.system)
        when (thinkingMode) {
            AnthropicThinkingMode.Manual -> put("thinking", buildJsonObject {
                put("type", "enabled")
                put("budget_tokens", budget)
            })
            AnthropicThinkingMode.Adaptive -> {
                put("thinking", buildJsonObject { put("type", "adaptive") })
                put("output_config", buildJsonObject {
                    put("effort", request.reasoning.anthropicEffort)
                })
            }
            AnthropicThinkingMode.Unsupported -> Unit
        }
        val wireMessages = wireMessages(request.messages)
        put("messages", buildJsonArray {
            wireMessages.forEach { m ->
                add(anthropicMessage(m, images, request.replayReasoning, request.model))
            }
        })
        if (request.tools.isNotEmpty()) put("tools", buildJsonArray {
            request.tools.forEach { tool -> add(buildJsonObject {
                put("name", tool.name); put("description", tool.description)
                put("input_schema", tool.parameters)
            }) }
        })
    }

    private fun base(url: String): Request.Builder {
        val b = requestBuilder(url)
            .header("x-api-key", apiKey)
            .header("anthropic-version", "2023-06-01")
        config.headers.sanitized().forEach { b.header(it.name, it.value) }
        return b
    }
}

private fun reasoningBlocks(message: AgentMessage, model: String?): List<JsonObject> {
    val reasoning = message.reasoning
    if (reasoning != null) {
        if (reasoning.provider != "anthropic" || model != null && reasoning.model != model) return emptyList()
        return reasoning.blocks.mapNotNull { block ->
            when {
                block.redacted && !block.signature.isNullOrBlank() -> buildJsonObject {
                    put("type", "redacted_thinking"); put("data", block.signature)
                }
                !block.redacted && !block.signature.isNullOrBlank() && block.text.isNotBlank() -> buildJsonObject {
                    put("type", "thinking"); put("thinking", block.text); put("signature", block.signature)
                }
                else -> null
            }
        }
    }
    // Sessions written before reasoning moved onto the message keep signatures here.
    val state = message.transportState?.let(::parseJsonObject) ?: return emptyList()
    if (state["provider"]?.str() != "anthropic") return emptyList()
    return state["blocks"]?.arr().orEmpty().mapNotNull { element ->
        val block = element.obj() ?: return@mapNotNull null
        when {
            block["type"]?.str() == "thinking" && !block["signature"]?.str().isNullOrBlank() -> buildJsonObject {
                put("type", "thinking"); put("thinking", block["thinking"]?.str().orEmpty())
                put("signature", block["signature"]?.str())
            }
            block["type"]?.str() == "redacted_thinking" && !block["data"]?.str().isNullOrBlank() -> buildJsonObject {
                put("type", "redacted_thinking"); put("data", block["data"]?.str())
            }
            else -> null
        }
    }
}

internal fun anthropicMessage(
    message: AgentMessage,
    images: Map<String, EncodedImage> = emptyMap(),
    replayReasoning: Boolean = true,
    model: String? = null,
): JsonObject = when (message.role) {
    AgentRole.Context -> throw ProviderError.InvalidResponse("unprojected internal context")
    AgentRole.User -> buildJsonObject {
        put("role", "user")
        val attachments = ProviderVisionAttachments.userImages(message, images)
        if (attachments.isEmpty()) put("content", message.text) else put("content", buildJsonArray {
            add(buildJsonObject { put("type", "text"); put("text", message.text) })
            attachments.forEach { image ->
                add(buildJsonObject {
                    put("type", "image")
                    put("source", buildJsonObject {
                        put("type", "base64"); put("media_type", image.mime); put("data", image.base64)
                    })
                })
            }
        })
    }
    AgentRole.Assistant -> buildJsonObject {
        put("role", "assistant")
        put("content", buildJsonArray {
            if (replayReasoning) reasoningBlocks(message, model).forEach(::add)
            if (message.text.isNotEmpty()) add(buildJsonObject { put("type", "text"); put("text", message.text) })
            message.toolCalls.forEach { call ->
                add(buildJsonObject {
                    put("type", "tool_use"); put("id", call.id); put("name", call.name)
                    put("input", ToolCallJson.replayObject(call.arguments))
                })
            }
        })
    }
    AgentRole.Tool -> buildJsonObject {
        put("role", "user")
        put("content", buildJsonArray { message.toolResults.forEach { result ->
            add(buildJsonObject {
                put("type", "tool_result"); put("tool_use_id", result.callId)
                val attached = ProviderVisionAttachments.toolImages(result, images)
                if (attached.isEmpty()) {
                    put("content", result.content)
                } else {
                    put("content", buildJsonArray {
                        add(buildJsonObject { put("type", "text"); put("text", result.content) })
                        attached.forEach { (label, image) ->
                            if (result.projectImages.isNotEmpty()) {
                                add(buildJsonObject { put("type", "text"); put("text", label) })
                            }
                            add(buildJsonObject {
                                put("type", "image")
                                put("source", buildJsonObject {
                                    put("type", "base64")
                                    put("media_type", image.mime)
                                    put("data", image.base64)
                                })
                            })
                        }
                    })
                }
                if (result.error) put("is_error", true)
            })
        } })
    }
}

internal class AnthropicAgentStream(
    private val onReasoning: (String) -> Unit = {},
    private val onDelta: (String) -> Unit,
    private val model: String = "",
) {
    private data class Tool(
        val id: String,
        val name: String,
        val initial: JsonObject,
        val fragments: StringBuilder = StringBuilder(),
    )
    private data class Thinking(
        val type: String,
        val thinking: StringBuilder = StringBuilder(),
        var signature: String? = null,
        var data: String? = null,
    )
    private val text = StringBuilder()
    private val tools = sortedMapOf<Int, Tool>()
    private val thinking = sortedMapOf<Int, Thinking>()
    private var usage: com.kaiser.rivet.agent.AgentUsage? = null
    internal var finalUsage: com.kaiser.rivet.agent.AgentUsage? = null
        private set
    private var messageStopped = false
    private var stopReason: String? = null

    internal var facts: AttemptFacts? = null

    fun accept(payload: String) {
        val root = parseJsonObject(payload) ?: throw ProviderError.InvalidResponse("invalid stream event")
        facts?.accept(root)
        when (root["type"]?.str()) {
            "message_stop" -> messageStopped = true
            "message_start" -> anthropicUsage(root["message"]?.obj() ?: root)?.let { usage = it }
            "message_delta" -> {
                root["delta"]?.obj()?.get("stop_reason")?.str()?.let { stopReason = it }
                anthropicUsage(root)?.let { delta ->
                    val prior = usage
                    usage = delta.copy(inputTokens = delta.inputTokens ?: prior?.inputTokens,
                        cacheReadTokens = delta.cacheReadTokens ?: prior?.cacheReadTokens,
                        cacheCreationTokens = delta.cacheCreationTokens ?: prior?.cacheCreationTokens)
                    if (stopReason != null && delta.outputTokens != null) finalUsage = usage
                }
            }
            "error" -> {
                root.quotaFailure()?.let { throw it }
                val message = root["error"]?.obj()?.get("message")?.str()
                    ?: throw ProviderError.InvalidResponse("stream error")
                throw providerMessage(message, root["error"]?.obj()?.get("type")?.str())
            }
            "content_block_start" -> {
                val index = root["index"]?.jsonPrimitive?.intOrNull
                    ?: throw ProviderError.InvalidResponse("content index missing")
                val block = root["content_block"]?.obj()
                    ?: throw ProviderError.InvalidResponse("content block missing")
                when (val type = block["type"]?.str()) {
                    "tool_use" -> tools[index] = Tool(
                        block["id"]?.str() ?: throw ProviderError.InvalidResponse("tool id missing"),
                        block["name"]?.str() ?: throw ProviderError.InvalidResponse("tool name missing"),
                        block["input"]?.obj() ?: buildJsonObject {},
                    )
                    "thinking", "redacted_thinking" -> {
                        val initial = block["thinking"]?.str().orEmpty()
                        thinking[index] = Thinking(
                            type,
                            thinking = StringBuilder(initial),
                            signature = block["signature"]?.str(),
                            data = block["data"]?.str(),
                        )
                        if (type == "thinking" && initial.isNotEmpty()) {
                            onReasoning(initial)
                        }
                    }
                }
            }
            "content_block_delta" -> {
                val index = root["index"]?.jsonPrimitive?.intOrNull
                    ?: throw ProviderError.InvalidResponse("content index missing")
                val delta = root["delta"]?.obj() ?: throw ProviderError.InvalidResponse("delta missing")
                when (delta["type"]?.str()) {
                    "text_delta" -> delta["text"]?.str()?.let { value -> text.append(value); onDelta(value) }
                    "input_json_delta" -> delta["partial_json"]?.str()?.let { tools[index]?.fragments?.append(it) }
                    "thinking_delta" -> delta["thinking"]?.str()?.let { value ->
                        thinking[index]?.thinking?.append(value)
                        if (value.isNotEmpty()) onReasoning(value)
                    }
                    "signature_delta" -> thinking[index]?.signature = delta["signature"]?.str()
                }
            }
        }
    }

    private fun reasoning(): AgentReasoning? {
        val blocks = thinking.values.mapNotNull { block ->
            when {
                block.type == "thinking" && !block.signature.isNullOrBlank() ->
                    AgentReasoningBlock(block.thinking.toString(), block.signature)
                block.type == "redacted_thinking" && block.data != null ->
                    AgentReasoningBlock("", block.data, redacted = true)
                else -> null
            }
        }
        return blocks.takeIf { it.isNotEmpty() }?.let {
            AgentReasoning("anthropic", model, it)
        }
    }

    private fun transportState(): String? {
        val blocks = thinking.values.map { block -> buildJsonObject {
            put("type", block.type)
            if (block.type == "thinking") {
                put("thinking", block.thinking.toString())
                block.signature?.let { put("signature", it) }
            } else block.data?.let { put("data", it) }
        } }
        return blocks.takeIf { it.isNotEmpty() }?.let { values -> buildJsonObject {
            put("provider", "anthropic")
            put("blocks", JsonArray(values))
        }.toString() }
    }

    fun response(completed: Boolean = false): AgentResponse = withFinalUsage({ finalUsage }) {
        val reason = stopReason
        if (tools.isNotEmpty() && reason != "tool_use" ||
            tools.isEmpty() && reason !in setOf("end_turn", "stop_sequence", "refusal")) {
            val truncatedCalls = if (reason == "max_tokens" && tools.isNotEmpty()) {
                tools.values.map { tool ->
                    val rawArgs = tool.fragments.toString().ifEmpty { tool.initial.toString() }
                    val safeArgs = rawArgs.takeIf {
                        it.isNotBlank() && jsonNestingWithinLimit(it, 32) && parseJsonObject(it) != null
                    } ?: "{}"
                    AgentToolCall(tool.id, tool.name, safeArgs)
                }
            } else emptyList()
            throw ProviderError.IncompleteGeneration(
                reason = reason ?: "missing stop reason",
                partialText = text.toString(),
                truncatedToolCalls = truncatedCalls,
                transportState = if (truncatedCalls.isNotEmpty()) transportState() else null,
            )
        }
        if (!messageStopped) facts?.markInterrupted()
        if (!messageStopped && !completed && text.isEmpty() && tools.isEmpty()) {
            throw ProviderError.IncompleteGeneration("incomplete stream")
        }
        val calls = tools.values.map { tool ->
            val arguments = tool.fragments.toString().ifEmpty { tool.initial.toString() }
            AgentToolCall(tool.id, tool.name, arguments)
        }
        AgentResponse(text.toString(), calls, transportState(), usage, reasoning())
    }
}

private val ReasoningLevel.anthropicEffort: String
    get() = when (this) {
        ReasoningLevel.Low -> "low"
        ReasoningLevel.Medium -> "medium"
        ReasoningLevel.High, ReasoningLevel.XHigh, ReasoningLevel.Max, ReasoningLevel.Ultra -> "high"
        ReasoningLevel.Default -> "high"
    }

internal fun anthropicOutputCeiling(config: ProviderConfig): Int {
    config.resolvedManualMaxOutputTokens()?.let { return it }
    val mode = anthropicThinkingMode(config)
    val legacyCeiling = when {
        mode == AnthropicThinkingMode.Adaptive ->
            config.trustedAnthropicModelMetadata()?.maxOutputTokens ?: DEFAULT_OUTPUT_TOKENS
        mode == AnthropicThinkingMode.Manual && config.reasoning != ReasoningLevel.Default ->
            DEFAULT_OUTPUT_TOKENS + config.reasoning.anthropicBudget
        else -> DEFAULT_OUTPUT_TOKENS
    }
    val outputLimit = config.resolvedMaxOutputTokens()
    // The Messages API requires max_tokens. Fall back only when there is no trusted maximum.
    val requested = config.requestOutputLimit() ?: minOf(legacyCeiling, outputLimit ?: legacyCeiling)
    val limits = config.resolveLimits()
    // A tight combined window must have room for both tool schemas and history.
    if (!limits.windowKnown || limits.input.semantics == LimitSemantics.InputOnly) return requested
    val window = limits.input.tokens
    return if (requested > window / 2) maxOf(1, window / 4) else requested
}

// Manual budgets leave the existing 8K response allowance when possible and
// never exceed Anthropic's max_tokens ceiling or its minimum 1K budget rule.
internal fun anthropicThinkingBudget(config: ProviderConfig): Int {
    if (config.reasoning == ReasoningLevel.Default ||
        anthropicThinkingMode(config) != AnthropicThinkingMode.Manual) return 0
    val outputCeiling = anthropicOutputCeiling(config)
    if (outputCeiling < MIN_MANUAL_THINKING_BUDGET * 2) return 0
    return minOf(
        config.reasoning.anthropicBudget,
        maxOf(MIN_MANUAL_THINKING_BUDGET, outputCeiling - DEFAULT_OUTPUT_TOKENS),
    )
}

// Legacy configs without fetched model metadata retain name-based capability checks.
internal fun anthropicOutputCeiling(model: String, reasoning: ReasoningLevel): Int =
    DEFAULT_OUTPUT_TOKENS + if (reasoning != ReasoningLevel.Default &&
        anthropicThinkingMode(model) == AnthropicThinkingMode.Manual) reasoning.anthropicBudget else 0

private val ReasoningLevel.anthropicBudget: Int
    get() = when (this) {
        ReasoningLevel.Low -> 2048
        ReasoningLevel.Medium -> 8192
        ReasoningLevel.High -> 32768
        ReasoningLevel.XHigh -> 49152
        ReasoningLevel.Max, ReasoningLevel.Ultra -> 65536
        ReasoningLevel.Default -> 8192
    }

private fun JsonElement?.booleanValue(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull

private const val DEFAULT_OUTPUT_TOKENS = 8192
private const val MIN_MANUAL_THINKING_BUDGET = 1024
