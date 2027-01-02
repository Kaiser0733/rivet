package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.requireCurrentAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

// One client, one connection pool for the whole app. Model streams must not
// have a total deadline: a healthy model can think and stream far longer than
// any fixed cap. Non-streaming calls derive their caps with quick().
internal val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(300, TimeUnit.SECONDS) // SSE streams idle between deltas
    .writeTimeout(30, TimeUnit.SECONDS)
    .followRedirects(false)
    .followSslRedirects(false)
    .addInterceptor { chain ->
        try {
            chain.proceed(chain.request())
        } catch (e: SecurityException) {
            // Android socket permission failures otherwise escape OkHttp's
            // callback path as an uncaught dispatcher-thread exception.
            throw IOException("socket permission denied", e)
        }
    }
    .build()

// Non-streaming calls still need a total cap.
internal fun OkHttpClient.quick(): OkHttpClient =
    newBuilder()
        .callTimeout(10, TimeUnit.MINUTES)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

// Providers should return compact streamed deltas. These ceilings prevent a
// malformed endpoint from retaining an unbounded event or response on-device.
internal const val MAX_SSE_LINE_BYTES = 128 * 1024
internal const val MAX_SSE_RESPONSE_BYTES = 16 * 1024 * 1024
internal const val SSE_PROGRESS_DEADLINE_MS = 120_000L
// Large gateways (such as OpenRouter) return multi-megabyte model catalogs;
// allow up to 16 MiB on the wire and cap the retained model count in memory.
internal const val MAX_PROVIDER_JSON_BODY_BYTES = 16 * 1024 * 1024
internal const val MAX_RETAINED_MODELS = 2000
private const val MAX_ERROR_BODY_BYTES = 64 * 1024

internal fun monotonicMillis(): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())

internal fun Response.readBoundedBody(limitBytes: Int = MAX_PROVIDER_JSON_BODY_BYTES): String? {
    require(limitBytes > 0)
    val responseBody = body ?: return null
    if (responseBody.contentLength() > limitBytes) throw ProviderError.ResponseTooLarge()
    val source = responseBody.source()
    val bytes = Buffer()
    val limit = limitBytes.toLong()
    while (true) {
        val count = source.read(bytes, (limit + 1 - bytes.size).coerceAtLeast(1L))
        if (count < 0) break
        if (bytes.size > limit) throw ProviderError.ResponseTooLarge()
    }
    return bytes.readUtf8()
}

internal fun Response.errorText(): String? {
    val source = body?.source() ?: return null
    val bytes = Buffer()
    var remaining = MAX_ERROR_BODY_BYTES + 1L
    while (remaining > 0) {
        val read = source.read(bytes, remaining)
        if (read < 0) break
        remaining -= read
    }
    val value = bytes.readUtf8()
    return value.take(MAX_ERROR_BODY_BYTES / 4).dropLastWhile { it.isHighSurrogate() }
}

// Best-effort extraction of a human-readable message from any of the error
// body shapes in use ({"error":{"message"}}, {"error":"..."}, {"message"}).
internal fun errorBodyText(body: String?): String? {
    val obj = parseJsonObject(body ?: return null) ?: return null
    val errorElement = obj["error"]
    return errorElement?.obj()?.get("message")?.str()
        ?: errorElement?.str()
        ?: obj["message"]?.str()
}

internal fun errorBodyCode(body: String?, httpStatus: Int? = null): String? {
    val error = parseJsonObject(body ?: return null)?.get("error")?.obj()
    // Providers disagree on where the machine-readable code lives, and a numeric HTTP code
    // says nothing that the status line did not: prefer the first value that is a word.
    val values = listOf("status", "type", "code")
        .mapNotNull { key -> error?.get(key)?.str() }
    // A generic rate-limit type can accompany a definitive subscription code.
    if (httpStatus == 429 && PLAN_USAGE_LIMIT_CODE in values) return PLAN_USAGE_LIMIT_CODE
    return values.firstOrNull { value -> value.any(Char::isLetter) } ?: values.firstOrNull()
}

