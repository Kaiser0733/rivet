package com.kaiser.rivet.storage

import android.content.Context
import java.time.YearMonth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Small, synchronous ledger for the spend guard. Values are display/limit inputs, not
 * billing records: provider usage remains the source of truth for tokens.
 */
class SpendStore(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences("spend_guard", Context.MODE_PRIVATE)
    private val runWrites = Mutex()

    @Synchronized
    fun userPricePerMillionUsd(): Double? = decimal(USER_PRICE)

    @Synchronized
    fun saveUserPricePerMillionUsd(price: Double?) {
        preferences.edit().putString(USER_PRICE, price?.takeIf { it.isFinite() && it >= 0.0 }?.toString()).apply()
    }

    /** Returns (cost, tokens) for the current calendar month, resetting a stale month. */
    @Synchronized
    fun month(): Pair<Double, Long> {
        val key = YearMonth.now().toString()
        if (preferences.getString(MONTH_KEY, null) != key) {
            preferences.edit().putString(MONTH_KEY, key)
                .putString(MONTH_USD, null).putString(MONTH_TOKENS, null).apply()
            return 0.0 to 0L
        }
        return (decimal(MONTH_USD) ?: 0.0) to (nonNegativeLong(MONTH_TOKENS) ?: 0L)
    }

    @Synchronized
    fun add(costUsd: Double, tokens: Long) {
        val safeCost = costUsd.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val safeTokens = tokens.coerceAtLeast(0L)
        val key = YearMonth.now().toString()
        val stale = preferences.getString(MONTH_KEY, null) != key
        val oldCost = if (stale) 0.0 else decimal(MONTH_USD) ?: 0.0
        val oldTokens = if (stale) 0L else nonNegativeLong(MONTH_TOKENS) ?: 0L
        preferences.edit().putString(MONTH_KEY, key)
            .putString(MONTH_USD, (oldCost + safeCost).toString())
            .putString(MONTH_TOKENS, (oldTokens + safeTokens).toString())
            .apply()
    }

    @Synchronized
    fun runTotals(runId: String): Pair<Double, Long> =
        (decimal("run_usd_$runId") ?: 0.0) to (nonNegativeLong("run_tokens_$runId") ?: 0L)

    fun runHasPrice(runId: String): Boolean = preferences.getBoolean("run_priced_$runId", false) || runTotals(runId).first > 0

    fun runContainsUnpriced(runId: String): Boolean = preferences.getBoolean("run_unpriced_$runId", false)

    suspend fun saveRunTotals(runId: String, costUsd: Double, tokens: Long, containsUnpriced: Boolean = false,
                              hasPrice: Boolean = costUsd > 0.0): Unit = withContext(Dispatchers.IO) {
        runWrites.withLock {
            val current = runTotals(runId)
            preferences.edit()
                .putString("run_usd_$runId", maxOf(current.first, costUsd).toString())
                .putString("run_tokens_$runId", maxOf(current.second, tokens).toString())
                .apply { if (hasPrice) putBoolean("run_priced_$runId", true) }
                .apply { if (containsUnpriced) putBoolean("run_unpriced_$runId", true) }
                .commit()
        }
    }

    suspend fun clearRunTotals(runId: String) = withContext(Dispatchers.IO) {
        runWrites.withLock {
            preferences.edit().remove("run_usd_$runId").remove("run_tokens_$runId")
                .remove("run_unpriced_$runId").remove("run_priced_$runId").apply()
        }
    }

    private fun decimal(key: String): Double? =
        preferences.getString(key, null)?.toDoubleOrNull()?.takeIf { it >= 0 && it.isFinite() }

    private fun nonNegativeLong(key: String): Long? =
        preferences.getString(key, null)?.toLongOrNull()?.takeIf { it >= 0 }

    companion object {
        private const val USER_PRICE = "user_price_per_million"
        private const val MONTH_KEY = "month_key"
        private const val MONTH_USD = "month_usd"
        private const val MONTH_TOKENS = "month_tokens"

        fun isLocal(baseUrl: String): Boolean = LocalEndpointPolicy.isLocal(baseUrl)
    }
}
