package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentRequest
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.agent.ContextBudget
import com.kaiser.rivet.agent.SpendAccounting
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.Headers

internal data class TrafficKey(
    val providerId: String,
    val type: ProviderType,
    val baseUrl: String,
    val model: String,
)

internal fun trafficKey(config: ProviderConfig, model: String = config.model): TrafficKey = TrafficKey(
    providerId = config.id,
    type = config.type,
    baseUrl = config.baseUrl.trim().trimEnd('/'),
    model = model.trim(),
)

internal enum class TrafficPriority { Foreground, Background }

internal fun RequestPurpose.trafficPriority(): TrafficPriority = when (this) {
    RequestPurpose.Title, RequestPurpose.Archive -> TrafficPriority.Background
    else -> TrafficPriority.Foreground
}

// Long waits are reported to the visible turn so a rate limit never looks like a dead stream.
internal class RateWaitObserver(
    val onWait: suspend (ProviderError?, Long) -> Unit,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RateWaitObserver>
}

internal fun rateWaitText(error: ProviderError?, remainingMs: Long): String {
    val seconds = ceil(remainingMs.coerceAtLeast(1L) / 1000.0).toLong().coerceAtLeast(1L)
    return when (error) {
        is ProviderError.RateLimited, is ProviderError.ResourceExhausted ->
            "Rate limited · resuming in ${seconds}s"
        is ProviderError.Server -> "Provider busy · resuming in ${seconds}s"
        else -> "Waiting to retry · resuming in ${seconds}s"
    }
}

internal fun isRateWaitLabel(activity: String?): Boolean =
    activity?.startsWith("Rate limited · resuming in ") == true ||
        activity?.startsWith("Provider busy · resuming in ") == true ||
        activity?.startsWith("Waiting to retry · resuming in ") == true

