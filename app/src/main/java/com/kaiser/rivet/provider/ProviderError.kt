package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentUsage
import java.time.Instant
import kotlin.random.Random

sealed class ProviderError(message: String) : Exception(message) {
    internal var billedUsage: AgentUsage? = null
        private set

    internal fun retainUsage(usage: AgentUsage?) {
        // EmptyResponse is shared across requests.
        if (this !== EmptyResponse && usage != null) billedUsage = usage
    }

    class Unauthorized(val detail: String? = null) : ProviderError("unauthorized")
    class Forbidden(val detail: String? = null) : ProviderError("forbidden")
    open val retryAfterMs: Long? get() = null
    open val limitRequestsPerMinute: Int? get() = null
    open val limitTokensPerMinute: Long? get() = null

    class RateLimited(
        override val retryAfterMs: Long? = null,
        override val limitRequestsPerMinute: Int? = null,
        override val limitTokensPerMinute: Long? = null,
    ) : ProviderError("rate limited")
    class ResourceExhausted(
        override val retryAfterMs: Long? = null,
        override val limitRequestsPerMinute: Int? = null,
        override val limitTokensPerMinute: Long? = null,
    ) : ProviderError("resource exhausted")
    class UsageLimit(
        internal val windowMinutes: Long? = null,
        internal val resetAt: Instant? = null,
    ) : ProviderError("provider usage limit") {
        companion object {
            internal const val TITLE = "Usage limit reached"
        }
    }
    class ContextOverflow(
        val reportedLimitTokens: Int? = null,
        val attemptedTokens: Long? = null,
        val inputLimitKind: LimitKind = LimitKind.Unknown,
    ) : ProviderError("context overflow")
    class OutputLimitExceeded(
        val reportedLimitTokens: Int? = null,
        val attemptedTokens: Long? = null,
        val canClamp: Boolean = true,
    ) : ProviderError("output limit exceeded")
    class ModelNotFound(val model: String) : ProviderError("model not found: $model")
    class UnsupportedEndpoint : ProviderError("endpoint not supported")
    class UnsupportedConfiguration : ProviderError("unsupported generation configuration")
    class MalformedUrl(val url: String) : ProviderError("malformed url")
    class Network(val reason: String) : ProviderError("network: $reason")
    // Socket inactivity and absence of stream progress are diagnosed separately.
    class Timeout(val stage: String = "idle") : ProviderError("timeout")
    class InvalidResponse(val detail: String, val userText: String? = null) : ProviderError("invalid response: $detail")
    class IncompleteGeneration(
        val reason: String,
        val partialText: String = "",
        val truncatedToolCalls: List<AgentToolCall> = emptyList(),
        val transportState: String? = null,
    ) : ProviderError("generation incomplete: $reason") {
        val isLengthCut: Boolean
            get() = reason in setOf("length", "max_tokens", "MAX_TOKENS", "max_output_tokens")
    }
    class ResponseTooLarge(val event: Boolean = false) : ProviderError("provider response exceeded Rivet's size limit") {
        internal var browserShotPath: String? = null
        val limitText get() = if (event) "A reply event exceeded Rivet's 128 KiB limit."
            else "This reply hit Rivet's 16 MB response limit."
    }
    class ContextUnfit(val model: String? = null) : ProviderError("context does not fit this model")
    class Server(
        val status: Int,
        val detail: String? = null,
        override val retryAfterMs: Long? = null,
    ) : ProviderError("server error: $status")
    object EmptyResponse : ProviderError("empty response")
    class ProviderMessage(val text: String, val statusCode: Int? = null) : ProviderError(text)

