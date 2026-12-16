package com.kaiser.rivet.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.kaiser.rivet.provider.MAX_RETAINED_MODELS
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.subagent.PoolEntry
import com.kaiser.rivet.subagent.RecipientSeal
import com.kaiser.rivet.subagent.SubagentPoolState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

private val Context.subagentPoolData: DataStore<Preferences> by preferencesDataStore("subagents")

class SubagentPoolStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val configs: Flow<List<ProviderConfig>>,
    private val recipients: WorkerRecipients? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val stateKey = stringPreferencesKey("state")

    // Persist choices, not a projection of which ones are runnable today.
    val state: Flow<SubagentPoolState> = dataStore.data.combine(configs) { preferences, current ->
        val raw = preferences[stateKey]
        val saved = decode(raw)
        val bound = bind(saved, current)
        if (bound != saved && encode(bound) != encode(saved)) {
            val migrated = encode(bound)
            val latest = dataStore.edit {
                if (it[stateKey] == raw) it[stateKey] = migrated
            }
            // An edit won the race with migration. Wait for its fresh emission.
            if (latest[stateKey] != migrated) return@combine null
        }
        bound
    }.mapNotNull { it }.distinctUntilChanged().flowOn(Dispatchers.IO)

    suspend fun save(state: SubagentPoolState) {
        update { state }
    }

    internal suspend fun update(transform: (SubagentPoolState) -> SubagentPoolState): SubagentPoolState =
        withContext(Dispatchers.IO) {
            val current = configs.first()
            var result: SubagentPoolState? = null
            dataStore.edit { prefs ->
                val saved = decode(prefs[stateKey])
                val old = bind(saved, current)
                val next = bind(transform(old), current)
                if (recipients != null) {
                    // Don't create a fresh cloud grant while its recipient is unverifiable.
                    val previous = old.entries + listOfNotNull(old.fixed)
                    val picks = next.entries + listOfNotNull(next.fixed)
                    check(picks.none { it.catalogEndpoint != null && it.recipient == null && it !in previous })
                }
                if (next != saved) prefs[stateKey] = encode(next)
                result = next
            }
            checkNotNull(result)
        }

    internal suspend fun refreshCatalog(config: ProviderConfig, models: List<ModelInfo>) = withContext(Dispatchers.IO) {
        val current = configs.first()
        val provider = current.singleOrNull { it.id == config.id } ?: return@withContext
        if (provider.baseUrl != config.baseUrl || provider.type != config.type || provider.headers != config.headers) {
            return@withContext
        }
        val ids = models.mapTo(hashSetOf()) { it.id }
        dataStore.edit { prefs ->
            val saved = decode(prefs[stateKey])
            // The first listing may beat settings' state collector on provider re-add.
            val next = bind(saved, current).mapEntries { entry ->
                if (entry.configId != config.id || entry.catalogEndpoint != config.baseUrl ||
                    entry.recipientUnavailable) entry
                else when {
                    entry.model in ids -> entry.copy(catalogMissing = false)
                    models.size < MAX_RETAINED_MODELS -> entry.copy(catalogMissing = true)
                    else -> entry // Truncated lists cannot prove absence.
                }
            }
            if (next != saved) prefs[stateKey] = encode(next)
        }
        Unit
    }

    suspend fun load(): SubagentPoolState = state.first()

    private fun decode(raw: String?): SubagentPoolState =
        if (raw == null) SubagentPoolState() else json.decodeFromString(SubagentPoolState.serializer(), raw)

    private fun encode(state: SubagentPoolState) = json.encodeToString(SubagentPoolState.serializer(), state)

    private fun bind(state: SubagentPoolState, current: List<ProviderConfig>): SubagentPoolState {
        val verifier = recipients ?: return state
        val byId = current.groupBy { it.id }
        val seals = mutableMapOf<String, RecipientSeal?>()
        val verified = mutableMapOf<Pair<String, RecipientSeal>, Boolean>()
        fun matches(config: ProviderConfig, seal: RecipientSeal) =
            verified.getOrPut(config.id to seal) { verifier.matches(config, seal) }

        return state.mapEntries { entry ->
            val original = byId[entry.configId]?.singleOrNull()
            val seal = entry.recipient
            when {
                seal != null -> {
                    val candidate = if (entry.configId in byId) original?.takeIf { matches(it, seal) }
                    else current.singleOrNull { it.baseUrl == entry.catalogEndpoint && matches(it, seal) }
                    if (candidate == null) entry.copy(recipientUnavailable = true)
                    else entry.copy(configId = candidate.id, recipientUnavailable = false)
                }
                original == null || original.type == ProviderType.Local -> entry
                entry.catalogEndpoint != null && entry.catalogEndpoint != original.baseUrl -> entry
                entry.catalogEndpoint == null && entry.model != original.model -> entry
                else -> {
                    // Legacy rows can establish a binding only while their original UUID exists.
                    val proof = seals.getOrPut(original.id) { verifier.seal(original) }
                    if (proof == null) entry.copy(recipientUnavailable = entry.catalogEndpoint != null)
                    else entry.copy(catalogEndpoint = original.baseUrl, recipient = proof, recipientUnavailable = false)
                }
            }
        }
    }

    constructor(
        context: Context,
        providerStore: ProviderStore = ProviderStore(context),
        dataStore: DataStore<Preferences> = context.subagentPoolData,
    ) : this(dataStore, providerStore.configs, providerStore.workerRecipients)
}

private fun SubagentPoolState.mapEntries(transform: (PoolEntry) -> PoolEntry) =
    copy(entries = entries.map(transform), fixed = fixed?.let(transform))