internal fun parseRetryAfter(value: String, nowMillis: Long = System.currentTimeMillis()): Long? {
    val header = value.trim()
    if (header.isEmpty()) return null
    val delay = header.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { (it * 1000).toLong() }
        ?: runCatching {
            java.time.ZonedDateTime.parse(header, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant().toEpochMilli() - nowMillis
        }.getOrNull()
        ?: runCatching {
            java.time.ZonedDateTime.parse(header, java.time.format.DateTimeFormatter.ofPattern(
                "EEE, dd-MMM-yy HH:mm:ss zzz", java.util.Locale.US))
                .toInstant().toEpochMilli() - nowMillis
        }.getOrNull()
        ?: runCatching {
            java.time.ZonedDateTime.parse(header, java.time.format.DateTimeFormatter.ofPattern(
                "EEE MMM d HH:mm:ss yyyy", java.util.Locale.US))
                .toInstant().toEpochMilli() - nowMillis
        }.getOrNull()
    return delay?.takeIf { it > 0 }
}

internal data class RateLimitLimits(val requestsPerMinute: Int? = null, val tokensPerMinute: Long? = null)

internal fun rateLimitLimits(body: String?): RateLimitLimits {
    val text = body.orEmpty()
    if (text.isBlank()) return RateLimitLimits()
    val root = parseJsonObject(text)
    fun jsonNumber(vararg keys: String): Long? {
        for (source in listOfNotNull(root, root?.get("error")?.obj())) {
            for (key in keys) {
                val value = source[key] ?: continue
                val parsed = (value as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?.trim()?.replace(",", "")?.toDoubleOrNull()
                if (parsed != null && parsed.isFinite() && parsed > 0) return parsed.toLong()
            }
        }
        return null
    }
    fun firstNumber(patterns: List<Regex>): Long? {
        for (pattern in patterns) {
            val match = pattern.find(text) ?: continue
            val raw = match.groupValues.drop(1).firstOrNull { it.isNotBlank() } ?: continue
            val parsed = raw.replace(",", "").toLongOrNull() ?: continue
            if (parsed > 0) return parsed
        }
        return null
    }
    val rpm = (jsonNumber(
        "requests_per_minute", "limit_requests_per_minute", "requestsPerMinute", "rpm",
    ) ?: firstNumber(listOf(
        Regex("""of\s+(\d+)\s+per\s+minute""", RegexOption.IGNORE_CASE),
        Regex("""(\d+)\s+(?:requests?|calls?)\s+per\s+minute""", RegexOption.IGNORE_CASE),
        Regex("""requests?\s+per\s+minute\b[^\d]{0,60}(\d[\d,]*)""", RegexOption.IGNORE_CASE),
        Regex("""limit\s+(?:of\s+)?(\d+)\s+(?:requests?\s+)?per\s+minute""", RegexOption.IGNORE_CASE),
    )))?.takeIf { it in 1..1_000_000L }?.toInt()
    val tpm = jsonNumber(
        "tokens_per_minute", "limit_tokens_per_minute", "tokensPerMinute", "tpm",
    ) ?: firstNumber(listOf(
        Regex("""tokens?\s+per\s+minute[^\d]{0,80}(\d[\d,]*)""", RegexOption.IGNORE_CASE),
        Regex("""limit[^\d]{0,30}(\d[\d,]*)[^\d]{0,50}tokens?\s+per\s+minute""", RegexOption.IGNORE_CASE),
        Regex("""\bTPM\b[^\d]{0,40}(\d[\d,]*)""", RegexOption.IGNORE_CASE),
        Regex("""(\d[\d,]*)\s+tokens?\s+per\s+minute""", RegexOption.IGNORE_CASE),
    ))
    return RateLimitLimits(rpm, tpm)
}

internal fun retryAfterMsFromBody(body: String?): Long? {
    val text = body.orEmpty()
    if (text.isBlank()) return null
    val root = parseJsonObject(text)
    if (root != null) {
        for (source in listOfNotNull(root, root["error"]?.obj())) {
            fun primitive(key: String) = (source[key] as? kotlinx.serialization.json.JsonPrimitive)?.content
            primitive("retry_after_ms")?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
                ?.let { return it.toLong() }
            for (key in listOf("retry_after", "retry_after_seconds", "retryAfter", "retryAfterSeconds")) {
                val raw = primitive(key)?.trim() ?: continue
                raw.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }?.let { return (it * 1000).toLong() }
                parseRetryAfter(raw)?.let { return it }
                parseDurationMillis(raw)?.let { return it }
            }
        }
        Regex("""["']?retryDelay["']?\s*:\s*["']([^"']+)["']""").find(text)?.groupValues?.get(1)
            ?.let(::parseDurationMillis)?.let { return it }
    }
    Regex("""(?i)\bretry[\s_-]?after\b\s*[=:]\s*["']?(\d+(?:\.\d+)?)""").find(text)?.groupValues?.get(1)
        ?.toDoubleOrNull()?.takeIf { it > 0 }?.let { return (it * 1000).toLong() }
    return null
}

private val COMPOUND_DURATION_REGEX = Regex("""^(?:\d+(?:\.\d+)?(?:ms|s|m|h))+$""")
private val DURATION_PART_REGEX = Regex("""(\d+(?:\.\d+)?)(ms|s|m|h)""")

private fun parseDurationMillis(raw: String): Long? {
    val value = raw.trim().lowercase(java.util.Locale.ROOT)
    if (value.isEmpty()) return null
    if (value.all { it.isDigit() }) {
        val seconds = value.toLongOrNull() ?: return null
        return if (seconds in 1L..99_999_999L) seconds * 1000L else null
    }
    if (!COMPOUND_DURATION_REGEX.matches(value)) return null
    var total = 0.0
    for (match in DURATION_PART_REGEX.findAll(value)) {
        val amount = match.groupValues[1].toDoubleOrNull() ?: return null
        if (!amount.isFinite()) return null
        total += when (match.groupValues[2]) {
            "ms" -> amount
            "s" -> amount * 1000.0
            "m" -> amount * 60_000.0
            "h" -> amount * 3_600_000.0
            else -> return null
        }
    }
    return if (total.isFinite() && total > 0.0) total.toLong().takeIf { it > 0L } else null
}

// Handles relative durations (12, 6s, 1m30s), Unix epoch seconds/millis, RFC 3339, and HTTP-dates.
// Ambiguous mid-range digit values (1e8..1e9-1) return null rather than freezing a lane for days.
internal fun parseResetHeaderMillis(value: String?, nowMillis: Long = System.currentTimeMillis()): Long? {
    val header = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (header.all { it.isDigit() }) {
        val number = header.toLongOrNull() ?: return null
        if (number <= 0L) return null
        return when {
            number >= 1_000_000_000_000L -> (number - nowMillis).takeIf { it > 0L }
            number >= 1_000_000_000L -> (number * 1000L - nowMillis).takeIf { it > 0L }
            number >= 100_000_000L -> null
            else -> number * 1000L
        }
    }
    parseDurationMillis(header)?.let { return it }
    runCatching { java.time.Instant.parse(header).toEpochMilli() - nowMillis }
        .getOrNull()?.let { return it.takeIf { delta -> delta > 0L } }
    runCatching { java.time.OffsetDateTime.parse(header).toInstant().toEpochMilli() - nowMillis }
        .getOrNull()?.let { return it.takeIf { delta -> delta > 0L } }
    return parseRetryAfter(header, nowMillis)
}

internal fun okhttp3.Headers.retryAfterMs(nowMillis: Long = System.currentTimeMillis()): Long? {
    get("Retry-After")?.let { parseRetryAfter(it, nowMillis) }?.let { return it }
    get("retry-after-ms")?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
        ?.let { return it.toLong() }
    get("x-ratelimit-reset-tokens")?.let { raw ->
        parseResetHeaderMillis(raw, nowMillis)?.let { return it }
    }
    return null
}

fun httpError(
    code: Int,
    body: String?,
    retryAfter: String? = null,
    retryAfterMillis: Long? = null,
): ProviderError {
    val retryAfterMs = retryAfterMillis ?: retryAfter?.let(::parseRetryAfter)
        ?: if (code == 429 || code == 503) retryAfterMsFromBody(body) else null
    val limits = if (code == 429) rateLimitLimits(body) else RateLimitLimits()
    val detail = errorBodyText(body)
    val providerCode = errorBodyCode(body, code)
    val evidence = ModelLimitEvidence.parse(code, body, providerCode)
    val quota = when (code) {
        200, 400, 402, 429 -> body?.let(::parseJsonObject)?.quotaFailure()
        else -> null
    }
    return when {
        // The body says what the key is missing (an unpaid plan, a disabled API, a region
        // block); the fixed sentence alone sent users to re-check a working key.
        code == 401 -> ProviderError.Unauthorized(detail)
        code == 403 -> ProviderError.Forbidden(detail)
        code in setOf(400, 413, 422) && evidence?.outputLimitTokens != null ->
            ProviderError.OutputLimitExceeded(
                evidence.outputLimitTokens,
                evidence.attemptedTokens,
            )
        code in setOf(400, 413, 422) && isContextOverflow(body.orEmpty()) ->
            ProviderError.ContextOverflow(evidence?.contextLimitTokens, evidence?.attemptedTokens, evidence?.limitKind ?: LimitKind.Unknown)
        quota != null -> quota
        // Resource exhaustion is the per-minute capacity signal, so it must be read before
        // the billing words: Google says "Quota exceeded … per minute" for a limit that
        // clears on its own, and "check your billing" is the wrong advice for it.
        code == 429 && isResourceExhausted(providerCode.orEmpty() + " " + detail.orEmpty()) ->
            ProviderError.ResourceExhausted(retryAfterMs, limits.requestsPerMinute, limits.tokensPerMinute)
        code == 429 && (providerCode == "rate_limit_exceeded" ||
            detail.orEmpty().contains("per minute", ignoreCase = true)) ->
            ProviderError.RateLimited(retryAfterMs, limits.requestsPerMinute, limits.tokensPerMinute)
        code == 429 && isExplicitUsageLimit(providerCode.orEmpty() + " " + detail.orEmpty()) ->
            ProviderError.UsageLimit()
        code == 429 && isUsageLimit(providerCode.orEmpty() + " " + detail.orEmpty()) -> ProviderError.UsageLimit()
        code == 429 -> ProviderError.RateLimited(retryAfterMs, limits.requestsPerMinute, limits.tokensPerMinute)
        code in 500..599 -> ProviderError.Server(code, detail, retryAfterMs)
        // Wrong-model bodies arrive as 400 or 404 depending on the service
        // (OpenAI 400 "model 'x' does not exist", others 404 with the id
        // in the message); check the body before assuming endpoint shape.
        detail?.let { isModelNotFound(code, it) } == true ->
            ProviderError.ModelNotFound(extractModelName(detail))
        code == 404 -> ProviderError.UnsupportedEndpoint()
        detail != null -> ProviderError.ProviderMessage(detail, code)
        else -> ProviderError.ProviderMessage("HTTP $code", code)
    }
}

// Carries what an `onEvent` callback threw past the read loop's parse-error handler.
private class StreamCallbackFailure(cause: Throwable) : Exception(cause)

internal fun providerMessage(message: String, code: String? = null): ProviderError {
    val combined = listOfNotNull(code, message).joinToString(" ")
    val lower = combined.lowercase(java.util.Locale.ROOT)
    val limits = rateLimitLimits(combined)
    return when {
        isContextOverflow(combined) -> {
            val evidence = ModelLimitEvidence.parse(null, message, code)
            ProviderError.ContextOverflow(evidence?.contextLimitTokens, evidence?.attemptedTokens, evidence?.limitKind ?: LimitKind.Unknown)
        }
        isResourceExhausted(combined) ->
            ProviderError.ResourceExhausted(null, limits.requestsPerMinute, limits.tokensPerMinute)
        isExplicitUsageLimit(combined) -> ProviderError.UsageLimit()
        isRateLimitSignal(lower) ->
            ProviderError.RateLimited(null, limits.requestsPerMinute, limits.tokensPerMinute)
        isUsageLimit(combined) -> ProviderError.UsageLimit()
        else -> ProviderError.ProviderMessage(message)
    }
}

private fun isExplicitUsageLimit(text: String): Boolean {
    val value = text.lowercase(java.util.Locale.ROOT)
    return "insufficient_quota" in value || "exceeded your current quota" in value ||
        "billing hard limit" in value || "credit_balance_exhausted" in value
}

private fun isRateLimitSignal(lower: String): Boolean =
    "rate_limit" in lower || "rate limit" in lower || "ratelimit" in lower ||
        "too many requests" in lower || "too_many_requests" in lower ||
        "slow down" in lower || "per minute" in lower || "per second" in lower ||
        Regex("""(^|[^0-9])429([^0-9]|$)""").containsMatchIn(lower)

private fun isUsageLimit(text: String): Boolean {
    val value = text.lowercase(java.util.Locale.ROOT)
    return "insufficient_quota" in value || "exceeded your current quota" in value ||
        "quota exceeded" in value || "billing hard limit" in value
}

private fun isContextOverflow(text: String): Boolean {
    val value = text.lowercase(java.util.Locale.ROOT)
    return listOf("context_length_exceeded", "model_context_window_exceeded", "context window exceeded",
        "context_window_exceeded", "maximum context length", "prompt is too long",
        "input token count exceeds", "request too large for context").any { it in value } ||
        Regex("""input token count\s*\(\s*[\d,]+\s*\)\s*exceeds\s*the maximum number of tokens allowed\s*\(\s*[\d,]+\s*\)""")
            .containsMatchIn(value) ||
        Regex("""input token count\s+is\s+[\d,]+\s+but\s+model\s+only\s+supports\s+up\s+to\s+[\d,]+""")
            .containsMatchIn(value) ||
        (("context window" in value || "context length" in value) &&
            ("exceed" in value || "too long" in value || "full" in value))
}

private fun isModelNotFound(code: Int, detail: String): Boolean {
    // A body that merely mentions "model" is not a missing model: "Invalid URL (GET /models)"
    // from a base URL without /v1 used to become "Model \"Invalid URL (GET /models)\" was not
    // found", walking the user into the model picker for a path problem. A model id has to
    // be named, either by one of the conventions below or by Anthropic's "model: <id>".
    if (code != 400 && code != 404) return false
    if (!detail.contains("model", ignoreCase = true)) return false
    val value = detail.lowercase(java.util.Locale.ROOT)
    return "model_not_found" in value || "unknown model" in value || "no such model" in value ||
        "could not find model" in value || (code == 404 && "model:" in value) ||
        ("model" in value && ("not found" in value || "does not exist" in value || "doesn't exist" in value))
}

private fun isResourceExhausted(text: String): Boolean {
    val value = text.lowercase(java.util.Locale.ROOT)
    return "resourceexhausted" in value || "resource_exhausted" in value ||
        "worker local total request limit reached" in value
}

private fun extractModelName(detail: String): String {
    Regex("""['"`]([\w.\-/:]+)['"`]""").find(detail)?.groupValues?.get(1)?.let { return it }
    return detail.take(60)
}

internal fun isUnsupportedReasoningError(error: ProviderError, requested: ReasoningLevel,
                                          effortWasSent: Boolean = true): Boolean {
    if (requested == ReasoningLevel.Default) return false
    if (error is ProviderError.UnsupportedConfiguration) return true
    val message = (error as? ProviderError.ProviderMessage)?.text ?: return false
    val value = message.lowercase(java.util.Locale.ROOT)
    val mentionsReasoning = listOf(
        "reasoning_effort", "reasoning effort", "reasoning.effort", "reasoning_level",
        "thinking_budget", "thinking budget", "thinking_config", "thinkingconfig",
        "budget_tokens", "output_config",
    ).any { it in value } ||
        (("reasoning" in value || "thinking" in value || "effort" in value) &&
            ("unsupported" in value || "not support" in value || "doesn't support" in value ||
                "does not support" in value || "invalid" in value || "unrecognized" in value ||
                "unknown" in value || "not allowed" in value || "allowed values" in value ||
                "valid values" in value || "must be one of" in value || "cannot be set" in value))
    if (mentionsReasoning) return true
    val wire = requested.wireName.lowercase(java.util.Locale.ROOT)
    if (wire in value && ("effort" in value || "reasoning" in value || "thinking" in value)) return true
    // Some endpoints reject an effort without naming it ("Invalid inference request. Check
    // the model's supported parameters and input limits."). Only a client-side rejection on
    // an effort that was actually sent may be read that way; a size problem or a complaint
    // about another field we send must not be blamed on the effort.
    //
    // The refusal can arrive twice as a ProviderMessage: from a non-2xx response, carrying
    // its status, and from an error event inside a 200 stream (providerMessage below), which
    // carries no status at all. The device showed the second shape, so a rule that demands a
    // 400 is blind exactly where it is needed.
    if (!effortWasSent) return false
    val status = (error as ProviderError.ProviderMessage).statusCode
    val clientSide = status == null || status in setOf(400, 422)
    return clientSide && looksLikeParameterRejection(value)
}

private val PARAMETER_REJECTION = listOf(
    "invalid inference request", "invalid request", "invalid parameter", "invalid value",
    "unsupported parameter", "unsupported value", "supported parameters", "bad request",
)

// An input that was too big is a size problem, not an effort problem.
private val SIZE_REJECTION = listOf(
    "too long", "too large", "too many tokens", "exceeds", "maximum context", "context length",
    "token count", "payload", "out of memory",
)

// A complaint about another request field must not be blamed on the effort either.
private val OTHER_FIELD_REJECTION = listOf(
    "temperature", "top_p", "top_k", "max_tokens", "max_output_tokens", "stream", "messages",
    "tools", "tool_choice", "image", "schema", "frequency_penalty", "presence_penalty",
    "response_format", "seed", "does not exist", "not found",
)

private fun looksLikeParameterRejection(value: String): Boolean =
    PARAMETER_REJECTION.any { it in value } &&
        SIZE_REJECTION.none { it in value } &&
        OTHER_FIELD_REJECTION.none { it in value }

fun networkError(e: IOException): ProviderError = when {
    e.cause is SecurityException -> ProviderError.Network("permission")
    e is UnknownHostException -> ProviderError.Network("dns")
    e is ConnectException -> ProviderError.Network("connect")
    // OkHttp only wraps ConnectException; Android can surface an unreachable route
    // from connect() as a plain SocketException before any request bytes are sent.
    e is NoRouteToHostException -> ProviderError.Network("connect")
    e is SocketException && e.message?.contains("unreachable", ignoreCase = true) == true ->
        ProviderError.Network("connect")
    e is SocketTimeoutException -> ProviderError.Timeout("socket")
    e is SSLException -> ProviderError.Network("tls")
    else -> ProviderError.Network(e.javaClass.simpleName)
}

internal fun requestBuilder(url: String): Request.Builder = try {
    Request.Builder().url(url)
} catch (e: IllegalArgumentException) {
    throw ProviderError.MalformedUrl(url)
}

internal suspend fun OkHttpClient.await(request: Request): Response = newCall(request).await()

internal suspend fun Call.await(): Response {
    requireCurrentAction()
    return suspendCancellableCoroutine { cont ->
        val terminal = AtomicBoolean(false)
        val deliveredResponse = AtomicReference<Response?>(null)
        cont.invokeOnCancellation {
            terminal.set(true)
            cancel()
            deliveredResponse.getAndSet(null)?.close()
        }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (terminal.compareAndSet(false, true)) {
                    cont.resumeWithException(networkError(e))
                }
            }

            override fun onResponse(call: Call, response: Response) {
                deliveredResponse.set(response)
                if (!terminal.compareAndSet(false, true)) {
                    deliveredResponse.compareAndSet(response, null)
                    response.close()
                    return
                }
                cont.resume(response) { response.close() }
            }
        })
    }
}

