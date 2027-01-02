package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.MediaInput
import kotlinx.coroutines.CancellationException
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentReasoning
import com.kaiser.rivet.agent.AgentReasoningBlock
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.ToolCallJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

// Gemini generateContent in its native shape: model in the path, key in the
// x-goog-api-key header, SSE chunks that each carry a full response object.
// The editor exposes no Gemini reasoning control and this transport emits no
// reasoning configuration.
internal class GeminiClient(
    private val config: ProviderConfig,
    private val apiKey: String,
) : ProviderClient {
    private var attempts: ProviderAttemptScope? = null

    internal fun tracking(scope: ProviderAttemptScope) =
        GeminiClient(config, apiKey).also {
            it.attempts = scope
            it.inputConfig = inputConfig
            it.onInputObserved = onInputObserved
        }

    private var inputConfig = config
    var onInputObserved: suspend (String, InputModality, Boolean, Long) -> Unit = { _, _, _, _ -> }

    fun resolvedInputs(model: String): ResolvedInputs = InputCapability.resolve(inputConfig, model)

    override suspend fun listModels(): List<ModelInfo> {
        val endpoint = requestBuilder(Endpoints.geminiModels(config.baseUrl)).build().url
        val models = linkedMapOf<String, ModelInfo>()
        val seenPageTokens = mutableSetOf<String>()
        var pageToken: String? = null
        repeat(GEMINI_MODEL_PAGE_LIMIT) {
            val url = endpoint.newBuilder().addQueryParameter("pageSize", "1000").apply {
                pageToken?.let { addQueryParameter("pageToken", it) }
            }.build()
            val request = base(url.toString()).get().build()
            http.quick().await(request).use { r ->
                if (!r.isSuccessful) throw httpError(r.code, r.errorText(), r.header("Retry-After"), r.headers.retryAfterMs())
                val text = r.readBoundedBody() ?: throw ProviderError.InvalidResponse("no body")
                val page = parseJsonObject(text) ?: throw ProviderError.InvalidResponse("not a JSON object")
                val entries = page["models"]?.arr() ?: throw ProviderError.InvalidResponse("missing models")
                entries.forEach { element ->
                    if (models.size >= MAX_RETAINED_MODELS) return@forEach
                    val model = element.obj() ?: return@forEach
                    if ("generateContent" !in (model["supportedGenerationMethods"]?.arr()
                            ?.mapNotNull { it.str() } ?: emptyList())) return@forEach
                    val name = model["name"]?.str() ?: return@forEach
                    val id = name.removePrefix("models/")
                    models.putIfAbsent(id, ModelInfo(
                        id, model["displayName"]?.str() ?: name, model["inputTokenLimit"].positiveInt(),
                        outputLimitTokens = model["outputTokenLimit"].positiveInt(),
                        supportsVision = VisionCapability.metadataVisionOrTrue(model),
                        inputModalities = InputCapability.metadata(model),
                    ))
                }
                if (models.size >= MAX_RETAINED_MODELS) {
                    return models.values.sortedBy { it.id.lowercase() }
                }
                val next = page["nextPageToken"] ?: return models.values.sortedBy { it.id.lowercase() }
                val nextToken = next.str()?.takeIf { it.isNotBlank() }
                    ?: throw ProviderError.InvalidResponse("invalid next page token")
                if (!seenPageTokens.add(nextToken)) {
                    throw ProviderError.InvalidResponse("repeated page token")
                }
                pageToken = nextToken
            }
        }
        throw ProviderError.InvalidResponse("model listing exceeds page limit")
    }

    override suspend fun testConnection(): TestResult {
        try {
            val models = listModels()
            return TestResult(true, "Reachable and authenticated. ${models.size} models listed.")
        } catch (e: ProviderError) {
            return TestResult(false, e.text())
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
        val (messages, images, media) = withContext(Dispatchers.IO) {
            val source = wireMessages(request.messages)
            val (visionMessages, encodedImages) = if (request.purpose == RequestPurpose.Chess) {
                source to request.chessImages
            } else if (ProviderVisionAttachments.needsPreparation(source)) {
                ProviderVisionAttachments.prepare(source, VisionCapability.assess(config))
            } else source to emptyMap()
            val preparedMedia = ProviderMediaAttachments.prepare(visionMessages, inputConfig, request.model)
            Triple(visionMessages, encodedImages, preparedMedia)
        }
        val sent = media.payloads.keys.map { it.modality }.toSet()
        val response = try {
            stream(request, media, images, onReasoning, onDelta)
        } catch (error: ProviderError) {
            val rejected = InputCapability.rejectedInput(error, sent)
                ?.takeIf { InputCapability.canLearn(inputConfig, request.model, it) } ?: throw error
            observeInput(request.model, rejected, false)
            val retry = withContext(Dispatchers.IO) {
                ProviderMediaAttachments.prepare(messages, inputConfig, request.model, omit = rejected)
            }
            val reply = stream(request, retry, images, onReasoning, onDelta)
            val note = "This model rejected the ${rejected.label.lowercase()} attachment."
            return reply.copy(text = listOf(note, reply.text).filter(String::isNotBlank).joinToString("\n\n"))
        }
        for (input in sent) {
            if (InputCapability.canLearn(inputConfig, request.model, input)) observeInput(request.model, input, true)
        }
        return response
    }

    private suspend fun observeInput(model: String, input: InputModality, accepted: Boolean) {
        val now = System.currentTimeMillis()
        val previous = inputConfig.inputLearning[model]?.get(input)
        if (accepted && previous?.supportsVision == true && now < previous.expiresAt) return
        inputConfig = InputCapability.learn(inputConfig, model, config.baseUrl, input, accepted, now)
        try {
            onInputObserved(model, input, accepted, now)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A failed settings write does not invalidate the reply.
        }
    }

    private suspend fun stream(
        request: AgentRequest, media: PreparedMedia, images: Map<String, EncodedImage>,
        onReasoning: (String) -> Unit, onDelta: (String) -> Unit,
    ): AgentResponse {
        val (httpRequest, shot) = withContext(Dispatchers.Default) {
            val body = buildJsonObject {
                put("contents", buildJsonArray {
                    media.messages.forEach { m ->
                        add(geminiMessage(m, images, media.payloads, request.replayReasoning, request.model))
                    }
                })
                if (request.system.isNotEmpty()) {
                    put("systemInstruction", buildJsonObject {
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", request.system) })
                        })
                    })
                }
                if (request.tools.isNotEmpty()) put("tools", buildJsonArray {
                    add(buildJsonObject { put("functionDeclarations", buildJsonArray {
                        request.tools.forEach { tool -> add(buildJsonObject {
                            put("name", tool.name); put("description", tool.description)
                            put("parametersJsonSchema", tool.parameters)
                        }) }
                    }) })
                })
                (if (request.purpose == RequestPurpose.Chess) request.outputLimitOverride
                    else request.outputLimitOverride ?: config.requestOutputLimit(request.model))?.let { maxOutput ->
                    put("generationConfig", buildJsonObject {
                        put("maxOutputTokens", maxOutput)
                    })
                }
            }
            val built = base(Endpoints.geminiChat(config.baseUrl, request.model))
                .post(request.wireBody(body, "contents").toString().toRequestBody("application/json".toMediaType()))
                .build()
            built to BrowserShotDelivery.attached(media.messages, images)
        }
        val stream = GeminiAgentStream(onReasoning, onDelta, request.model)
        return attempts.attempt(config, request, shot) { transport, facts ->
            stream.facts = facts
            val completed = withFinalUsage({ stream.finalUsage }) { transport.sse(httpRequest, onEvent = stream::accept) }
            stream.response(completed)
        }
    }

    private fun base(url: String): Request.Builder {
        val b = requestBuilder(url)
            .header("x-goog-api-key", apiKey)
        config.headers.sanitized().forEach { b.header(it.name, it.value) }
        return b
    }
}

