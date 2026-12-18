package com.kaiser.rivet.ui.provider

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.storage.ProviderStore
import com.kaiser.rivet.storage.SecretStore
import com.kaiser.rivet.storage.SubagentPoolStore
import com.kaiser.rivet.subagent.PoolEntry
import com.kaiser.rivet.subagent.SubagentPool
import com.kaiser.rivet.subagent.SubagentPoolState
import java.util.UUID
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class SubagentSelectionUpgradeJiTTest {
    @get:Rule val files = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val provider = ProviderConfig("saved", ProviderType.OpenAiCompatible, "Private",
        "https://example.invalid/v1", "chat")
    private val configs = MutableStateFlow(listOf(provider))
    private val worker = PoolEntry(provider.id, "worker", provider.baseUrl)
    private val stored = stringPreferencesKey("state")

    @Before fun setup() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun teardown() = Dispatchers.resetMain()

    private suspend fun open(block: suspend (DataStore<Preferences>, DataStore<Preferences>) -> Unit) {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        fun store(name: String) = PreferenceDataStoreFactory.create(scope = scope) {
            files.root.resolve("$name.preferences_pb")
        }
        try {
            block(store("subagents"), store("providers"))
        } finally {
            job.cancelAndJoin()
        }
    }

    private suspend fun withVm(pool: SubagentPoolStore, block: suspend (ProvidersViewModel) -> Unit) {
        val vm = ProvidersViewModel(app, key, pool)
        try {
            block(vm)
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test fun readsPreviousBuildBytesAfterRestartWithoutRequiringTheChatDefault() = runBlocking {
        // 14d56d3c's JSON (not re-encoded through the candidate serializer).
        open { data, _ ->
            data.edit {
                it[stored] = """{"allowAgentChoice":false,"entries":[{"configId":"saved","model":"worker","catalogEndpoint":"https://example.invalid/v1"}],"fixed":{"configId":"saved","model":"worker","catalogEndpoint":"https://example.invalid/v1"}}"""
            }
        }
        open { data, _ ->
            val pool = SubagentPoolStore(data, configs)
            val restored = pool.load()
            assertEquals(SubagentPoolState(false, listOf(worker), worker), restored)
            assertEquals("worker", SubagentPool.resolve(restored, configs.value).fixed?.config?.model)
            assertTrue(subagentModelRows(restored, configs.value).single().second.single { it.first.model == "worker" }.second)
        }
    }

    @Test fun settingsPicksSurviveReopenAndSavingWhileTheProviderIsAbsent() = runBlocking {
        open { data, _ ->
            val pool = SubagentPoolStore(data, configs)
            withVm(pool) { vm ->
                vm.toggleSubagentModel(provider.copy(model = "worker"), fromCatalog = true)
                vm.setFixedSubagentModel(provider.copy(model = "assistant"), fromCatalog = true)
                vm.setSubagentAllowAgentChoice(false)
                val expected = SubagentPoolState(false, listOf(worker), worker.copy(model = "assistant"))
                withTimeout(5000) { pool.state.first { it == expected } }
            }
        }
        configs.value = emptyList()
        open { data, _ ->
            val pool = SubagentPoolStore(data, configs)
            val missing = pool.load()
            assertEquals("assistant", missing.fixed?.model)
            assertTrue(subagentSummary(missing, emptyList()).contains("unavailable", true))
            assertFalse(SubagentPool.resolve(missing, emptyList()).canSpawn)
            withVm(pool) { vm ->
                // Wait for the restored selection, not the ViewModel's initial default.
                assertFalse(missing.allowAgentChoice)
                withTimeout(5000) { vm.subagentPoolState.first { it == missing } }
                // Start watching the store's emission before saving so the cold DataStore
                // collector cannot race the edit and miss the persisted change.
                val observed = missing.copy(allowAgentChoice = true)
                coroutineScope {
                    val ready = CompletableDeferred<Unit>()
                    val persisted = async {
                        pool.state
                            .onEach { if (it == missing) ready.complete(Unit) }
                            .first { it == observed }
                    }
                    withTimeout(5000) { ready.await() }
                    vm.setSubagentAllowAgentChoice(true)
                    withTimeout(5000) { persisted.await() }
                }
            }
        }
        configs.value = listOf(provider)
        open { data, _ ->
            val restored = SubagentPoolStore(data, configs).load()
            assertEquals(listOf(worker), restored.entries)
            assertEquals("assistant", restored.fixed?.model)
            assertTrue(SubagentPool.resolve(restored, configs.value).canSpawn)
        }
    }

    @Test fun catalogOmissionDisablesWithoutUntickingAndTheSameModelCanReturn() = runBlocking {
        open { data, _ ->
            val pool = SubagentPoolStore(data, configs)
            val pick = PoolEntry(provider.id, provider.model, provider.baseUrl)
            pool.save(SubagentPoolState(entries = listOf(pick), fixed = pick))
            withVm(pool) { vm ->
                var catalog = listOf(ModelInfo("other", "Other"))
                vm.clientFactory = { _, _ ->
                    object : ProviderClient {
                        override suspend fun listModels() = catalog
                        override suspend fun testConnection() = error("No requests")
                        override suspend fun streamAgent(request: com.kaiser.rivet.provider.AgentRequest,
                            onReasoning: (String) -> Unit, onDelta: (String) -> Unit) = error("No requests")
                    }
                }
                vm.loadWorkerModelCatalogs(configs.value)
                val missing = pool.load()
                assertEquals(provider.model, missing.entries.single().model)
                assertFalse(SubagentPool.resolve(missing, configs.value).canSpawn)
                assertTrue(subagentSummary(missing, configs.value).contains("unavailable", true))
                catalog = listOf(ModelInfo(provider.model, "Back"))
                vm.loadWorkerModelCatalogs(configs.value)
                assertTrue(SubagentPool.resolve(pool.load(), configs.value).canSpawn)
            }
        }
    }

    @Test fun providerMarkedUnavailableCannotBeOfferedOrSpawned() {
        val state = SubagentPoolState(entries = listOf(worker), fixed = worker)
        val unavailable = listOf(provider.copy(unavailableModels = setOf("worker")))
        assertFalse(SubagentPool.resolve(state, unavailable).canSpawn)
        assertFalse(SubagentPool.resolve(state.copy(allowAgentChoice = false), unavailable).canSpawn)
        assertTrue(SubagentPool.resolve(state, configs.value).canSpawn)
    }

    @Test fun deletingAndRecreatingTheSameAccountRebindsOnlyThatAccount() = runBlocking {
        val secrets = SecretStore(app, key)
        val nonce = UUID.randomUUID().toString()
        open { data, providers ->
            val source = ProviderStore(app, secrets, providers)
            val pool = SubagentPoolStore(app, source, data)
            val selected = provider.copy(id = UUID.randomUUID().toString())
            assertTrue(secrets.saveApiKey(selected.id, nonce))
            source.save(selected)
            val pick = PoolEntry(selected.id, selected.model, selected.baseUrl)
            pool.save(SubagentPoolState(entries = listOf(pick), fixed = pick))
            assertTrue(SubagentPool.resolve(pool.load(), source.configSnapshot()).canSpawn)
            assertFalse(data.data.first()[stored]!!.contains(nonce))
            source.delete(selected.id)
        }
        open { data, providers ->
            val source = ProviderStore(app, secrets, providers)
            val pool = SubagentPoolStore(app, source, data)
            val sibling = provider.copy(id = UUID.randomUUID().toString())
            val replacement = provider.copy(id = UUID.randomUUID().toString(), name = "Renamed")
            assertTrue(secrets.saveApiKey(sibling.id, UUID.randomUUID().toString()))
            source.save(sibling)
            assertFalse(SubagentPool.resolve(pool.load(), source.configSnapshot()).canSpawn)
            assertTrue(secrets.saveApiKey(replacement.id, nonce))
            source.save(replacement)
            val resolved = SubagentPool.resolve(pool.load(), source.configSnapshot())
            assertEquals(replacement.id, resolved.fixed?.config?.id)
            assertEquals(replacement.id, resolved.entries.single().config.id)
            source.delete(sibling.id)
            source.delete(replacement.id)
        }
    }
}