// A 200 whose body is not a stream is a normal reply or an error delivered to the streaming
// path. Reading it as SSE reported a truncation that never happened and threw the body away.
internal const val NOT_A_STREAM =
    "The provider sent a normal reply instead of a stream. Check that this is a streaming chat endpoint."

internal fun requireEventStream(response: okhttp3.Response) {
    val type = response.body?.contentType()
    if (type == null || type.toString().contains("event-stream", ignoreCase = true)) return
    val body = try { response.peekBody(MAX_ERROR_BODY_BYTES.toLong()).string() }
        catch (_: Exception) { "" }
    val failure = httpError(response.code, body, response.header("Retry-After"), response.headers.retryAfterMs())
    if (failure is ProviderError.UsageLimit || errorBodyText(body) != null) throw failure
    throw ProviderError.InvalidResponse("not a stream", NOT_A_STREAM)
}

// Reads an SSE body, invoking onEvent for each non-empty data payload.
// Coroutine cancellation cancels the OkHttp call and remains a
// CancellationException; callback completion can never resume twice.
internal suspend fun OkHttpClient.sse(
    request: Request,
    progressDeadlineMs: Long = SSE_PROGRESS_DEADLINE_MS,
    onEvent: (String) -> Unit,
): Boolean = sseWithProgress(request, progressDeadlineMs) {
    onEvent(it)
    true
}