internal fun geminiMessage(
    message: AgentMessage,
    images: Map<String, EncodedImage> = emptyMap(),
    media: Map<MediaInput, String> = emptyMap(),
    replayReasoning: Boolean = true,
    model: String? = null,
): JsonObject {
    val state = message.transportState?.let { raw ->
        parseJsonObject(raw)
    } ?: buildJsonObject {}
    val signatures = state.takeIf { it["provider"]?.str() == "gemini" }
        ?.get("call_signatures")?.obj() ?: buildJsonObject {}
    val textSignature = state.takeIf { it["provider"]?.str() == "gemini" }
        ?.get("text_signature")?.str()
    return when (message.role) {
        AgentRole.Context -> throw ProviderError.InvalidResponse("unprojected internal context")
        AgentRole.User -> buildJsonObject {
            put("role", "user")
            put("parts", buildJsonArray {
                add(buildJsonObject { put("text", message.text) })
                ProviderVisionAttachments.userImages(message, images).forEach { image ->
                    add(buildJsonObject { put("inlineData", buildJsonObject {
                        put("mimeType", image.mime); put("data", image.base64)
                    }) })
                }
                message.mediaInputs.forEach { input -> media[input]?.let { add(geminiMediaPart(input.mime, it)) } }
            })
        }
        AgentRole.Assistant -> buildJsonObject {
            put("role", "model")
            put("parts", buildJsonArray {
                if (replayReasoning) {
                    val reasoning = message.reasoning
                    if (reasoning != null && reasoning.provider == "gemini" &&
                        (model == null || reasoning.model == model)) {
                        reasoning.blocks.forEach { block ->
                            val signature = block.signature
                            if (!block.redacted && block.text.isNotBlank() && !signature.isNullOrBlank()) {
                                add(buildJsonObject {
                                    put("text", block.text)
                                    put("thought", true)
                                    put("thoughtSignature", signature)
                                })
                            }
                        }
                    }
                }
                if (message.text.isNotEmpty() || textSignature != null) add(buildJsonObject {
                    put("text", message.text)
                    textSignature?.let { put("thoughtSignature", it) }
                })
                message.toolCalls.forEach { call ->
                    add(buildJsonObject {
                        put("functionCall", buildJsonObject {
                            if (!call.id.startsWith(GEMINI_LOCAL_ID_PREFIX)) put("id", call.id)
                            put("name", call.name); put("args", ToolCallJson.replayObject(call.arguments))
                        })
                        signatures[call.id]?.str()?.let { put("thoughtSignature", it) }
                    })
                }
            })
        }
        AgentRole.Tool -> buildJsonObject {
            put("role", "user")
            put("parts", buildJsonArray { message.toolResults.forEach { result ->
                val response = parseJsonObject(result.content)
                    ?: buildJsonObject { put("output", result.content) }
                add(buildJsonObject { put("functionResponse", buildJsonObject {
                    if (!result.callId.startsWith(GEMINI_LOCAL_ID_PREFIX)) put("id", result.callId)
                    put("name", result.name); put("response", response)
                }) })
                ProviderVisionAttachments.toolImages(result, images, "Screenshot for").forEach { (label, image) ->
                    add(buildJsonObject { put("text", label) })
                    add(buildJsonObject { put("inlineData", buildJsonObject {
                        put("mimeType", image.mime); put("data", image.base64)
                    }) })
                }
                result.mediaInputs.forEach { input -> media[input]?.let { add(geminiMediaPart(input.mime, it)) } }
            } })
        }
    }
}

