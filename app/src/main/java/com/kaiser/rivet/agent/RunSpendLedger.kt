package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.EndpointCatalog
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.storage.SpendStore

data class RunSpendUpdate(
    val label: String?,
    val spendFromEstimate: Boolean,
    val runSpendUsd: Double,
    val runSpendTokens: Long,
    val containsUnpriced: Boolean,
)

/** Synchronized usage accounting shared by the coordinator and workers in one run. */
class RunSpendLedger(
    private val addMonthlySpend: (costUsd: Double, tokens: Long) -> Unit,
    private val readUserPricePerMillionUsd: () -> Double?,
    private val isLocalEndpoint: (String) -> Boolean = { SpendStore.isLocal(it) },
) {
    constructor(
        spendStore: SpendStore,
        readUserPricePerMillionUsd: () -> Double? = { spendStore.userPricePerMillionUsd() },
    ) : this(spendStore::add, readUserPricePerMillionUsd)

    private val lock = Any()
    private var runSpendUsd = 0.0
    private var runSpendTokens = 0L
    private var unpriced = false
    val containsUnpriced: Boolean get() = synchronized(lock) { unpriced }

    fun resetRun(totals: Pair<Double, Long> = 0.0 to 0L, containsUnpriced: Boolean = false) = synchronized(lock) {
        runSpendUsd = totals.first
        runSpendTokens = totals.second
        unpriced = containsUnpriced
    }

    fun record(config: ProviderConfig, usage: AgentUsage, estimated: Boolean): RunSpendUpdate {
        val tokens = SpendAccounting.tokens(usage, config.type)
        val unmetered = isLocalEndpoint(config.baseUrl) || config.type == ProviderType.ChatGptPlan
        val reported = usage.reportedCostUsd?.takeIf { EndpointCatalog.scope(config) == "openrouter" && it.isFinite() && it >= 0 }
        val cost = if (unmetered) null else reported ?: SpendAccounting.cost(
            usage, EndpointCatalog.lookup(config)?.pricing, config.type, readUserPricePerMillionUsd(),
        )
        return synchronized(lock) {
            if (cost == null && !unmetered) unpriced = true
            runSpendTokens += tokens
            runSpendUsd += cost ?: 0.0
            addMonthlySpend(cost ?: 0.0, tokens)
            RunSpendUpdate(
                label = when {
                    unpriced -> null
                    cost != null && runSpendUsd == 0.0 -> "$0.00"
                    unmetered || cost != null -> SpendAccounting.liveLabel(runSpendUsd)
                    else -> null
                },
                spendFromEstimate = estimated && cost != null && !unpriced,
                runSpendUsd = runSpendUsd,
                runSpendTokens = runSpendTokens,
                containsUnpriced = unpriced,
            )
        }
    }
}