    // Keep provider wire messages out of normal Chat; they may contain
    // implementation details or request fragments.
    fun text(): String = when (this) {
        is Unauthorized -> "Authentication failed. Check the API key." + said(detail)
        is Forbidden -> "The provider rejected access for this key." + said(detail)
        is RateLimited -> "Rate limited by the provider. Wait a moment and try again."
        is ResourceExhausted -> "The provider's request capacity is exhausted. Wait before trying again or choose another model."
        is UsageLimit -> description()
        is ContextOverflow -> "The model's context is full. Rivet could not reduce this request enough to continue."
        is OutputLimitExceeded -> if (canClamp)
            "The model's output limit is lower than Rivet requested. Rivet will use the smaller limit next time."
        else "ChatGPT rejected the output limit. Rivet can't lower it on this connection."
        is ModelNotFound -> "Model \"$model\" was not found by this provider."
        is UnsupportedEndpoint -> "This endpoint is not supported by the provider."
        is UnsupportedConfiguration -> "This model's output limit is too small for manual thinking. Select a model with a larger output limit or set reasoning to Provider default."
        is MalformedUrl -> "The base URL is not a valid URL."
        is Network -> when (reason) {
            "dns" -> "Request not sent: couldn't resolve the provider host. This can be temporary. Check your connection and try again. If it keeps happening, check the base URL."
            "connect" -> "Request not sent: couldn't connect to the provider. Check your connection and retry."
            "connection_lost" -> "Connection lost before any reply. $UNCERTAIN_DELIVERY"
            "tls" -> "The secure connection failed. $UNCERTAIN_DELIVERY"
            "permission" -> "Android blocked network access for Rivet."
            else -> "Connection lost. $UNCERTAIN_DELIVERY"
        }
        is Timeout -> "The provider didn't respond in time. $UNCERTAIN_DELIVERY"
        is InvalidResponse -> userText ?: "The provider returned a response Rivet could not parse."
        is IncompleteGeneration -> "The model stopped before finishing its response. Try again or choose another model."
        is ResponseTooLarge -> "$limitText Ask the model to reply in smaller parts."
        is ContextUnfit -> "This conversation no longer fits the selected model's context window. Choose a model with a larger window, or start a new conversation. Your original transcript is kept."
        is Server -> "Provider server error (HTTP $status)." + said(detail)
        EmptyResponse -> "The provider returned an empty response."
        is ProviderMessage -> "The model provider couldn't complete this request. Try again or check its settings."
    }
}

private const val UNCERTAIN_DELIVERY = "The provider may have received this request. Rivet didn't resend it. " +
    "Check progress first. Retry sends another request and you may be charged twice."

// One shape for quoting the provider's own words, so every banner reads the same way.
private fun said(detail: String?): String =
    if (detail.isNullOrBlank()) "" else " The provider said: \"$detail\""


// Connection setup failed before any request bytes were sent, so a retry cannot be charged.
internal fun ProviderError.isPreDispatchNetwork(): Boolean =
    this is ProviderError.Network && (reason == "connect" || reason == "dns")

private const val PRE_DISPATCH_RETRIES = 8
private const val STANDARD_RETRIES = 5
private const val RATE_LIMIT_RETRIES = 12
private const val PRE_DISPATCH_MAX_DELAY_MS = 30_000L
private const val STANDARD_MAX_DELAY_MS = 10_000L
private const val RATE_LIMIT_MAX_DELAY_MS = 60_000L
private const val SERVER_RETRY_AFTER_MAX_MS = 30_000L
private const val RATE_RETRY_AFTER_MAX_MS = 5 * 60_000L

internal fun ProviderError.requestRetryDelay(retries: Int): Long? {
    val preDispatch = isPreDispatchNetwork()
    val rateLimited = this is ProviderError.RateLimited ||
        this is ProviderError.ResourceExhausted &&
        (retryAfterMs != null || limitRequestsPerMinute != null || limitTokensPerMinute != null)
    val limit = when {
        preDispatch -> PRE_DISPATCH_RETRIES
        rateLimited -> RATE_LIMIT_RETRIES
        else -> STANDARD_RETRIES
    }
    if (retries >= limit) return null
    val retryAfter = when (this) {
        is ProviderError.RateLimited -> retryAfterMs
        is ProviderError.ResourceExhausted -> retryAfterMs
        is ProviderError.Server -> retryAfterMs
        ProviderError.EmptyResponse -> null
        // A reset or timeout can hide an accepted, billable POST. Retry only
        // connection failures that happened before dispatch.
        is ProviderError.Network -> if (preDispatch) null else return null
        else -> return null
    }
    if (retryAfter != null && retryAfter > 0) {
        val cap = if (rateLimited) RATE_RETRY_AFTER_MAX_MS else SERVER_RETRY_AFTER_MAX_MS
        return retryAfter.coerceAtMost(cap)
    }
    if (this is ProviderError.RateLimited || this is ProviderError.ResourceExhausted) {
        val delay = (1_000L shl retries.coerceAtMost(10)).coerceAtMost(RATE_LIMIT_MAX_DELAY_MS)
        return (delay * Random.nextDouble(0.8, 1.2)).toLong().coerceAtMost(RATE_LIMIT_MAX_DELAY_MS)
    }
    val cap = if (preDispatch) PRE_DISPATCH_MAX_DELAY_MS else STANDARD_MAX_DELAY_MS
    val delay = (500L shl retries).coerceAtMost(cap)
    return (delay * Random.nextDouble(0.9, 1.1)).toLong().coerceAtMost(cap)
}

internal inline fun <T> withFinalUsage(readUsage: () -> AgentUsage?, body: () -> T): T = try {
    body()
} catch (error: ProviderError) {
    error.retainUsage(readUsage())
    throw error
}