private fun geminiMediaPart(mime: String, data: String): JsonObject = buildJsonObject {
    put("inlineData", buildJsonObject { put("mimeType", mime); put("data", data) })
}

internal class GeminiAgentStream(
    private val onReasoning: (String) -> Unit = {},
    private val onDelta: (String) -> Unit,
    private val model: String = "",
) {
    private val text = StringBuilder()
    private val reasoningBlocks = mutableListOf<AgentReasoningBlock>()
    private val calls = mutableListOf<AgentToolCall>()
    private val signatures = linkedMapOf<String, String>()
    private var textSignature: String? = null
    private var usage: com.kaiser.rivet.agent.AgentUsage? = null
    internal var finalUsage: com.kaiser.rivet.agent.AgentUsage? = null
        private set
    private var finished = false
    private var finishReason: String? = null

    internal var facts: AttemptFacts? = null

    fun accept(payload: String) {
        val root = parseJsonObject(payload) ?: throw ProviderError.InvalidResponse("invalid stream event")
        facts?.accept(root)
        if (root["error"] != null) root.quotaFailure()?.let { throw it }
        root["error"]?.obj()?.get("message")?.str()?.let {
            throw providerMessage(it, root["error"]?.obj()?.get("status")?.str())
        }
        val report = geminiUsage(root)
        if (report != null) usage = report
        val candidate = root["candidates"]?.arr()?.firstOrNull()?.obj()
        candidate?.get("finishReason")?.str()?.let {
            finishReason = it
            finished = true
        }
        if (finished && report != null) finalUsage = report
        val parts = candidate?.get("content")?.obj()?.get("parts")?.arr() ?: return
        parts.forEach { element ->
            val part = element.obj() ?: throw ProviderError.InvalidResponse("invalid response part")
            val isThought = (part["thought"] as? JsonPrimitive)?.booleanOrNull == true
            val signature = part["thoughtSignature"]?.str()?.takeIf { it.isNotBlank() }
            part["text"]?.str()?.let { value ->
                if (value.isNotEmpty()) {
                    if (isThought) {
                        onReasoning(value)
                        reasoningBlocks += AgentReasoningBlock(value, signature)
                    } else { text.append(value); onDelta(value) }
                }
            }
            val function = part["functionCall"]?.obj()
            if (function == null) {
                if (!isThought) signature?.let { textSignature = it }
            } else {
                val id = function["id"]?.str()?.takeIf { it.isNotBlank() }
                    ?: "$GEMINI_LOCAL_ID_PREFIX${calls.size + 1}"
                val name = function["name"]?.str()?.takeIf { it.isNotBlank() }
                    ?: throw ProviderError.InvalidResponse("function name missing")
                val args = function["args"]?.let { value ->
                    when (value) {
                        is JsonObject -> value.toString()
                        is JsonPrimitive -> if (value is JsonNull) "{}" else value.content
                        else -> value.toString()
                    }
                } ?: "{}"
                calls += AgentToolCall(id, name, args)
                part["thoughtSignature"]?.str()?.let { signatures[id] = it }
            }
        }
    }

    private fun transportState(): String? =
        signatures.takeIf { it.isNotEmpty() }.let { values ->
            if (values == null && textSignature == null) null else buildJsonObject {
                put("provider", "gemini")
                values?.let { callSignatures -> put("call_signatures", buildJsonObject {
                    callSignatures.forEach { (id, signature) -> put(id, signature) }
                }) }
                textSignature?.let { put("text_signature", it) }
            }.toString()
        }

    fun response(completed: Boolean = false): AgentResponse = withFinalUsage({ finalUsage }) {
        if (!finished || finishReason != "STOP") {
            val truncatedCalls = if (finishReason == "MAX_TOKENS" && calls.isNotEmpty()) {
                calls.toList()
            } else emptyList()
            throw ProviderError.IncompleteGeneration(
                reason = finishReason ?: "missing finish reason",
                partialText = text.toString(),
                truncatedToolCalls = truncatedCalls,
                transportState = if (truncatedCalls.isNotEmpty()) transportState() else null,
            )
        }
        if (!completed && text.isEmpty() && calls.isEmpty() && textSignature == null) {
            throw ProviderError.IncompleteGeneration("incomplete stream")
        }
        AgentResponse(
            text.toString(),
            calls.toList(),
            transportState(),
            usage,
            reasoningBlocks.takeIf { it.isNotEmpty() }
                ?.let { AgentReasoning("gemini", model, it) },
        )
    }
}

internal const val GEMINI_LOCAL_ID_PREFIX = "_rivet_gemini_"
private const val GEMINI_MODEL_PAGE_LIMIT = 20
