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
)

internal data class ChatCacheReading(val percent: Int, val recordedOnly: Boolean)

internal fun cachePercent(read: Long, input: Long): Int? =
    if (input > 0 && read in 0..input) (read.toBigInteger() * 100.toBigInteger() / input.toBigInteger()).toInt()
    else null

private const val COUNTS = "input_tokens,output_tokens,cache_read_tokens,cache_creation_tokens"
private const val MAIN_TURN = "turn_id NOT LIKE 'title-%' AND turn_id NOT LIKE 'worker-%' " +
    "AND turn_id NOT LIKE 'archive-%' AND turn_id NOT LIKE 'compaction-%'"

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
    var missing = false
    rawQuery("SELECT $COUNTS,turn_id FROM usage WHERE session_id=?", arrayOf(id)).use { rows ->
        while (rows.moveToNext()) {
            val isLatest = rows.getString(4) == latest
            for (column in totals.indices) {
                val count = rows.count(column)
                totals[column].add(count)
                if (isLatest) turn[column].add(count)
                if (count == null && column < 3) missing = true
            }
        }
    }
    return ChatUsageHistory(turn.tokens(), totals.tokens(), earlierMissing, missing)
}

// Backfill a *recorded-response* ratio, not a ledger of all billable requests. Older rows
// have no route proof: use only a self-consistent total or an explicit disjoint input split.
internal fun SQLiteDatabase.recordedCachePair(id: String): Pair<Long, Long>? {
    val reads = Sum()
    val inputs = Sum()
    rawQuery("SELECT input_tokens,output_tokens,cache_read_tokens,cache_creation_tokens,total_tokens," +
        "context_input_tokens,recorded_cache_input FROM usage WHERE session_id=? AND cache_read_tokens IS NOT NULL",
        arrayOf(id)).use { rows ->
        while (rows.moveToNext()) {
            val read = rows.count(2) ?: continue
            val write = rows.count(3)
            val input = (if (rows.isNull(6)) historicalCacheInput(
                rows.count(0), rows.count(1), read, write, rows.count(4), rows.count(5),
            ) else rows.count(6)) ?: continue
            if (input <= 0L || read > input || (write != null && write > input - read)) continue
            reads.add(read)
            inputs.add(input)
        }
    }
    return (reads.value ?: return null) to (inputs.value ?: return null)
}

private fun historicalCacheInput(
    input: Long?, output: Long?, read: Long, write: Long?, total: Long?, context: Long?,
): Long? {
    if (input == null) return null
    if (context != null && context > input && write != null &&
        read <= context - input && write == context - input - read) return context
    if (context != null && context != input) return null
    return input.takeIf { output != null && total != null && total >= input && total - input == output }
}
