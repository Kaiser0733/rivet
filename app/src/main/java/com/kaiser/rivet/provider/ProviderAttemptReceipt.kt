package com.kaiser.rivet.provider

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient

internal enum class AttemptOwner { Coordinator, Worker, Alarm, Title }

internal data class ProviderAttemptReceipt(val posts: Int, val status: Int?, val observation: CacheObservation?)

internal fun interface AttemptSink {
    suspend fun finish(receipt: ProviderAttemptReceipt)
}

internal class ProviderAttemptScope(
    val owner: AttemptOwner,
    val begin: suspend (AttemptOwner, RequestPurpose) -> AttemptSink?,
)

// Keep the adapter's concrete type: workers and the coordinator attach capability learning to it.
internal fun ProviderClient.tracking(scope: ProviderAttemptScope): ProviderClient = when (this) {
    is OpenAiCompatibleClient -> tracking(scope)
    is ChatGptPlanClient -> tracking(scope)
    is AnthropicClient -> tracking(scope)
    is GeminiClient -> tracking(scope)
    else -> this
}

internal class AttemptFacts(route: CacheRoute) {
    private var accumulator: CacheAccumulator? = CacheAccumulator(route)

    private var interrupted = false

    @Synchronized fun markInterrupted() { interrupted = true }

    // Stop can race the decoder. Neither a parser error nor a late event may affect the call.
    @Synchronized fun accept(root: JsonObject) {
        try { accumulator?.accept(root) } catch (_: Exception) { accumulator = null }
    }

    @Synchronized fun finish(complete: Boolean): CacheObservation? {
        val parser = accumulator ?: return null
        accumulator = null
        return try { parser.finish(complete && !interrupted) } catch (_: Exception) { null }
    }
}

private suspend fun <T> diagnostics(block: suspend () -> T): T? =
    try { withContext(NonCancellable) { withTimeoutOrNull(250) { block() } } }
    catch (_: Exception) { null }

private fun transport(listener: PlanExchanges?): OkHttpClient =
    if (listener == null) http else http.newBuilder()
        .retryOnConnectionFailure(false).eventListener(listener).build()

// One slot per adapter attempt, not per user turn or successful AgentResponse. Opening the
// slot precedes the existing last action check and one-shot claim inside sseWithProgress.
internal suspend fun <T> ProviderAttemptScope?.attempt(
    config: ProviderConfig,
    request: AgentRequest,
    browserShotPath: String?,
    plan: PlanExchanges? = null,
    stream: suspend (OkHttpClient, AttemptFacts?) -> T,
): T {
    val scope = this
    val sink = if (scope == null) null else {
        currentCoroutineContext().ensureActive()
        diagnostics { scope.begin(scope.owner, request.purpose) }
    }
    suspend fun read(client: OkHttpClient, facts: AttemptFacts?): T = try {
        stream(client, facts)
    } catch (e: ProviderError.ResponseTooLarge) {
        e.browserShotPath = browserShotPath
        throw e
    }
    if (sink == null) return read(transport(plan), null)
    val listener = plan ?: PlanExchanges()
    val facts = try { AttemptFacts(cacheRoute(config.copy(model = request.model))) } catch (_: Exception) { null }
    var completed = false
    try {
        return read(transport(listener), facts).also { completed = true }
    } finally {
        val receipt = listener.attemptReceipt(facts, completed)
        diagnostics { sink.finish(receipt) }
    }
}