// The decoder's boolean says whether an event advanced the reply, which keeps a
// lost connection from being treated as safely retryable before any model output.
internal suspend fun OkHttpClient.sseWithProgress(
    request: Request,
    progressDeadlineMs: Long = SSE_PROGRESS_DEADLINE_MS,
    allowJson: Boolean = false,
    reuseClaim: Boolean = false,
    onEvent: (String) -> Boolean,
): Boolean = coroutineScope {
    requireCurrentAction()
    val context = currentCoroutineContext()
    val reply = context[SingleReply]
    if (!reuseClaim) reply?.claim()
    val limit = minOf(reply?.maxBytes ?: MAX_SSE_RESPONSE_BYTES, MAX_SSE_RESPONSE_BYTES)
    val isolated = reply != null || context[SingleAttempt] != null
    val call = if (request.body != null) SingleAttempt.call(this@sseWithProgress, request, isolated)
        else newCall(request)
    // Streaming calls never carry a total deadline, whatever client they came
    // from. The idle read timeout and header watchdog still catch a dead stream.
    call.timeout().clearTimeout()
    // A model may think for minutes between deltas, and keep-alive comments are
    // still a live socket. Once headers arrive the read timeout owns an idle body;
    // the watchdog only bounds the wait for headers / first byte.
    val terminal = AtomicBoolean(false)
    val headersReceived = AtomicBoolean(false)
    val timer = launch(Dispatchers.Default) {
        delay(progressDeadlineMs)
        // Cancelling this scope cancels the in-flight call. Only the winner
        // publishes a result; stopping the turn stays ordinary cancellation.
        if (!headersReceived.get() && terminal.compareAndSet(false, true)) {
            throw ProviderError.Timeout("progress")
        }
    }
    val traffic = context[TrafficCall]
    try {
        call.readEvents(limit, terminal, allowJson, traffic, onHeaders = { headersReceived.set(true) }) { payload ->
            onEvent(payload)
        }
    } finally {
        timer.cancel()
    }
}

