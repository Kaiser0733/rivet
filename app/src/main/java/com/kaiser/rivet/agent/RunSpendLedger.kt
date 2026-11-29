package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.storage.SpendStore

data class RunSpendUpdate(
    val label: String?,
    val spendFromEstimate: Boolean,
    val runSpendUsd: Double,
    val runSpendTokens: Long,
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

    fun resetRun(totals: Pair<Double, Long> = 0.0 to 0L) = synchronized(lock) {
        runSpendUsd = totals.first
        runSpendTokens = totals.second
    }

    fun record(config: ProviderConfig, usage: AgentUsage, estimated: Boolean): RunSpendUpdate {
        val tokens = SpendAccounting.tokens(usage, config.type)
        val local = isLocalEndpoint(config.baseUrl)
        val cost = if (local) null else SpendAccounting.cost(
            usage, PricingTable.price(config.model), config.type, readUserPricePerMillionUsd(),
        )
        return synchronized(lock) {
            runSpendTokens += tokens
            runSpendUsd += cost ?: 0.0
            addMonthlySpend(cost ?: 0.0, tokens)
            RunSpendUpdate(
                label = when {
                    local || cost != null -> SpendAccounting.liveLabel(runSpendUsd)
                    else -> SpendAccounting.UNPRICED
                },
                spendFromEstimate = estimated && cost != null,
                runSpendUsd = runSpendUsd,
                runSpendTokens = runSpendTokens,
            )
        }
    }
}
