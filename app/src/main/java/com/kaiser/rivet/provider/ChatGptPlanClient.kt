package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentReasoning
import com.kaiser.rivet.agent.AgentReasoningBlock
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.ToolCallJson
import com.kaiser.rivet.agent.AgentUsage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal const val PLAN_USAGE_LIMIT_CODE = "subscription_sharing_usage_limit_exceeded"

internal val ProviderConfig.nativePlan: Boolean
    get() = type == ProviderType.ChatGptPlan &&
        Endpoints.openAiResponses(baseUrl) == "https://api.openai.com/v1/responses"

private val prefixModels = setOf("gpt-6.2-astra", "gpt-6.2-sol", "gpt-6.3-astra")

// Only schema object keys are unordered. Arrays, argument strings and tool receipts are not.
private fun stableSchema(value: JsonElement): JsonElement = when (value) {
    is JsonObject -> JsonObject(value.toSortedMap().mapValues { stableSchema(it.value) })
    is JsonArray -> JsonArray(value.map(::stableSchema))
    is JsonPrimitive -> value
}

// Sign in with ChatGPT (SIWC) inference client. Talks to the Responses API
// (POST /v1/responses), NOT /chat/completions — the wire format, SSE events,
// and model list shape are all different from OpenAiCompatibleClient.
// The access token arrives via the providerClient() factory's String slot;
// no token fields live in ProviderConfig.
internal class ChatGptPlanClient(
    private val config: ProviderConfig,
    private val accessToken: String,
    private val observe: (suspend (PlanReceipt) -> Unit)? = null,
) : ProviderClient {
    private var attempts: ProviderAttemptScope? = null

    internal fun tracking(scope: ProviderAttemptScope) =
        ChatGptPlanClient(config, accessToken, observe).also {
            it.attempts = scope
        }

    fun observing(sink: suspend (PlanReceipt) -> Unit): ChatGptPlanClient =
        if (config.nativePlan) ChatGptPlanClient(config, accessToken, sink).also { it.attempts = attempts } else this

    override suspend fun listModels(): List<ModelInfo> {
        val request = base(Endpoints.openAiModels(config.baseUrl)).get().build()
        http.quick().await(request).use { r ->
            if (!r.isSuccessful) throw httpError(r.code, r.errorText(), r.header("Retry-After"), r.headers.retryAfterMs())
            val text = r.readBoundedBody() ?: throw ProviderError.InvalidResponse("no body")
            return parseChatGptModels(text)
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
        val (messages, images) = withContext(Dispatchers.IO) {
            val source = ProviderMediaAttachments.prepare(wireMessages(request.messages), config, request.model).messages
            if (ProviderVisionAttachments.needsPreparation(source)) {
                ProviderVisionAttachments.prepare(source, VisionCapability.assess(config))
            } else source to emptyMap()
        }
        val (httpRequest, shot) = withContext(Dispatchers.Default) {
            // GPT-6.2+ renders top-level instructions after the last cacheable boundary.
            val prefix = config.nativePlan && request.model in prefixModels
            val tools = if (prefix) request.tools.sortedBy { it.name } else request.tools
            val body = buildJsonObject {
                put("model", request.model)
                if (!prefix && request.system.isNotEmpty()) put("instructions", request.system)
                put("store", false)
                put("stream", true)
                put("input", buildJsonArray {
                    if (prefix && request.system.isNotEmpty()) add(buildJsonObject {
                        put("role", "developer")
                        put("content", request.system)
                    })
                    messages.forEach { message ->
                        responsesInputItems(message, images).forEach(::add)
                    }
                })
                if (tools.isNotEmpty()) put("tools", buildJsonArray {
                    tools.forEach { tool -> add(buildJsonObject {
                        put("type", "function")
                        put("name", tool.name)
                        put("description", tool.description)
                        put("parameters", if (prefix) stableSchema(tool.parameters) else tool.parameters)
                    }) }
                })
                responsesEffort(request.reasoning)?.let { effort ->
                    put("reasoning", buildJsonObject { put("effort", effort) })
                }
                // SIWC preview rejects output caps. Manual values still reserve local context space.
                if (!config.nativePlan) config.resolvedManualMaxOutputTokens(request.model)?.let {
                    put("max_output_tokens", it)
                }
            }
            val built = base(Endpoints.openAiResponses(config.baseUrl))
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            built to BrowserShotDelivery.attached(messages, images)
        }
        val stream = ResponsesAgentStream(onReasoning = onReasoning, onDelta = onDelta, model = request.model)
        val exchanges = if (config.nativePlan) PlanExchanges() else null
        try {
            return attempts.attempt(config, request, shot, exchanges) { transport, facts ->
                stream.facts = facts
                transport.responsesSse(httpRequest, onEvent = stream::acceptEvent)
                val result = stream.response()
                if (config.nativePlan && result.text.isBlank() && result.toolCalls.isEmpty()) {
                    throw ProviderError.InvalidResponse("empty completed response", ProviderError.EmptyResponse.text())
                }
                result
            }
        } catch (failure: ProviderError) {
            val error = when {
                failure is ProviderError.OutputLimitExceeded ->
                    ProviderError.OutputLimitExceeded(failure.reportedLimitTokens, failure.attemptedTokens, canClamp = false)
                exchanges == null -> failure
                // Even a disconnect before the first response byte can hide billed work.
                // Once output started, keep the transport error so the turn lands as a
                // named connection/timeout stop instead of a generic incomplete reply.
                exchanges.mayHaveRun() && !stream.progressed &&
                    (failure is ProviderError.Network || failure is ProviderError.Timeout) ->
                    ProviderError.IncompleteGeneration("interrupted stream")
                failure is ProviderError.IncompleteGeneration && failure.truncatedToolCalls.isNotEmpty() ->
                    ProviderError.IncompleteGeneration(failure.reason, failure.partialText)
                stream.terminal != null && failure is ProviderError.ResourceExhausted ->
                    ProviderError.InvalidResponse("terminal capacity failure", failure.text())
                else -> failure
            }
            error.retainUsage(stream.finalUsage)
            throw error
        } finally {
            val retry = currentCoroutineContext()[ModelRetry] != null
            exchanges?.receipt(stream, retry, request.purpose)?.let { receipt ->
                withContext(NonCancellable) {
                    try { observe?.invoke(receipt) }
                    catch (_: Exception) { /* Diagnostics must not replay or invalidate a completed call. */ }
                }
            }
        }
    }

    private fun base(url: String): Request.Builder {
        val b = requestBuilder(url)
            .header("Authorization", "Bearer $accessToken")
        config.headers.sanitized().forEach { b.header(it.name, it.value) }
        return b
    }
}

// Responses API reasoning shape is a nested object, not the chat-completions
// `reasoning_effort` string. Every level now has its own value; Default omits the
// key entirely. A value this endpoint refuses comes back through the effort ladder.
private fun responsesEffort(level: ReasoningLevel): String? = when (level) {
    ReasoningLevel.Low -> "low"
    ReasoningLevel.Medium -> "medium"
    ReasoningLevel.High -> "high"
    ReasoningLevel.XHigh -> "xhigh"
    ReasoningLevel.Max -> "max"
    ReasoningLevel.Ultra -> "ultra"
    ReasoningLevel.Default -> null
}

// SIWC model list shape: {"models": [{slug, display_name, visibility}]}.
// Only visibility=="list" entries are user-selectable. Pure; unit-testable.
internal fun parseChatGptModels(text: String): List<ModelInfo> {
    val models = parseJsonObject(text)?.get("models")?.arr()
        ?: throw ProviderError.InvalidResponse("not a JSON object")
    return models.asSequence().mapNotNull { el ->
        val model = el.obj() ?: return@mapNotNull null
        if (model["visibility"]?.str() != "list") return@mapNotNull null
        val slug = model["slug"]?.str() ?: return@mapNotNull null
        ModelInfo(
            id = slug,
            label = model["display_name"]?.str() ?: slug,
            inputLimitTokens = extractModelContextWindow(model),
            outputLimitTokens = extractModelOutputLimit(model),
            supportsVision = true,
        )
    }.take(MAX_RETAINED_MODELS).sortedBy { it.id.lowercase() }.toList()
}

internal fun responsesInputItems(
    message: AgentMessage,
    images: Map<String, EncodedImage> = emptyMap(),
): List<JsonObject> = when (message.role) {
    AgentRole.Context -> throw ProviderError.InvalidResponse("unprojected internal context")
    AgentRole.User -> listOf(buildJsonObject {
        put("role", "user")
        val attachments = ProviderVisionAttachments.userImages(message, images)
        if (attachments.isEmpty()) put("content", message.text) else put("content", buildJsonArray {
            add(buildJsonObject { put("type", "input_text"); put("text", message.text) })
            attachments.forEach { image ->
                add(buildJsonObject {
                    put("type", "input_image")
                    put("image_url", "data:${image.mime};base64,${image.base64}")
                })
            }
        })
    })
    AgentRole.Assistant -> buildList {
        if (message.text.isNotEmpty()) add(buildJsonObject {
            put("role", "assistant"); put("content", message.text)
        })
        message.toolCalls.forEach { call -> add(buildJsonObject {
            put("type", "function_call")
            put("call_id", call.id)
            put("name", call.name)
            put("arguments", ToolCallJson.replayText(call.arguments))
        }) }
    }
    AgentRole.Tool -> buildList {
        message.toolResults.forEach { result ->
            add(buildJsonObject {
                put("type", "function_call_output")
                put("call_id", result.callId)
                put("output", result.content)
            })
        }
        val attached = message.toolResults.flatMap { ProviderVisionAttachments.toolImages(it, images) }
        if (attached.isNotEmpty()) add(buildJsonObject {
            put("role", "user")
            put("content", buildJsonArray {
                attached.forEach { (label, image) ->
                    add(buildJsonObject { put("type", "input_text"); put("text", label) })
                    add(buildJsonObject {
                        put("type", "input_image")
                        put("image_url", "data:${image.mime};base64,${image.base64}")
                    })
                }
            })
        })
    }
}

// Accumulates Responses API SSE events into an AgentResponse. Terminal state
// comes from the events themselves (completed/failed/incomplete) — this
// stream has no [DONE] sentinel, so EOF without a terminal event is a failure.
internal class ResponsesAgentStream(
    private val model: String = "",
    private val onReasoning: (String) -> Unit = {},
    private val onDelta: (String) -> Unit,
) {
    private data class PendingCall(
        var id: String? = null,
        var name: String? = null,
        val arguments: StringBuilder = StringBuilder(),
    )

    private val text = StringBuilder()
    private val reasoning = StringBuilder()
    private val toolCalls = sortedMapOf<Int, PendingCall>()
    @Volatile var progressed: Boolean = false
        private set
    @Volatile var finalUsage: AgentUsage? = null
        private set
    private var terminalError: ProviderError? = null
    @Volatile var terminal: PlanTerminal? = null
        private set

    internal var facts: AttemptFacts? = null

    fun acceptEvent(payload: String) {
        accept(payload)
        // A trailing error frame or disconnect must not replace a known quota refusal.
        (terminalError as? ProviderError.UsageLimit)?.let { throw it }
    }

    fun accept(payload: String) {
        val root = parseJsonObject(payload) ?: throw ProviderError.InvalidResponse("invalid stream event")
        facts?.accept(root)
        val type = root["type"]?.str()
        if (type == "response.failed" || type == "error" || root["error"]?.obj() != null) {
            root.quotaFailure()?.let { quota ->
                if (terminal == null) finish(PlanTerminal.Failed, root)
                if (terminal == PlanTerminal.Failed) {
                    terminalError = quota
                    return
                }
            }
        }
        if (terminal != null) throw ProviderError.InvalidResponse("event after terminal response")
        when (type) {
            "response.output_text.delta", "response.refusal.delta" -> {
                root["delta"]?.str()?.takeIf { it.isNotEmpty() }?.let { value ->
                    progressed = true
                    text.append(value); onDelta(value)
                }
            }
            "response.reasoning_summary_text.delta", "response.reasoning_text.delta", "response.reasoning.delta" -> {
                (root["delta"]?.str()?.takeIf { it.isNotEmpty() }
                    ?: root["delta"]?.obj()?.get("text")?.str()?.takeIf { it.isNotEmpty() })?.let { value ->
                    progressed = true
                    reasoning.append(value); onReasoning(value)
                }
            }
            "response.completed" -> finish(PlanTerminal.Completed, root)
            "response.failed" -> {
                finish(PlanTerminal.Failed, root)
                val error = root["response"]?.obj()?.get("error")?.obj()
                val code = error?.get("code")?.str()
                val message = error?.get("message")?.str()
                terminalError = providerMessage(message ?: "request failed", code)
            }
            "error" -> {
                finish(PlanTerminal.Failed, root)
                val error = root["error"]?.obj()
                val code = error?.get("code")?.str()
                    ?: error?.get("type")?.str()
                    ?: root["code"]?.str()
                val message = error?.get("message")?.str()
                    ?: root["message"]?.str()
                terminalError = providerMessage(message ?: "stream error", code)
            }
            "response.incomplete" -> {
                finish(PlanTerminal.Incomplete, root)
                val reason = root["response"]?.obj()
                    ?.get("incomplete_details")?.obj()?.get("reason")?.str()
                terminalError = ProviderError.IncompleteGeneration(reason ?: "incomplete")
            }
            "response.output_item.added" -> {
                val item = root["item"]?.obj() ?: return
                val type = item["type"]?.str()
                if (type != "function_call") return
                val index = root["output_index"]?.jsonPrimitive?.intOrNull ?: return
                progressed = true
                val pending = toolCalls.getOrPut(index) { PendingCall() }
                pending.id = item["call_id"]?.str() ?: item["id"]?.str()
                pending.name = item["name"]?.str()
                item["arguments"]?.str()?.let { pending.arguments.append(it) }
            }
            "response.output_item.done" -> {
                val item = root["item"]?.obj() ?: return
                val type = item["type"]?.str()
                if (type == "function_call") {
                    val index = root["output_index"]?.jsonPrimitive?.intOrNull
                    if (index != null) {
                        val pending = toolCalls.getOrPut(index) { PendingCall() }
                        if (pending.id == null) pending.id = item["call_id"]?.str() ?: item["id"]?.str()
                        if (pending.name == null) pending.name = item["name"]?.str()
                        if (pending.arguments.isEmpty()) {
                            item["arguments"]?.str()?.let { pending.arguments.append(it) }
                        }
                    }
                }
            }
            "response.function_call_arguments.delta" -> {
                val index = root["output_index"]?.jsonPrimitive?.intOrNull ?: return
                val pending = toolCalls.getOrPut(index) { PendingCall() }
                root["delta"]?.str()?.let { value ->
                    if (value.isNotEmpty()) progressed = true
                    pending.arguments.append(value)
                }
            }
        }
    }

    private fun finish(outcome: PlanTerminal, root: JsonObject) {
        finalUsage = root["response"]?.obj()?.get("usage")?.obj()?.let(::responsesUsage)
        terminal = outcome
    }

    fun response(): AgentResponse = withFinalUsage({ finalUsage }) {
        terminalError?.let { err ->
            if (err is ProviderError.IncompleteGeneration && err.isLengthCut && toolCalls.isNotEmpty()) {
                val truncatedCalls = toolCalls.entries.mapIndexed { idx, (_, pending) ->
                    val rawArgs = pending.arguments.toString()
                    val safeArgs = rawArgs.takeIf {
                        it.isNotBlank() && jsonNestingWithinLimit(it, 32) && parseJsonObject(it) != null
                    } ?: "{}"
                    AgentToolCall(
                        id = pending.id?.takeIf { it.isNotBlank() } ?: "_rivet_truncated_${idx + 1}",
                        name = pending.name?.takeIf { it.isNotBlank() } ?: "unknown_tool",
                        arguments = safeArgs,
                    )
                }
                throw ProviderError.IncompleteGeneration(
                    reason = err.reason,
                    partialText = text.toString(),
                    truncatedToolCalls = truncatedCalls,
                )
            }
            throw err
        }
        // An item ending does not certify the response, especially a pending tool call.
        if (terminal != PlanTerminal.Completed) throw ProviderError.IncompleteGeneration("incomplete stream")
        AgentResponse(
            text = text.toString(),
            toolCalls = toolCalls.values.map { pending ->
                AgentToolCall(
                    pending.id?.takeIf { it.isNotBlank() }
                        ?: throw ProviderError.InvalidResponse("tool id missing"),
                    pending.name?.takeIf { it.isNotBlank() }
                        ?: throw ProviderError.InvalidResponse("tool name missing"),
                    pending.arguments.toString(),
                )
            },
            usage = finalUsage,
            reasoning = reasoning.takeIf { it.isNotEmpty() }?.let { text ->
                AgentReasoning("chatgpt", model,
                    listOf(AgentReasoningBlock(text.toString())))
            },
        )
    }
}

internal enum class PlanTerminal { Completed, Failed, Incomplete }

private fun responsesUsage(usage: JsonObject): AgentUsage? {
    fun JsonObject.count(key: String): Long? =
        (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 }

    val input = usage.count("input_tokens")
    val output = usage.count("output_tokens")
    val total = usage.count("total_tokens")?.takeIf {
        input == null || output == null || (it >= input && it - input == output)
    }
    val details = usage["input_tokens_details"] as? JsonObject
    val read = details?.count("cached_tokens")
    val written = details?.count("cache_write_tokens")
    val validCache = input == null || (read ?: 0L) <= input - (written ?: 0L)
    val reasoning = (usage["output_tokens_details"] as? JsonObject)?.count("reasoning_tokens")
        ?.takeIf { output == null || it <= output }
    return AgentUsage(input, output, read.takeIf { validCache }, reasoning, total, written.takeIf { validCache })
        .takeUnless { it == AgentUsage() }
}

// SSE reader for the Responses API: same structure, bounds, and cancellation
// semantics as http.sse(), but terminal state is event-driven (the
// accumulator records completed/failed) instead of a [DONE] sentinel.
internal suspend fun OkHttpClient.responsesSse(
    request: Request,
    progressDeadlineMs: Long = SSE_PROGRESS_DEADLINE_MS,
    onEvent: (String) -> Unit,
) {
    sse(request, progressDeadlineMs, onEvent)
}
