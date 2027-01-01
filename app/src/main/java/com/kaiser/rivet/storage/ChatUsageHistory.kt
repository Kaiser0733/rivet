package com.kaiser.rivet.storage

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase

internal data class TokenCounts(
    val input: Long? = null,
    val output: Long? = null,
    val cacheRead: Long? = null,
    val cacheWrite: Long? = null,
)

internal data class ChatUsageHistory(
    val lastTurn: TokenCounts = TokenCounts(),
    val totals: TokenCounts = TokenCounts(),
    val earlierUsageMissing: Boolean = false,
    val providerUsageMissing: Boolean = false,
    val lastTurnCachePercent: Int? = null,
)

internal data class ChatCacheReading(val percent: Int, val recordedOnly: Boolean)

internal data class ChatCacheDisplay(
    val session: ChatCacheReading?,
    val lastTurnPercent: Int? = null,
)

data class TurnCacheAudit(
    val turnId: String,
    val requests: Int,
    val inputTokens: Long? = null,
    val cacheReadTokens: Long? = null,
    val uncachedTokens: Long? = null,
    val cacheWriteTokens: Long? = null,
    val prefixChanged: Boolean = false,
    val prefixChange: String? = null,
    val prefixHash: String? = null,
) {
    val cachePercent: Int?
        get() {
            val input = inputTokens ?: return null
            val read = cacheReadTokens ?: return null
            return cachePercent(read, input)
        }
}

internal fun cachePercent(read: Long, input: Long): Int? =
    if (input > 0 && read in 0..input) (read.toBigInteger() * 100.toBigInteger() / input.toBigInteger()).toInt()
    else null

private const val COUNTS = "input_tokens,output_tokens,cache_read_tokens,cache_creation_tokens"
private const val MAIN_TURN = "turn_id NOT LIKE 'title-%' AND turn_id NOT LIKE 'worker-%' " +
    "AND turn_id NOT LIKE 'archive-%' AND turn_id NOT LIKE 'compaction-%' " +
    "AND turn_id NOT LIKE 'lessons-consolidation-%'"

private fun Cursor.count(column: Int): Long? = if (isNull(column)) null else getLong(column).takeIf { it >= 0 }

private class Sum {
    var value: Long? = null
        private set
    private var overflow = false

    fun add(count: Long?) {
        if (count == null || overflow) return
        val prior = value ?: 0L
        overflow = Long.MAX_VALUE - prior < count
        value = if (overflow) null else prior + count
    }
}

private fun List<Sum>.tokens() = TokenCounts(this[0].value, this[1].value, this[2].value, this[3].value)

internal fun SQLiteDatabase.reportedChatUsage(id: String, earlierMissing: Boolean): ChatUsageHistory {
    val latest = rawQuery("SELECT turn_id FROM usage WHERE session_id=? AND $MAIN_TURN ORDER BY id DESC LIMIT 1",
        arrayOf(id)).use { if (it.moveToFirst()) it.getString(0) else null }
    val totals = List(4) { Sum() }
    val turn = List(4) { Sum() }
    var lastInput = Sum()
    var lastRead = Sum()
    var lastCacheValid = latest != null
    var missing = false
    rawQuery("SELECT $COUNTS,turn_id,context_input_tokens FROM usage WHERE session_id=?", arrayOf(id)).use { rows ->
        while (rows.moveToNext()) {
            val isLatest = rows.getString(4) == latest
            for (column in totals.indices) {
                val count = rows.count(column)
                totals[column].add(count)
                if (isLatest) turn[column].add(count)
                if (count == null && column < 3) missing = true
            }
            if (isLatest) {
                val input = rows.count(5)
                val read = rows.count(2)
                if (input == null || read == null || read > input) lastCacheValid = false
                else {
                    lastInput.add(input)
                    lastRead.add(read)
                }
            }
        }
    }
    val lastPercent = if (lastCacheValid) {
        val input = lastInput.value
        val read = lastRead.value
        if (input != null && read != null) cachePercent(read, input) else null
    } else null
    return ChatUsageHistory(turn.tokens(), totals.tokens(), earlierMissing, missing, lastPercent)
}

