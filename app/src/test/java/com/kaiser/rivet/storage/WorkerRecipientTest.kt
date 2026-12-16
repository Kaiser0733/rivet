package com.kaiser.rivet.storage

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.kaiser.rivet.chat.StoredProviderRuntimeSource
import com.kaiser.rivet.provider.ChatGptBundle
import com.kaiser.rivet.provider.MAX_RETAINED_MODELS
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderHeader
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.subagent.PoolEntry
import com.kaiser.rivet.subagent.SubagentPool
import com.kaiser.rivet.subagent.SubagentPoolState
import java.util.UUID
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class WorkerRecipientTest {
    @get:Rule val files = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val secrets = SecretStore(app, KeyGenerator.getInstance("AES").generateKey())
    private val original = ProviderConfig(UUID.randomUUID().toString(), ProviderType.OpenAiCompatible,
        "My provider", "https://example.invalid/v1", "first")
    private val pick = PoolEntry(original.id, "worker", original.baseUrl)
    private val job = SupervisorJob()
    private fun data(name: String) = PreferenceDataStoreFactory.create(
        scope = CoroutineScope(job + Dispatchers.IO),
    ) { files.root.resolve("$name.preferences_pb") }
    private val workerData by lazy { data("workers") }
    private val source by lazy { ProviderStore(app, secrets, data("providers")) }
    private val pool by lazy { SubagentPoolStore(app, source, workerData) }
    private val raw = stringPreferencesKey("state")
    private val nonce = UUID.randomUUID().toString()

    private suspend fun add(config: ProviderConfig) {
        assertTrue(secrets.saveApiKey(config.id, nonce))
        source.save(config)
    }

    private suspend fun canSpawn() = SubagentPool.resolve(pool.load(), source.configSnapshot()).canSpawn

    @org.junit.After fun tearDown() = runBlocking { job.cancelAndJoin() }

    @Test fun onlyOneExactAccountCanReconnectWhileTheOriginalIdIsGone() = runBlocking {
        add(original)
        pool.save(SubagentPoolState(entries = listOf(pick)))
        source.delete(original.id)
        assertFalse(canSpawn())
        val first = original.copy(id = "new1")
        val other = original.copy(id = "new2")
        add(first)
        add(other)
        assertFalse(canSpawn())
        assertEquals(pick.configId, pool.load().entries.single().configId)
        source.delete(first.id)
        assertTrue(canSpawn())
        assertEquals(other.id, pool.load().entries.single().configId)
    }

    @Test fun migratingLegacyBytesRequiresTheOriginalUuidBeforeAnyRebinding() = runBlocking {
        workerData.edit {
            it[raw] = Json.encodeToString(SubagentPoolState.serializer(), SubagentPoolState(entries = listOf(pick)))
        }
        add(original.copy(id = "same-looking"))
        assertFalse(canSpawn())
        assertEquals(pick, pool.load().entries.single())
        add(original)
        assertTrue(canSpawn())
        val seal = pool.load().entries.single().recipient
        assertNotNull(seal)
        source.delete(original.id)
        assertTrue(canSpawn())
        assertEquals("same-looking", pool.load().entries.single().configId)
        assertEquals(seal, pool.load().entries.single().recipient)
    }

    @Test fun authTypeEndpointAndHeaderChangesCannotInheritAWorkerOrReachTheDispatchGate() = runBlocking {
        add(original)
        pool.save(SubagentPoolState(entries = listOf(pick)))
        val verified = pool.load().entries.single()
        val seal = requireNotNull(verified.recipient)
        val runtime = StoredProviderRuntimeSource(source, secrets)
        assertTrue(runtime.confirmsWorker(original, seal))
        assertFalse(verified.toString().contains(seal.encoded))
        assertFalse(workerData.data.first()[raw]!!.contains(nonce))
        for (changed in listOf(
            original.copy(type = ProviderType.OpenAi),
            original.copy(baseUrl = "https://other.invalid/v1"),
            original.copy(headers = listOf(ProviderHeader("X-Team", UUID.randomUUID().toString()))),
        )) {
            source.save(changed)
            assertFalse(runtime.confirmsWorker(changed, seal))
            assertFalse(canSpawn())
        }
        source.save(original)
        assertTrue(secrets.saveApiKey(original.id, UUID.randomUUID().toString()))
        assertFalse(runtime.confirmsWorker(original, seal))
        assertFalse(canSpawn())
        secrets.clearApiKey(original.id)
        assertFalse(canSpawn())
        assertTrue(secrets.saveApiKey(original.id, nonce))
        assertTrue(canSpawn())
        assertEquals(verified, pool.load().entries.single())
    }

    @Test fun oauthRefreshKeepsIdentityButDifferentSubjectOrScopeDoesNot() {
        val plan = original.copy(type = ProviderType.ChatGptPlan)
        val bundle = ChatGptBundle("fixture", "", "", "", 3000, 0, listOf("a", "b"), "subject", null)
        fun set(value: ChatGptBundle) {
            assertTrue(secrets.saveOAuthBundle(plan.id, Json.encodeToString(ChatGptBundle.serializer(), value)))
        }
        set(bundle)
        val seal = requireNotNull(secrets.workerRecipients.seal(plan))
        set(bundle.copy(accessToken = UUID.randomUUID().toString(), savedAtMs = 1, scopes = listOf("b", "a")))
        assertTrue(secrets.workerRecipients.matches(plan, seal))
        set(bundle.copy(sub = "different"))
        assertFalse(secrets.workerRecipients.matches(plan, seal))
        set(bundle.copy(scopes = listOf("a")))
        assertFalse(secrets.workerRecipients.matches(plan, seal))
    }

    @Test fun incompleteCatalogIsNotEvidenceOfRemoval() = runBlocking {
        add(original)
        pool.save(SubagentPoolState(entries = listOf(pick)))
        pool.refreshCatalog(original, List(MAX_RETAINED_MODELS) { ModelInfo("m$it", "Item") })
        assertTrue(canSpawn())
        pool.refreshCatalog(original, emptyList())
        assertFalse(canSpawn())
        pool.refreshCatalog(original, listOf(ModelInfo("worker", "Worker")))
        assertTrue(canSpawn())
    }

    @Test fun firstCatalogAfterProviderRecreationRestoresPreviouslyMissingModelWithoutOpeningSettingsTwice() = runBlocking {
        add(original)
        pool.save(SubagentPoolState(entries = listOf(pick), fixed = pick))
        pool.refreshCatalog(original, emptyList())
        assertFalse(canSpawn())
        source.delete(original.id)
        val replacement = original.copy(id = "new")
        add(replacement)
        // No load or collector in between re-adding and receiving a successful catalog.
        pool.refreshCatalog(replacement, listOf(ModelInfo(pick.model, "Back")))
        val resolved = SubagentPool.resolve(pool.load(), source.configSnapshot())
        assertEquals(replacement.id, resolved.entries.single().config.id)
        assertEquals(replacement.id, resolved.fixed?.config?.id)
    }

    @Test fun aMalformedRecordCannotBeOverwrittenWithAnEmptyProjection() = runBlocking {
        val bad = """{"entries":[{"unknown":true}]}"""
        workerData.edit { it[raw] = bad }
        assertTrue(runCatching { pool.update { it.copy(allowAgentChoice = false) } }.isFailure)
        assertEquals(bad, workerData.data.first()[raw])
    }
}