private suspend fun Call.readEvents(
    limit: Int,
    terminal: AtomicBoolean,
    allowJson: Boolean,
    traffic: TrafficCall?,
    onHeaders: () -> Unit,
    onEvent: (String) -> Boolean,
): Boolean {
    val call = this
    return suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation {
            terminal.set(true)
            call.cancel()
        }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (terminal.compareAndSet(false, true)) {
                    cont.resumeWithException(networkError(e))
                }
            }

            override fun onResponse(call: Call, response: Response) {
                traffic?.responseHeaders = response.headers
                onHeaders()
                response.use {
                    try {
                        if (!it.isSuccessful) throw httpError(it.code, it.errorText(),
                            it.header("Retry-After"), it.headers.retryAfterMs())
                        if (allowJson && it.body?.contentType()?.subtype == "json") {
                            val body = it.readBoundedBody(minOf(limit, 64 * 1024)) ?: throw ProviderError.EmptyResponse
                            if (!terminal.get()) onEvent(body)
                            if (terminal.compareAndSet(false, true)) cont.resume(true)
                            return
                        }
                        requireEventStream(it)
                        val source = it.body?.source() ?: throw ProviderError.InvalidResponse("no body")
                        var completed = false
                        var responseBytes = 0
                        while (!terminal.get()) {
                            val line = try {
                                source.readUtf8LineStrict(MAX_SSE_LINE_BYTES.toLong())
                            } catch (_: EOFException) {
                                if (source.buffer.size > MAX_SSE_LINE_BYTES) {
                                    throw ProviderError.ResponseTooLarge(event = true)
                                }
                                break
                            }
                            responseBytes += line.toByteArray(Charsets.UTF_8).size + 2
                            if (responseBytes > limit) {
                                throw ProviderError.ResponseTooLarge()
                            }
                            if (line.startsWith("data:")) {
                                val payload = line.removePrefix("data:").trim()
                                if (payload == "[DONE]") {
                                    completed = true
                                    break
                                }
                                if (payload.isNotEmpty()) {
                                    // A caller's callback is not provider output: when it
                                    // throws, its own error has to survive (a context-preparation
                                    // abort must not be reported as a provider that answered
                                    // with something unreadable). Wrapped so the parse-error
                                    // catch below cannot relabel it.
                                    if (!terminal.get()) {
                                        try {
                                            onEvent(payload)
                                        } catch (e: kotlinx.coroutines.CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            throw StreamCallbackFailure(e)
                                        }
                                    }
                                }
                            }
                        }
                        if (terminal.compareAndSet(false, true)) cont.resume(completed)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        if (terminal.compareAndSet(false, true)) cont.resumeWithException(e)
                    } catch (e: IOException) {
                        if (terminal.compareAndSet(false, true)) {
                            cont.resumeWithException(networkError(e))
                        }
                    } catch (e: ProviderError) {
                        if (terminal.compareAndSet(false, true)) cont.resumeWithException(e)
                    } catch (e: StreamCallbackFailure) {
                        // The wrapper is only built with a cause (its one construction site above),
                        // but `getCause()` is declared nullable: falling back to the wrapper keeps a
                        // real Throwable on the resume path instead of forcing null through it. The
                        // wrapper carries the same failure, so either way the caller sees a failure
                        // rather than a lost one.
                        if (terminal.compareAndSet(false, true)) cont.resumeWithException(e.cause ?: e)
                    } catch (_: Exception) {
                        if (terminal.compareAndSet(false, true)) {
                            cont.resumeWithException(ProviderError.InvalidResponse("malformed stream event"))
                        }
                    }
                }
            }
        })
    }
}