internal fun SQLiteDatabase.turnCacheAudits(id: String, limit: Int = 12): List<TurnCacheAudit> {
    data class Raw(
        val turnId: String,
        val contextInput: Long?,
        val read: Long?,
        val write: Long?,
        val prefixChanged: Boolean,
        val prefixChange: String?,
        val prefixHash: String?,
    )
    val turns = linkedMapOf<String, MutableList<Raw>>()
    rawQuery("SELECT turn_id,context_input_tokens,cache_read_tokens,cache_creation_tokens," +
        "prefix_changed,prefix_change,request_prefix_hash FROM usage " +
        "WHERE session_id=? AND $MAIN_TURN ORDER BY id", arrayOf(id)).use { rows ->
        while (rows.moveToNext()) {
            val turnId = rows.getString(0) ?: continue
            turns.getOrPut(turnId) { mutableListOf() } += Raw(
                turnId = turnId,
                contextInput = rows.count(1),
                read = rows.count(2),
                write = rows.count(3),
                prefixChanged = !rows.isNull(4) && rows.getLong(4) != 0L,
                prefixChange = if (rows.isNull(5)) null else rows.getString(5),
                prefixHash = if (rows.isNull(6)) null else rows.getString(6),
            )
        }
    }
    return turns.values.toList().takeLast(limit).map { rows ->
        val input = Sum()
        val read = Sum()
        val write = Sum()
        var valid = true
        var writeValid = true
        for (row in rows) {
            if (row.contextInput == null || row.read == null || row.read > row.contextInput) valid = false
            else { input.add(row.contextInput); read.add(row.read) }
            val writeCount = row.write
            if (writeCount == null) writeValid = false else write.add(writeCount)
        }
        val totalInput = if (valid) input.value else null
        val totalRead = if (valid) read.value else null
        val uncached = if (totalInput != null && totalRead != null && totalRead <= totalInput) {
            totalInput - totalRead
        } else null
        val changes = rows.mapNotNull { row ->
            row.prefixChange?.takeIf { row.prefixChanged && it.isNotBlank() }
        }.distinct()
        TurnCacheAudit(
            turnId = rows.first().turnId,
            requests = rows.size,
            inputTokens = totalInput,
            cacheReadTokens = totalRead,
            uncachedTokens = uncached,
            cacheWriteTokens = if (writeValid) write.value ?: 0L else null,
            prefixChanged = rows.any { it.prefixChanged },
            prefixChange = changes.takeLast(3).joinToString("; ").takeIf(String::isNotBlank)?.take(240),
            prefixHash = rows.lastOrNull { it.prefixHash != null }?.prefixHash,
        )
    }
}

// Backfill a *recorded-response* ratio, not a ledger of all billable requests. Older rows
// have no route proof: require a self-consistent total, an explicit disjoint input split,
// or a zero read whose ratio cannot depend on the denominator.
internal fun SQLiteDatabase.recordedCachePair(id: String): Pair<Long, Long>? {
    val reads = Sum()
    val inputs = Sum()
    rawQuery("SELECT input_tokens,output_tokens,cache_read_tokens,cache_creation_tokens,total_tokens," +
        "context_input_tokens,recorded_cache_input,reasoning_tokens FROM usage " +
        "WHERE session_id=? AND $MAIN_TURN AND cache_read_tokens IS NOT NULL",
        arrayOf(id)).use { rows ->
        while (rows.moveToNext()) {
            val read = rows.count(2) ?: continue
            val write = rows.count(3)
            val input = (rows.count(6) ?: historicalCacheInput(
                rows.count(0), rows.count(1), read, write, rows.count(4), rows.count(5), rows.count(7),
            )) ?: continue
            if (input <= 0L || read > input || (write != null && write > input - read)) continue
            reads.add(read)
            inputs.add(input)
        }
    }
    return (reads.value ?: return null) to (inputs.value ?: return null)
}

private fun historicalCacheInput(
    input: Long?, output: Long?, read: Long, write: Long?, total: Long?, context: Long?, reasoning: Long?,
): Long? {
    if (input == null) return null
    if (context != null && context > input && write != null &&
        read <= context - input && write == context - input - read) return context
    if (context != null && context != input) return null
    if (read == 0L && context != null) return input
    if (context != null && total == null) return input
    val knownOutput = output ?: return null
    val knownTotal = total ?: return null
    if (knownTotal < input) return null
    val remainder = knownTotal - input
    if (remainder == knownOutput) return input
    // Some OpenAI-compatible routes report a total that includes host-side tokens
    // while still recording no reasoning tokens; the input split is explicit enough.
    if (reasoning == null || reasoning == 0L) return input
    // Gemini counts thinking tokens in its total but not in its candidate output.
    if (reasoning > 0L && remainder > knownOutput &&
        remainder - knownOutput == reasoning) return input
    return null
}
