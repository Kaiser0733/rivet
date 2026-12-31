package com.kaiser.rivet.storage

import android.content.Context
import com.kaiser.rivet.provider.CacheObservation
import com.kaiser.rivet.provider.CacheOutcome
import java.util.UUID
import java.util.zip.CRC32
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal class CacheAttemptToken(val sessionId: String, val incarnation: String, val attempt: String)

// Counts actual remote sends, independently of saved responses, pricing estimates and Plan diagnostics.
@Serializable
internal data class SessionCacheCoverage(
    private val incarnation: String = UUID.randomUUID().toString(),
    private val pending: Set<String> = emptySet(),
    val posts: Long = 0,
    val paired: Long = 0,
    val missing: Long = 0,
    val invalid: Long = 0,
    val unsupported: Long = 0,
    val rejected: Long = 0,
    val interrupted: Long = 0,
    val unknown: Long = 0,
    val gaps: Long = 0,
    val countOverflow: Boolean = false,
    val input: Count = Count(),
    val read: Count = Count(),
    val written: Count = Count(),
) {
    @Serializable
    data class Count(val reported: Long = 0, val sum: Long? = null) {
        fun add(value: Long?): Count {
            if (value == null) return this
            val next = when {
                reported == 0L -> value
                sum == null || value > Long.MAX_VALUE - sum -> null
                else -> sum + value
            }
            return Count(Math.incrementExact(reported), next)
        }
    }

    val pendingCount get() = pending.size
    val readInputPair: Pair<Long, Long>?
        get() = settledPair(requireNoPending = true)

    // While a new attempt is in flight, keep the last settled ratio displayable;
    // readInputPair still requires the ledger to be completely settled.
    val settledReadInputPair: Pair<Long, Long>?
        get() = settledPair(requireNoPending = false)

    private fun settledPair(requireNoPending: Boolean): Pair<Long, Long>? {
        if (requireNoPending && pending.isNotEmpty()) return null
        if (gaps != 0L || countOverflow || paired != posts ||
            input.reported != posts || read.reported != posts) return null
        val total = input.sum ?: return null
        val cached = read.sum ?: return null
        return if (total > 0 && cached in 0..total) cached to total else null
    }

    private fun gap() = if (gaps == Long.MAX_VALUE) copy(countOverflow = true) else copy(gaps = gaps + 1)

    fun begin(sessionId: String): Pair<SessionCacheCoverage, CacheAttemptToken?> {
        if (pending.size >= MAX_PENDING) return gap() to null
        val token = CacheAttemptToken(sessionId, incarnation, UUID.randomUUID().toString())
        return copy(pending = pending + token.attempt) to token
    }

    fun finish(token: CacheAttemptToken, sends: Int, status: Int?, observation: CacheObservation?): SessionCacheCoverage {
        if (incarnation != token.incarnation || token.attempt !in pending) return this
        val closed = copy(pending = pending - token.attempt)
        if (sends == 0) return closed
        if (sends < 0) return closed.gap()
        return try {
            closed.copy(posts = Math.addExact(posts, sends.toLong())).record(sends, status, observation)
        } catch (_: ArithmeticException) {
            closed.copy(countOverflow = true)
        }
    }

    private fun record(sends: Int, status: Int?, observation: CacheObservation?): SessionCacheCoverage {
        // One terminal receipt cannot describe several exchanges.
        if (sends != 1 || status == null || status !in 100..599) {
            return copy(unknown = Math.addExact(unknown, sends.toLong()))
        }
        if (status !in 200..299) return copy(rejected = Math.incrementExact(rejected))
        when (observation?.outcome) {
            null -> return copy(unknown = Math.incrementExact(unknown))
            CacheOutcome.Invalid -> return copy(invalid = Math.incrementExact(invalid))
            CacheOutcome.Unsupported -> return copy(unsupported = Math.incrementExact(unsupported))
            CacheOutcome.Interrupted -> return copy(interrupted = Math.incrementExact(interrupted))
            CacheOutcome.Missing, CacheOutcome.Complete -> Unit
        }
        val i = observation.inputTokens
        val r = observation.cacheReadTokens
        val w = observation.cacheWriteTokens
        val complete = observation.outcome == CacheOutcome.Complete
        if ((complete && (i == null || r == null)) || (i ?: 0L) < 0 || (r ?: 0L) < 0 || (w ?: 0L) < 0 ||
            (i != null && (r ?: 0L) > i) || (i != null && (w ?: 0L) > i - (r ?: 0L))) {
            return copy(invalid = Math.incrementExact(invalid))
        }
        return copy(
            paired = if (complete) Math.incrementExact(paired) else paired,
            missing = if (complete) missing else Math.incrementExact(missing),
            input = input.add(i), read = read.add(r), written = written.add(w),
        )
    }

    fun encode(sessionId: String): String {
        val payload = json.encodeToString(serializer(), this)
        return envelope(sessionId, payload)
    }

    companion object {
        const val MAX_PENDING = 64
        private val json = Json { encodeDefaults = true }

        private fun envelope(sessionId: String, payload: String): String {
            val crc = CRC32().apply { update("$sessionId:$payload".toByteArray()) }
            return "1:${crc.value}:$payload"
        }

        // A damaged record must not turn a missing count into its default or lose a pending send.
        fun decode(sessionId: String, raw: String): SessionCacheCoverage? {
            if (raw.length > 8192 || !raw.startsWith("1:")) return null
            val payload = raw.substringAfter(':').substringAfter(':')
            if (envelope(sessionId, payload) != raw) return null
            return try {
                json.decodeFromString(serializer(), payload).takeIf { it.pendingCount <= MAX_PENDING }
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}


// A failed begin may have no pending row. Keep the exclusion outside the failing database.
internal class CacheGapMarkers(private val context: Context) {
    private val prefs by lazy { context.getSharedPreferences("cache-attempt-gaps", Context.MODE_PRIVATE) }
    private companion object { val unsaved = mutableMapOf<String, String>() }

    fun marker(id: String): String? = synchronized(unsaved) { unsaved[id] ?: prefs.getString(id, null) }

    fun mark(id: String) {
        val token = UUID.randomUUID().toString()
        synchronized(unsaved) {
            unsaved[id] = token
            if (runCatching { prefs.edit().putString(id, token).commit() }.getOrDefault(false)) unsaved.remove(id)
        }
    }

    fun retire(id: String, old: String?) {
        if (old == null) return
        synchronized(unsaved) {
            // A different writer may have failed after the clear transaction committed.
            if (runCatching { marker(id) }.getOrNull() == old) {
                unsaved.remove(id)
                runCatching { prefs.edit().remove(id).apply() }
            }
        }
    }
}