internal class ProviderTraffic(
    private val clock: () -> Long = ::monotonicMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val jitter: () -> Double = { Random.nextDouble(0.85, 1.15) },
) {
    private val lock = Any()
    private val lanes = ConcurrentHashMap<TrafficKey, Lane>()

    internal class Entry(val at: Long, var tokens: Long)

    private class Lane {
        val serial = Mutex()
        val entries = ArrayDeque<Entry>()
        var cooldownUntil = 0L
        var pressureUntil = 0L
        var limitRequestsPerMinute: Int? = null
        var limitTokensPerMinute: Long? = null
        var foregroundInFlight = 0
        var backgroundInFlight = 0
        var calibration = 1.0
        var cacheReadRatio = 0.0
    }

    internal class Lease internal constructor(
        val key: TrafficKey,
        internal val entry: Entry,
        val estimatedTokens: Long,
        val priority: TrafficPriority,
        internal val locked: Boolean,
    )

    data class Snapshot(
        val requestsInWindow: Int,
        val tokensInWindow: Long,
        val limitRequestsPerMinute: Int?,
        val limitTokensPerMinute: Long?,
        val cooldownRemainingMs: Long,
        val pressure: Boolean,
    )

    private sealed class Admission {
        data object Serialize : Admission()
        data class Wait(val ms: Long) : Admission()
        data class Granted(val lease: Lease) : Admission()
    }

    private fun lane(key: TrafficKey): Lane = lanes.getOrPut(key) { Lane() }

    private fun prune(lane: Lane, now: Long) {
        while (lane.entries.isNotEmpty() && lane.entries.first().at + WINDOW_MS <= now) {
            lane.entries.removeFirst()
        }
    }

    private fun waitNeeded(lane: Lane, estimated: Long, now: Long): Long {
        prune(lane, now)
        var wait = (lane.cooldownUntil - now).coerceAtLeast(0L)
        val requestLimit = lane.limitRequestsPerMinute?.takeIf { it > 0 }
        if (requestLimit != null && lane.entries.size + 1 > requestLimit) {
            val drop = lane.entries.size + 1 - requestLimit
            val boundary = lane.entries.drop(drop - 1).firstOrNull()
            if (boundary != null) wait = maxOf(wait, boundary.at + WINDOW_MS - now + 1)
        }
        val tokenLimit = lane.limitTokensPerMinute?.takeIf { it > 0 }
        if (tokenLimit != null) {
            val total = lane.entries.sumOf { it.tokens }
            if (total + estimated > tokenLimit) {
                if (estimated > tokenLimit) {
                    val last = lane.entries.lastOrNull()
                    if (total > 0 && last != null) wait = maxOf(wait, last.at + WINDOW_MS - now + 1)
                } else {
                    var remaining = total
                    for (entry in lane.entries) {
                        remaining -= entry.tokens
                        if (remaining + estimated <= tokenLimit) {
                            wait = maxOf(wait, entry.at + WINDOW_MS - now + 1)
                            break
                        }
                    }
                }
            }
        }
        return wait.coerceAtLeast(0L)
    }

    private suspend fun notify(observer: RateWaitObserver?, error: ProviderError?, remainingMs: Long) {
        if (observer == null) return
        try {
            observer.onWait(error, remainingMs)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Presentation updates never control the provider wait.
        }
    }

    private suspend fun awaitWait(observer: RateWaitObserver?, error: ProviderError?, delayMs: Long) {
        var remaining = delayMs.coerceAtLeast(0L)
        if (remaining <= 0L) return
        try {
            while (remaining > 0L) {
                notify(observer, error, remaining)
                val step = minOf(remaining, 1000L)
                sleep(step)
                remaining -= step
            }
        } finally {
            notify(observer, null, 0L)
        }
    }

    suspend fun admit(
        key: TrafficKey,
        priority: TrafficPriority,
        estimatedTokens: Long,
        observer: RateWaitObserver? = null,
        errorForWait: ProviderError = ProviderError.RateLimited(),
    ): Lease? {
        val tokens = estimatedTokens.coerceAtLeast(1L)
        if (priority == TrafficPriority.Background) {
            val now = clock()
            return synchronized(lock) {
                val lane = lane(key)
                prune(lane, now)
                val busy = lane.foregroundInFlight > 0 || lane.backgroundInFlight > 0
                val limited = lane.cooldownUntil > now || lane.pressureUntil > now ||
                    waitNeeded(lane, tokens, now) > 0
                if (busy || limited) null else {
                    val entry = Entry(now, tokens)
                    lane.entries.addLast(entry)
                    lane.backgroundInFlight++
                    Lease(key, entry, tokens, priority, locked = false)
                }
            }
        }

        var locked = false
        try {
            while (true) {
                val now = clock()
                val decision: Admission = synchronized(lock) {
                    val lane = lane(key)
                    prune(lane, now)
                    if (lane.pressureUntil > now && !locked) {
                        Admission.Serialize
                    } else {
                        val wait = waitNeeded(lane, tokens, now)
                        if (wait > 0) Admission.Wait(wait) else {
                            val entry = Entry(now, tokens)
                            lane.entries.addLast(entry)
                            lane.foregroundInFlight++
                            Admission.Granted(Lease(key, entry, tokens, priority, locked))
                        }
                    }
                }
                when (decision) {
                    Admission.Serialize -> {
                        lane(key).serial.lock()
                        locked = true
                    }
                    is Admission.Wait -> {
                        val lane = lane(key)
                        val wait = synchronized(lock) {
                            val now2 = clock()
                            prune(lane, now2)
                            maxOf(decision.ms, waitNeeded(lane, tokens, now2))
                        }
                        awaitWait(observer, errorForWait, wait)
                    }
                    is Admission.Granted -> return decision.lease
                }
            }
        } catch (e: CancellationException) {
            if (locked) lane(key).serial.unlock()
            throw e
        }
    }

    fun cooldownRemaining(key: TrafficKey): Long {
        val now = clock()
        return synchronized(lock) {
            val lane = lane(key)
            prune(lane, now)
            (lane.cooldownUntil - now).coerceAtLeast(0L)
        }
    }

    fun snapshot(key: TrafficKey): Snapshot = synchronized(lock) {
        val lane = lane(key)
        val now = clock()
        prune(lane, now)
        Snapshot(
            requestsInWindow = lane.entries.size,
            tokensInWindow = lane.entries.sumOf { it.tokens },
            limitRequestsPerMinute = lane.limitRequestsPerMinute,
            limitTokensPerMinute = lane.limitTokensPerMinute,
            cooldownRemainingMs = (lane.cooldownUntil - now).coerceAtLeast(0L),
            pressure = lane.pressureUntil > now,
        )
    }

    fun limitTokensPerMinute(key: TrafficKey): Long? = synchronized(lock) {
        lanes[key]?.limitTokensPerMinute
    }

    fun limitRequestsPerMinute(key: TrafficKey): Int? = synchronized(lock) {
        lanes[key]?.limitRequestsPerMinute
    }

    fun estimateTokens(key: TrafficKey, request: AgentRequest): Long = synchronized(lock) {
        val raw = ContextBudget.estimateRequestTokens(request).coerceAtLeast(1L)
        val scale = lanes[key]?.calibration ?: 1.0
        (raw * scale).toLong().coerceAtLeast(1L)
    }

    private fun actualTokens(usage: AgentUsage?, type: ProviderType, fallback: Long): Long {
        if (usage == null) return fallback
        val total = SpendAccounting.tokens(usage, type)
        return total.takeIf { it > 0 } ?: fallback
    }

    private fun learnLimits(
        lane: Lane,
        headers: Headers?,
        now: Long,
        error: ProviderError? = null,
    ) {
        if (headers != null) {
            val requestLimit = headerLong(headers, REQUEST_LIMIT_HEADERS)
            if (requestLimit != null && requestLimit in 1..1_000_000L) {
                lane.limitRequestsPerMinute = requestLimit.toInt()
            }
            val tokenLimit = headerLong(headers, TOKEN_LIMIT_HEADERS)
            if (tokenLimit != null && tokenLimit in 1..1_000_000_000L) {
                lane.limitTokensPerMinute = tokenLimit
            }
            val remainingTokens = headerLong(headers, REMAINING_TOKEN_HEADERS)
            val resetTokens = headerDurationMillis(header(headers, RESET_TOKEN_HEADERS))
                ?: headerRetryAfterMs(header(headers, RESET_TOKEN_HEADERS))
            if (remainingTokens != null && remainingTokens <= 0L && resetTokens != null && resetTokens > 0L) {
                lane.cooldownUntil = maxOf(lane.cooldownUntil, now + resetTokens)
            }
            val remainingRequests = headerLong(headers, REMAINING_REQUEST_HEADERS)
            val resetRequests = headerDurationMillis(header(headers, RESET_REQUEST_HEADERS))
                ?: headerRetryAfterMs(header(headers, RESET_REQUEST_HEADERS))
            if (remainingRequests != null && remainingRequests <= 0L && resetRequests != null && resetRequests > 0L) {
                lane.cooldownUntil = maxOf(lane.cooldownUntil, now + resetRequests)
            }
        }
        if (error != null) {
            error.limitRequestsPerMinute?.let { lane.limitRequestsPerMinute = it }
            error.limitTokensPerMinute?.let { lane.limitTokensPerMinute = it }
        }
    }

    private fun settle(
        lease: Lease,
        tokens: Long,
        headers: Headers?,
        error: ProviderError? = null,
    ) {
        val now = clock()
        synchronized(lock) {
            val lane = lane(lease.key)
            lease.entry.tokens = tokens.coerceAtLeast(0L)
            prune(lane, now)
            if (lease.priority == TrafficPriority.Background) {
                lane.backgroundInFlight = (lane.backgroundInFlight - 1).coerceAtLeast(0)
            } else {
                lane.foregroundInFlight = (lane.foregroundInFlight - 1).coerceAtLeast(0)
            }
            learnLimits(lane, headers, now, error)
            if (error != null && isTrafficFailure(error)) {
                val retryAfter = error.retryAfterMs?.takeIf { it > 0L }
                if (retryAfter != null) {
                    val delayMs = minOf(retryAfter, MAX_RETRY_WAIT_MS)
                    lane.cooldownUntil = maxOf(lane.cooldownUntil, now + delayMs)
                }
                lane.pressureUntil = maxOf(lane.pressureUntil, now + PRESSURE_MS)
            }
        }
        if (lease.locked) lane(lease.key).serial.unlock()
    }

    fun complete(lease: Lease, response: AgentResponse, request: AgentRequest, headers: Headers? = null) {
        val usage = response.usage
        val tokens = actualTokens(usage, lease.key.type, lease.estimatedTokens)
        val now = clock()
        synchronized(lock) {
            val lane = lane(lease.key)
            if (usage != null) {
                val input = usage.contextInputTokens(lease.key.type)
                val reported = input?.takeIf { it > 0L }
                if (reported != null) {
                    val raw = ContextBudget.estimateRequestTokens(request).coerceAtLeast(1L)
                    val ratio = (reported.toDouble() / raw.toDouble()).coerceIn(0.25, 4.0)
                    lane.calibration = ((lane.calibration * 3.0) + ratio) / 4.0
                    val cache = (usage.cacheReadTokens ?: 0L) + (usage.cacheCreationTokens ?: 0L)
                    lane.cacheReadRatio = ((lane.cacheReadRatio * 3.0) + (cache.toDouble() / reported.toDouble())) / 4.0
                }
            }
        }
        settle(lease, tokens, headers, error = null)
    }

    fun fail(lease: Lease, error: ProviderError, headers: Headers? = null) {
        val rejected = error is ProviderError.RateLimited ||
            error is ProviderError.ResourceExhausted ||
            error is ProviderError.UsageLimit ||
            error is ProviderError.Unauthorized ||
            error is ProviderError.Forbidden ||
            error is ProviderError.ContextOverflow ||
            error is ProviderError.OutputLimitExceeded ||
            error is ProviderError.ModelNotFound ||
            error is ProviderError.ProviderMessage && (error.statusCode ?: 500) in 400..499
        settle(lease, if (rejected) 0L else lease.estimatedTokens, headers, error = error)
    }

    fun settleCancelled(lease: Lease, headers: Headers? = null) {
        settle(lease, lease.estimatedTokens, headers)
    }

    fun recordFailure(
        key: TrafficKey,
        error: ProviderError,
        delayMs: Long? = null,
        headers: Headers? = null,
    ) {
        if (!isTrafficFailure(error)) return
        val now = clock()
        synchronized(lock) {
            val lane = lane(key)
            prune(lane, now)
            learnLimits(lane, headers, now, error)
            val delay = (delayMs ?: error.retryAfterMs ?: defaultDelay(error))
                .takeIf { it > 0L }
                ?.coerceAtMost(MAX_RETRY_WAIT_MS)
            if (delay != null) {
                lane.cooldownUntil = maxOf(lane.cooldownUntil, now + delay)
            }
            lane.pressureUntil = maxOf(lane.pressureUntil, now + PRESSURE_MS)
        }
    }

    fun allowBackground(key: TrafficKey): Boolean = synchronized(lock) {
        val lane = lanes[key] ?: return@synchronized true
        val now = clock()
        prune(lane, now)
        lane.foregroundInFlight == 0 && lane.backgroundInFlight == 0 &&
            lane.cooldownUntil <= now && lane.pressureUntil <= now && waitNeeded(lane, 1L, now) <= 0L
    }

    private fun defaultDelay(error: ProviderError): Long {
        val base = when (error) {
            is ProviderError.RateLimited, is ProviderError.ResourceExhausted -> 1_000L
            is ProviderError.Server -> 500L
            else -> 0L
        }
        return if (base > 0L) (base * jitter()).toLong() else 0L
    }

    internal fun reset() {
        synchronized(lock) { lanes.clear() }
    }

    companion object {
        const val WINDOW_MS = 60_000L
        const val MAX_RETRY_WAIT_MS = 5 * 60_000L
        const val PRESSURE_MS = 30_000L

        private val REQUEST_LIMIT_HEADERS = arrayOf(
            "x-ratelimit-limit-requests",
            "anthropic-ratelimit-requests-limit",
            "ratelimit-limit-requests",
        )
        private val TOKEN_LIMIT_HEADERS = arrayOf(
            "x-ratelimit-limit-tokens",
            "anthropic-ratelimit-tokens-limit",
            "anthropic-ratelimit-input-tokens-limit",
            "ratelimit-limit-tokens",
        )
        private val REMAINING_TOKEN_HEADERS = arrayOf(
            "x-ratelimit-remaining-tokens",
            "anthropic-ratelimit-tokens-remaining",
            "anthropic-ratelimit-input-tokens-remaining",
            "ratelimit-remaining-tokens",
        )
        private val REMAINING_REQUEST_HEADERS = arrayOf(
            "x-ratelimit-remaining-requests",
            "anthropic-ratelimit-requests-remaining",
            "ratelimit-remaining-requests",
        )
        private val RESET_TOKEN_HEADERS = arrayOf(
            "x-ratelimit-reset-tokens",
            "anthropic-ratelimit-tokens-reset",
            "anthropic-ratelimit-input-tokens-reset",
            "ratelimit-reset-tokens",
        )
        private val RESET_REQUEST_HEADERS = arrayOf(
            "x-ratelimit-reset-requests",
            "anthropic-ratelimit-requests-reset",
            "ratelimit-reset-requests",
        )

        private fun header(headers: Headers, names: Array<String>): String? =
            names.firstNotNullOfOrNull { headers[it] }

        private fun headerLong(headers: Headers, names: Array<String>): Long? =
            header(headers, names)?.trim()?.replace(",", "")?.toLongOrNull()

        private fun headerRetryAfterMs(value: String?): Long? =
            value?.let { parseRetryAfter(it) }

        private fun headerDurationMillis(value: String?): Long? {
            val raw = value?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            if (raw.all { it.isDigit() }) {
                val seconds = raw.toLongOrNull() ?: return null
                return if (seconds < 100_000_000L) seconds * 1000L else seconds
            }
            val matcher = Regex("""(\d+(?:\.\d+)?)(ms|s|m|h)""").findAll(raw)
            var total = 0.0
            var found = false
            for (match in matcher) {
                found = true
                val amount = match.groupValues[1].toDoubleOrNull() ?: return null
                total += when (match.groupValues[2]) {
                    "ms" -> amount
                    "s" -> amount * 1000.0
                    "m" -> amount * 60_000.0
                    "h" -> amount * 3_600_000.0
                    else -> return null
                }
            }
            if (found) return total.toLong()
            return headerRetryAfterMs(raw)
        }
    }
}

internal val providerTraffic = ProviderTraffic()

private fun isTrafficFailure(error: ProviderError): Boolean = when (error) {
    is ProviderError.RateLimited, is ProviderError.ResourceExhausted -> true
    is ProviderError.Server -> error.status == 429 || error.status in 500..599
    else -> false
}

internal suspend fun ProviderTraffic.awaitRetry(
    config: ProviderConfig,
    error: ProviderError,
    delayMs: Long,
    observer: RateWaitObserver? = null,
    model: String = config.model,
) {
    if (config.type == ProviderType.Local) {
        delay(delayMs)
        return
    }
    val key = trafficKey(config, model)
    recordFailure(key, error, delayMs = delayMs)
    val wait = maxOf(delayMs, cooldownRemaining(key))
    var remaining = wait
    if (remaining <= 0L) return
    val shownError = if (isTrafficFailure(error)) error else ProviderError.RateLimited(retryAfterMs = wait)
    val activeObserver = observer ?: coroutineContext[RateWaitObserver]
    try {
        while (remaining > 0L) {
            try {
                activeObserver?.onWait(shownError, remaining)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { }
            val step = minOf(remaining, 1000L)
            delay(step)
            remaining -= step
        }
    } finally {
        try {
            activeObserver?.onWait(null, 0L)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { }
    }
}


internal suspend fun retryProviderRequest(
    config: ProviderConfig,
    request: AgentRequest,
    block: suspend () -> AgentResponse,
): AgentResponse {
    var attempt = 0
    while (true) {
        try {
            return block()
        } catch (e: ProviderError) {
            val delay = e.requestRetryDelay(attempt++) ?: throw e
            providerTraffic.awaitRetry(config, e, delay, model = request.model)
        }
    }
}

internal fun ProviderTraffic.allowBackground(config: ProviderConfig, model: String = config.model): Boolean {
    if (config.type == ProviderType.Local) return true
    return allowBackground(trafficKey(config, model))
}

internal class TrafficCall(val key: TrafficKey) : AbstractCoroutineContextElement(Key) {
    @Volatile var responseHeaders: Headers? = null
    companion object Key : CoroutineContext.Key<TrafficCall>
}

internal suspend fun ProviderTraffic.tracked(
    config: ProviderConfig,
    request: AgentRequest,
    block: suspend () -> AgentResponse,
): AgentResponse {
    if (config.type == ProviderType.Local || request.purpose == RequestPurpose.Chess) return block()
    val key = trafficKey(config, request.model)
    val observer = coroutineContext[RateWaitObserver]
    val estimate = estimateTokens(key, request)
    val lease = admit(key, request.purpose.trafficPriority(), estimate, observer)
        ?: throw ProviderError.RateLimited(retryAfterMs = cooldownRemaining(key).takeIf { it > 0L } ?: 1_000L)
    val call = TrafficCall(key)
    try {
        val response = withContext(call) { block() }
        complete(lease, response, request, call.responseHeaders)
        return response
    } catch (e: CancellationException) {
        settleCancelled(lease, call.responseHeaders)
        throw e
    } catch (e: ProviderError) {
        fail(lease, e, call.responseHeaders)
        throw e
    } catch (e: Throwable) {
        settleCancelled(lease, call.responseHeaders)
        throw e
    }
}

// Shared by all provider clients so 429 handling, cooldowns and token windows are global.
internal suspend fun providerTrafficTracked(
    config: ProviderConfig,
    request: AgentRequest,
    block: suspend () -> AgentResponse,
): AgentResponse = providerTraffic.tracked(config, request, block)

internal fun ProviderTraffic.recordFailure(config: ProviderConfig, request: AgentRequest, error: ProviderError) {
    if (config.type == ProviderType.Local) return
    recordFailure(trafficKey(config, request.model), error)
}

internal fun ProviderTraffic.allowBackground(config: ProviderConfig, request: AgentRequest): Boolean {
    if (config.type == ProviderType.Local || request.purpose == RequestPurpose.Chess) return true
    return allowBackground(trafficKey(config, request.model))
}

internal fun providerTrafficLimit(config: ProviderConfig, model: String = config.model): Long? =
    providerTraffic.limitTokensPerMinute(trafficKey(config, model))
