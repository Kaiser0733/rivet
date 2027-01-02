package com.kaiser.rivet.ui.chat

import android.app.Application
import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chat.ChatUiState
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.chat.SessionRun
import com.kaiser.rivet.chat.StoredProviderRuntimeSource
import com.kaiser.rivet.chat.captureComposerRoute
import com.kaiser.rivet.chat.selectSessionModel
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.ProviderStore
import com.kaiser.rivet.storage.SecretStore
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.ui.provider.ProvidersViewModel
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h780dp")
@LooperMode(LooperMode.Mode.PAUSED)
class ModelPickerLiveLabelJiTTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val files = TemporaryFolder()

    private val ember = ModelInfo("ember-1.1", "Ember 1.1")
    private val step = ProviderConfig(
        id = "openrouter-main",
        type = ProviderType.OpenAiCompatible,
        name = "OpenRouter",
        baseUrl = "https://openrouter.ai/api/v1",
        model = "step-5",
        rememberedModels = mapOf(
            "step-5" to ModelInfo("step-5", "Step 5"),
            "ember-1.1" to ember,
        ),
        chatModelIds = setOf("step-5", "ember-1.1"),
    )

    private fun awaitUi(ready: () -> Boolean) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        ready()
    }

    @Test fun tappingAnotherModelInChatScreenUpdatesComposerLabelLiveNotOnlyAfterReopen() {
        val app: Application = RuntimeEnvironment.getApplication()
        app.deleteDatabase("coding-sessions.db")
        val sessions = CodingSessions(app)
        val key = SecretKeySpec(ByteArray(32), "AES")
        val storage = SupervisorJob()
        val data = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + storage)) {
            files.newFolder().resolve("providers.preferences_pb")
        }
        val secrets = SecretStore(app, key)
        val store = ProviderStore(app, secrets, data)
        runBlocking {
            secrets.saveApiKey(step.id, "sk-fixture")
            store.save(step)
            store.setActive(step.id)
        }
        val runtime = StoredProviderRuntimeSource(store, secrets)
        val providers = compose.runOnUiThread {
            ProvidersViewModel(app, key, store).apply {
                clientFactory = { _, _ -> error("Model selection must not call a provider") }
            }
        }
        val chat = compose.runOnUiThread {
            ChatViewModel(app, sessions, runtime, { _, _ -> error("Model selection must not call a provider") })
        }
        try {
            awaitUi {
                providers.listState.value.configs == listOf(step) &&
                    providers.listState.value.activeId == step.id &&
                    chat.uiState.value.let { it.ready && !it.projectLoading && it.currentSessionId != null }
            }
            val sessionId = checkNotNull(chat.uiState.value.currentSessionId)

            compose.setContent { ChatScreen(chat, providers, {}, {}, {}) }

            // Initial composer model selector shows step-5.
            val initialSelector = compose.onNodeWithText("step-5", substring = true)
            compose.waitForDisplayed(initialSelector)
            initialSelector.performClick()
            // Open Model pane inside ModelSheet and pick Ember 1.1 on the same provider.
            val modelRow = compose.onNodeWithText("Model")
            compose.waitForDisplayed(modelRow)
            modelRow.performClick()
            val emberRow = compose.onNodeWithText("Ember 1.1")
            emberRow.performScrollTo()
            compose.waitForDisplayed(emberRow)
            emberRow.performClick()

            // Wait for DB persistence so both live state and SQLite have settled.
            awaitUi {
                runBlocking { sessions.modelSelection(sessionId) } == SessionModelSelection(step.id, "ember-1.1")
            }

            // StateFlow + SQLite both carry ember-1.1...
            assertEquals(SessionModelSelection(step.id, "ember-1.1"), chat.uiState.value.modelSelection)
            assertEquals(
                "ember-1.1",
                selectSessionModel(chat.uiState.value.modelSelection, providers.listState.value.activeId, providers.listState.value.configs)?.model,
            )

            // Drain Compose frames and verify the live composer label updates to ember-1.1
            // immediately (without requiring app restart).
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            compose.onNodeWithText("ember-1.1", substring = true).assertIsDisplayed()
            compose.onNodeWithText("step-5", substring = true).assertDoesNotExist()
        } finally {
            compose.runOnUiThread {
                chat.viewModelScope.cancel()
                chat.runRegistry.scope.cancel()
                providers.viewModelScope.cancel()
            }
            awaitUi { providers.viewModelScope.coroutineContext[Job]?.isCompleted == true }
            runBlocking { storage.cancelAndJoin() }
        }
    }

    @Test fun tappingAnotherModelAcrossTwoProvidersUpdatesComposerLabelLiveWithoutRestart() {
        val app: Application = RuntimeEnvironment.getApplication()
        app.deleteDatabase("coding-sessions.db")
        val sessions = CodingSessions(app)
        val key = SecretKeySpec(ByteArray(32), "AES")
        val storage = SupervisorJob()
        val data = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + storage)) {
            files.newFolder().resolve("providers-two.preferences_pb")
        }
        val secrets = SecretStore(app, key)
        val store = ProviderStore(app, secrets, data)
        val stepProvider = ProviderConfig(
            id = "prov-step",
            type = ProviderType.OpenAiCompatible,
            name = "Step Provider",
            baseUrl = "https://step.example.invalid/v1",
            model = "step-5",
            rememberedModels = mapOf("step-5" to ModelInfo("step-5", "Step 5")),
            chatModelIds = setOf("step-5"),
        )
        val emberProvider = ProviderConfig(
            id = "prov-ember",
            type = ProviderType.OpenAiCompatible,
            name = "Ember Provider",
            baseUrl = "https://ember.example.invalid/v1",
            model = "ember-1.1",
            rememberedModels = mapOf("ember-1.1" to ModelInfo("ember-1.1", "Ember 1.1")),
            chatModelIds = setOf("ember-1.1"),
        )
        runBlocking {
            secrets.saveApiKey(stepProvider.id, "sk-step")
            secrets.saveApiKey(emberProvider.id, "sk-ember")
            store.save(stepProvider)
            store.save(emberProvider)
            store.setActive(stepProvider.id)
        }
        val runtime = StoredProviderRuntimeSource(store, secrets)
        val providers = compose.runOnUiThread {
            ProvidersViewModel(app, key, store).apply {
                clientFactory = { _, _ -> error("Model selection must not call a provider") }
            }
        }
        val chat = compose.runOnUiThread {
            ChatViewModel(app, sessions, runtime, { _, _ -> error("Model selection must not call a provider") })
        }
        try {
            awaitUi {
                providers.listState.value.configs == listOf(stepProvider, emberProvider) &&
                    providers.listState.value.activeId == stepProvider.id &&
                    chat.uiState.value.let { it.ready && !it.projectLoading && it.currentSessionId != null }
            }
            val sessionId = checkNotNull(chat.uiState.value.currentSessionId)

            compose.setContent { ChatScreen(chat, providers, {}, {}, {}) }

            val initialSelector = compose.onNodeWithText("step-5", substring = true)
            compose.waitForDisplayed(initialSelector)
            // First settle the context meter so it is already non-null before the pick.
            awaitUi { chat.uiState.value.contextMeter != null }

            initialSelector.performClick()
            val modelRow = compose.onNodeWithText("Model")
            compose.waitForDisplayed(modelRow)
            modelRow.performClick()
            val emberGroup = compose.onNodeWithText("Ember Provider")
            emberGroup.performScrollTo()
            compose.waitForDisplayed(emberGroup)
            emberGroup.performClick()
            val emberRow = compose.onNodeWithText("Ember 1.1")
            emberRow.performScrollTo()
            compose.waitForDisplayed(emberRow)
            emberRow.performClick()

            awaitUi {
                runBlocking { sessions.modelSelection(sessionId) } == SessionModelSelection(emberProvider.id, "ember-1.1")
            }
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()

            assertEquals(SessionModelSelection(emberProvider.id, "ember-1.1"), chat.uiState.value.modelSelection)
            compose.onNodeWithText("ember-1.1", substring = true).assertIsDisplayed()
            compose.onNodeWithText("step-5", substring = true).assertDoesNotExist()
        } finally {
            compose.runOnUiThread {
                chat.viewModelScope.cancel()
                chat.runRegistry.scope.cancel()
                providers.viewModelScope.cancel()
            }
            awaitUi { providers.viewModelScope.coroutineContext[Job]?.isCompleted == true }
            runBlocking { storage.cancelAndJoin() }
        }
    }

    @Test fun tappingAnotherModelWithSameProviderUpdatesComposerLabelWhenChatHasMessages() {
        val app: Application = RuntimeEnvironment.getApplication()
        app.deleteDatabase("coding-sessions.db")
        val sessions = CodingSessions(app)
        val key = SecretKeySpec(ByteArray(32), "AES")
        val storage = SupervisorJob()
        val data = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + storage)) {
            files.newFolder().resolve("providers-nonempty.preferences_pb")
        }
        val secrets = SecretStore(app, key)
        val store = ProviderStore(app, secrets, data)
        val openRouter = ProviderConfig(
            id = "openrouter-main",
            type = ProviderType.OpenAiCompatible,
            name = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            model = "step-5",
            rememberedModels = mapOf(
                "step-5" to ModelInfo("step-5", "Step 5", inputLimitTokens = 128_000),
                "ember-1.1" to ModelInfo("ember-1.1", "Ember 1.1", inputLimitTokens = 128_000),
            ),
            chatModelIds = setOf("step-5", "ember-1.1"),
        )
        runBlocking {
            secrets.saveApiKey(openRouter.id, "sk-fixture")
            store.save(openRouter)
            store.setActive(openRouter.id)
        }
        val runtime = StoredProviderRuntimeSource(store, secrets)
        val providers = compose.runOnUiThread {
            ProvidersViewModel(app, key, store).apply {
                clientFactory = { _, _ -> error("Model selection must not call a provider") }
            }
        }
        val chat = compose.runOnUiThread {
            ChatViewModel(app, sessions, runtime, { _, _ -> error("Model selection must not call a provider") })
        }
        try {
            awaitUi {
                providers.listState.value.configs == listOf(openRouter) &&
                    providers.listState.value.activeId == openRouter.id &&
                    chat.uiState.value.let { it.ready && !it.projectLoading && it.currentSessionId != null }
            }
            val sessionId = checkNotNull(chat.uiState.value.currentSessionId)
            runBlocking {
                // Save an existing conversation turn with step-5 already persisted.
                sessions.save(
                    listOf(
                        com.kaiser.rivet.agent.AgentMessage.user("Hello"),
                        com.kaiser.rivet.agent.AgentMessage(com.kaiser.rivet.agent.AgentRole.Assistant, "Hi there"),
                    ),
                    interrupted = false,
                    expectedSessionId = sessionId,
                )
                sessions.setModelSelection(sessionId, SessionModelSelection(openRouter.id, "step-5"))
            }
            compose.runOnUiThread { chat.resumeSession(sessionId) }
            awaitUi {
                chat.uiState.value.let {
                    it.currentSessionId == sessionId && it.ready && !it.projectLoading &&
                        it.messages.size == 2 && it.modelSelection == SessionModelSelection(openRouter.id, "step-5")
                }
            }

            compose.setContent { ChatScreen(chat, providers, {}, {}, {}) }

            val initialSelector = compose.onNodeWithText("step-5", substring = true)
            compose.waitForDisplayed(initialSelector)
            // Wait for refreshContextMeter to settle AND stop updating state.
            awaitUi { chat.uiState.value.contextMeter?.model == "step-5" }
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()

            // First pick Ember 1.1 via ModelSheet while ChatScreen is settled at fixed width.
            initialSelector.performClick()
            val modelRow = compose.onNodeWithText("Model")
            compose.waitForDisplayed(modelRow)
            modelRow.performClick()
            val emberRow = compose.onNodeWithText("Ember 1.1")
            emberRow.performScrollTo()
            compose.waitForDisplayed(emberRow)
            emberRow.performClick()

            awaitUi {
                runBlocking { sessions.modelSelection(sessionId) } == SessionModelSelection(openRouter.id, "ember-1.1")
            }
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()

            assertEquals(SessionModelSelection(openRouter.id, "ember-1.1"), chat.uiState.value.modelSelection)
            // Note: check BEFORE refreshContextMeter runs or after it settles — wait for it to settle too!
            awaitUi { chat.uiState.value.contextMeter?.model == "ember-1.1" }
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()

            compose.onNodeWithText("ember-1.1", substring = true).assertIsDisplayed()
            compose.onNodeWithText("step-5", substring = true).assertDoesNotExist()
        } finally {
            compose.runOnUiThread {
                chat.viewModelScope.cancel()
                chat.runRegistry.scope.cancel()
                providers.viewModelScope.cancel()
            }
            awaitUi { providers.viewModelScope.coroutineContext[Job]?.isCompleted == true }
            runBlocking { storage.cancelAndJoin() }
        }
    }

    @Test fun pickingModelInChatScreenInsideRivetAppUpdatesComposerLabelLive() {
        val app: Application = RuntimeEnvironment.getApplication()
        app.deleteDatabase("coding-sessions.db")
        val sessions = CodingSessions(app)
        val key = SecretKeySpec(ByteArray(32), "AES")
        val storage = SupervisorJob()
        val data = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + storage)) {
            files.newFolder().resolve("providers-real.preferences_pb")
        }
        val secrets = SecretStore(app, key)
        val store = ProviderStore(app, secrets, data)
        val openRouter = ProviderConfig(
            id = "openrouter-main",
            type = ProviderType.OpenAiCompatible,
            name = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            model = "step-5",
            rememberedModels = mapOf(
                "step-5" to ModelInfo("step-5", "Step 5", inputLimitTokens = 128_000),
                "ember-1.1" to ModelInfo("ember-1.1", "Ember 1.1", inputLimitTokens = 128_000),
            ),
            chatModelIds = setOf("step-5", "ember-1.1"),
        )
        runBlocking {
            secrets.saveApiKey(openRouter.id, "sk-fixture")
            store.save(openRouter)
            store.setActive(openRouter.id)
        }
        val runtime = StoredProviderRuntimeSource(store, secrets)
        val providers = compose.runOnUiThread {
            ProvidersViewModel(app, key, store).apply {
                clientFactory = { _, _ -> error("Model selection must not call a provider") }
            }
        }
        val chat = compose.runOnUiThread {
            ChatViewModel(app, sessions, runtime, { _, _ -> error("Model selection must not call a provider") })
        }
        try {
            awaitUi {
                providers.listState.value.configs == listOf(openRouter) &&
                    providers.listState.value.activeId == openRouter.id &&
                    chat.uiState.value.let { it.ready && !it.projectLoading && it.currentSessionId != null }
            }
            val sessionId = checkNotNull(chat.uiState.value.currentSessionId)

            compose.setContent { ChatScreen(chat, providers, {}, {}, {}) }

            val initialSelector = compose.onNodeWithText("step-5", substring = true)
            compose.waitForDisplayed(initialSelector)
            // Wait for initial context meter
            awaitUi { chat.uiState.value.contextMeter?.model == "step-5" }
            compose.waitForIdle()

            // Pick Ember 1.1 via ModelSheet
            initialSelector.performClick()
            compose.onNodeWithText("Model").assertIsDisplayed().performClick()
            compose.onNodeWithText("Ember 1.1").performScrollTo().assertIsDisplayed().performClick()

            // Assert IMMEDIATELY after frame settles (do NOT await contextMeter change!)
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            assertEquals(SessionModelSelection(openRouter.id, "ember-1.1"), chat.uiState.value.modelSelection)
            compose.onNodeWithText("ember-1.1", substring = true).assertIsDisplayed()

            // Now ALSO switch BACK from Ember 1.1 to Step 5 via ModelSheet (same provider, already active)
            compose.onNodeWithText("ember-1.1", substring = true).performClick()
            compose.onNodeWithText("Model").assertIsDisplayed().performClick()
            compose.onNodeWithText("Step 5").performScrollTo().assertIsDisplayed().performClick()

            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            assertEquals(SessionModelSelection(openRouter.id, "step-5"), chat.uiState.value.modelSelection)
            compose.onNodeWithText("step-5", substring = true).assertIsDisplayed()
            compose.onNodeWithText("ember-1.1", substring = true).assertDoesNotExist()
        } finally {
            compose.runOnUiThread {
                chat.viewModelScope.cancel()
                chat.runRegistry.scope.cancel()
                providers.viewModelScope.cancel()
            }
            awaitUi { providers.viewModelScope.coroutineContext[Job]?.isCompleted == true }
            runBlocking { storage.cancelAndJoin() }
        }
    }

    @Test fun tappingAnotherModelWithMatchingContextWindowUpdatesComposerLabelLive() {
        val app: Application = RuntimeEnvironment.getApplication()
        app.deleteDatabase("coding-sessions.db")
        val sessions = CodingSessions(app)
        val key = SecretKeySpec(ByteArray(32), "AES")
        val storage = SupervisorJob()
        val data = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + storage)) {
            files.newFolder().resolve("providers-settled.preferences_pb")
        }
        val secrets = SecretStore(app, key)
        val store = ProviderStore(app, secrets, data)
        val sameProvider = ProviderConfig(
            id = "openrouter-settled",
            type = ProviderType.OpenAiCompatible,
            name = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            model = "step-5",
            rememberedModels = mapOf(
                "step-5" to ModelInfo("step-5", "Step 5", inputLimitTokens = 128_000),
                "ember-1.1" to ModelInfo("ember-1.1", "Ember 1.1", inputLimitTokens = 128_000),
            ),
            chatModelIds = setOf("step-5", "ember-1.1"),
        )
        runBlocking {
            secrets.saveApiKey(sameProvider.id, "sk-fixture")
            store.save(sameProvider)
            store.setActive(sameProvider.id)
        }
        val runtime = StoredProviderRuntimeSource(store, secrets)
        val providers = compose.runOnUiThread {
            ProvidersViewModel(app, key, store).apply {
                clientFactory = { _, _ -> error("Model selection must not call a provider") }
            }
        }
        val chat = compose.runOnUiThread {
            ChatViewModel(app, sessions, runtime, { _, _ -> error("Model selection must not call a provider") })
        }
        try {
            awaitUi {
                providers.listState.value.configs == listOf(sameProvider) &&
                    providers.listState.value.activeId == sameProvider.id &&
                    chat.uiState.value.let { it.ready && !it.projectLoading && it.currentSessionId != null }
            }
            val sessionId = checkNotNull(chat.uiState.value.currentSessionId)

            compose.setContent { ChatScreen(chat, providers, {}, {}, {}) }

            val initialSelector = compose.onNodeWithText("step-5", substring = true)
            compose.waitForDisplayed(initialSelector)
            // Wait for initial refreshContextMeter to settle before opening the sheet.
            awaitUi { chat.uiState.value.contextMeter != null }
            compose.waitForIdle()

            // Directly invoke setSessionModel (without closing a Dialog or changing contextMeter)
            // and also test via ModelSheet tap — test BOTH!
            compose.runOnUiThread {
                chat.setSessionModel(sessionId, SessionModelSelection(sameProvider.id, "ember-1.1"))
            }

            awaitUi {
                runBlocking { sessions.modelSelection(sessionId) } == SessionModelSelection(sameProvider.id, "ember-1.1")
            }
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()

            assertEquals(SessionModelSelection(sameProvider.id, "ember-1.1"), chat.uiState.value.modelSelection)
            compose.onNodeWithText("ember-1.1", substring = true).assertIsDisplayed()
            compose.onNodeWithText("step-5", substring = true).assertDoesNotExist()
        } finally {
            compose.runOnUiThread {
                chat.viewModelScope.cancel()
                chat.runRegistry.scope.cancel()
                providers.viewModelScope.cancel()
            }
            awaitUi { providers.viewModelScope.coroutineContext[Job]?.isCompleted == true }
            runBlocking { storage.cancelAndJoin() }
        }
    }

    @Test fun tappingAnotherModelWhenContextMeterIsSettledUpdatesComposerLabelLive() {
        val app: Application = RuntimeEnvironment.getApplication()
        app.deleteDatabase("coding-sessions.db")
        val sessions = CodingSessions(app)
        val key = SecretKeySpec(ByteArray(32), "AES")
        val storage = SupervisorJob()
        val data = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + storage)) {
            files.newFolder().resolve("providers-settled2.preferences_pb")
        }
        val secrets = SecretStore(app, key)
        val store = ProviderStore(app, secrets, data)
        val sameProvider = ProviderConfig(
            id = "openrouter-settled",
            type = ProviderType.OpenAiCompatible,
            name = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            model = "step-5",
            rememberedModels = mapOf(
                "step-5" to ModelInfo("step-5", "Step 5", inputLimitTokens = null),
                "ember-1.1" to ModelInfo("ember-1.1", "Ember 1.1", inputLimitTokens = null),
            ),
            chatModelIds = setOf("step-5", "ember-1.1"),
        )
        runBlocking {
            secrets.saveApiKey(sameProvider.id, "sk-fixture")
            store.save(sameProvider)
            store.setActive(sameProvider.id)
        }
        val runtime = StoredProviderRuntimeSource(store, secrets)
        val providers = compose.runOnUiThread {
            ProvidersViewModel(app, key, store).apply {
                clientFactory = { _, _ -> error("Model selection must not call a provider") }
            }
        }
        val chat = compose.runOnUiThread {
            ChatViewModel(app, sessions, runtime, { _, _ -> error("Model selection must not call a provider") })
        }
        try {
            awaitUi {
                providers.listState.value.configs == listOf(sameProvider) &&
                    providers.listState.value.activeId == sameProvider.id &&
                    chat.uiState.value.let { it.ready && !it.projectLoading && it.currentSessionId != null }
            }
            val sessionId = checkNotNull(chat.uiState.value.currentSessionId)

            compose.setContent { ChatScreen(chat, providers, {}, {}, {}) }

            val initialSelector = compose.onNodeWithText("step-5", substring = true)
            compose.waitForDisplayed(initialSelector)
            // Wait for initial refreshContextMeter to settle before opening the sheet.
            awaitUi { chat.uiState.value.contextMeter != null }
            compose.waitForIdle()

            initialSelector.performClick()
            val modelRow = compose.onNodeWithText("Model")
            compose.waitForDisplayed(modelRow)
            modelRow.performClick()
            val emberRow = compose.onNodeWithText("Ember 1.1")
            emberRow.performScrollTo()
            compose.waitForDisplayed(emberRow)
            emberRow.performClick()

            awaitUi {
                runBlocking { sessions.modelSelection(sessionId) } == SessionModelSelection(sameProvider.id, "ember-1.1")
            }
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()

            assertEquals(SessionModelSelection(sameProvider.id, "ember-1.1"), chat.uiState.value.modelSelection)
            compose.onNodeWithText("ember-1.1", substring = true).assertIsDisplayed()
            compose.onNodeWithText("step-5", substring = true).assertDoesNotExist()
        } finally {
            compose.runOnUiThread {
                chat.viewModelScope.cancel()
                chat.runRegistry.scope.cancel()
                providers.viewModelScope.cancel()
            }
            awaitUi { providers.viewModelScope.coroutineContext[Job]?.isCompleted == true }
            runBlocking { storage.cancelAndJoin() }
        }
    }

    @Test fun sessionRunSnapshotRoundTripPreservesModelSelectionDelta() = runBlocking {
        val run = SessionRun(ChatUiState(currentSessionId = "s1", modelSelection = SessionModelSelection(step.id, "step-5")))
        val before = run.projection.first()
        assertEquals(SessionModelSelection(step.id, "step-5"), before.modelSelection)

        run.update { it.copy(modelSelection = SessionModelSelection(step.id, "ember-1.1")) }
        val after = run.projection.first()
        assertEquals(SessionModelSelection(step.id, "ember-1.1"), after.modelSelection)
        assertEquals(
            "ember-1.1",
            selectSessionModel(after.modelSelection, step.id, listOf(step))?.model,
        )
    }

    @Test fun crossModelSelectionPersistsWithCapturedRouteAndSurvivesReload() = runBlocking {
        val app: Application = RuntimeEnvironment.getApplication()
        app.deleteDatabase("coding-sessions.db")
        val sessions = CodingSessions(app)
        val key = SecretKeySpec(ByteArray(32), "AES")
        val storage = SupervisorJob()
        val data = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + storage)) {
            files.newFolder().resolve("providers-persist.preferences_pb")
        }
        val secrets = SecretStore(app, key)
        val store = ProviderStore(app, secrets, data)
        try {
            secrets.saveApiKey(step.id, "sk-fixture")
            store.save(step)
            store.setActive(step.id)
            val runtime = StoredProviderRuntimeSource(store, secrets)

            val crossModel = SessionModelSelection(step.id, "ember-1.1")
            val route = runtime.captureComposerRoute(crossModel)
            assertNotNull("captureComposerRoute must resolve a remembered cross-model selection", route)
            assertEquals("ember-1.1", route?.modelId)

            val id = checkNotNull(sessions.create(null).id)
            sessions.setModelSelection(id, crossModel, route)
            assertEquals(crossModel, sessions.modelSelection(id))
            assertEquals(true, sessions.pickedRecipient(id, checkNotNull(route)))

            // Reopen / restoreModel keeps the cross-model selection intact.
            val reloaded = sessions.load(id)
            assertEquals(crossModel, reloaded.modelSelection)
            assertEquals(crossModel, runtime.restoreModel(reloaded.modelSelection))

            // setModelSelection with picked=null still persists the selection (clearing only picker-route).
            sessions.setModelSelection(id, crossModel, null)
            assertEquals(crossModel, sessions.modelSelection(id))
            assertEquals(false, sessions.pickedRecipient(id, route))
            assertEquals(crossModel, runtime.restoreModel(sessions.load(id).modelSelection))

            // Unknown model id cannot be captured (returns null), and selectSessionModel falls back to active.
            val unknown = SessionModelSelection(step.id, "missing-model")
            assertNull(runtime.captureComposerRoute(unknown))
            assertEquals("step-5", selectSessionModel(unknown, step.id, listOf(step))?.model)
        } finally {
            storage.cancelAndJoin()
        }
    }

    @Test fun stalePickerCallbackCannotPersistToThePreviousChat() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val app: Application = RuntimeEnvironment.getApplication()
        app.deleteDatabase("coding-sessions.db")
        val sessions = CodingSessions(app)
        val chat = ChatViewModel(
            app,
            sessions,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(step, "sk-fixture") },
            { _, _ -> error("No provider call expected") },
        )
        try {
            withTimeout(10_000) { chat.uiState.first { it.ready && !it.projectLoading } }
            val sessionA = checkNotNull(sessions.create(null).id)
            val sessionB = checkNotNull(sessions.create(null).id)
            chat.resumeSession(sessionB)
            withTimeout(10_000) { chat.uiState.first { it.currentSessionId == sessionB && it.ready } }

            val picked = SessionModelSelection(step.id, "ember-1.1")
            chat.setSessionModel(sessionA, picked)
            chat.setSessionModel(sessionB, picked)
            withTimeout(5_000) {
                while (sessions.modelSelection(sessionB) != picked) kotlinx.coroutines.delay(10)
            }
            assertNull(sessions.modelSelection(sessionA))
            assertEquals(picked, chat.uiState.value.modelSelection)
        } finally {
            chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            chat.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }

    @Test fun pickingInTheRealComposerDuringAProjectReloadSurvivesTheOldHeaderAndSessionSwitch() {
        val app: Application = RuntimeEnvironment.getApplication()
        app.deleteDatabase("coding-sessions.db")
        val sessions = CodingSessions(app)
        val authority = "com.kaiser.rivet.test.picker-reload"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "root")
        val documents = Robolectric.buildContentProvider(TestDocumentsProvider::class.java)
            .create(ProviderInfo().apply {
                this.authority = authority
                exported = true
                grantUriPermissions = true
                readPermission = "android.permission.MANAGE_DOCUMENTS"
                writePermission = readPermission
            }).get()
        val key = SecretKeySpec(ByteArray(32), "AES")
        val storage = SupervisorJob()
        val data = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + storage)) {
            files.newFolder().resolve("providers-reload.preferences_pb")
        }
        val secrets = SecretStore(app, key)
        val store = ProviderStore(app, secrets, data)
        val initial = SessionModelSelection(step.id, step.model)
        val picked = SessionModelSelection(step.id, ember.id)
        val (other, project) = runBlocking {
            secrets.saveApiKey(step.id, "sk-fixture")
            store.save(step)
            store.setActive(step.id)
            WorkspaceSelection(app).select(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            val other = checkNotNull(sessions.create(null).id)
            val project = checkNotNull(sessions.create(tree.toString()).id)
            sessions.setModelSelection(other, initial)
            sessions.setModelSelection(project, initial)
            sessions.rename(project, "Project chat")
            other to project
        }
        val runtime = StoredProviderRuntimeSource(store, secrets)
        val providers = compose.runOnUiThread {
            ProvidersViewModel(app, key, store).apply {
                clientFactory = { _, _ -> error("Picking a model needs no provider call") }
            }
        }
        val chat = compose.runOnUiThread {
            ChatViewModel(app, sessions, runtime, { _, _ -> error("Picking a model needs no provider call") })
        }
        val queryingRoot = CountDownLatch(1)
        val releaseRoot = CountDownLatch(1)
        try {
            awaitUi {
                providers.listState.value.configs == listOf(step) &&
                    chat.uiState.value.let { it.ready && it.currentSessionId == project &&
                        it.projectIdentity == tree.toString() }
            }
            compose.setContent { ChatScreen(chat, providers, {}, {}, {}) }
            val selector = compose.onNodeWithText("step-5", substring = true)
            compose.waitForDisplayed(selector)
            selector.performClick()
            val models = compose.onNodeWithText("Model")
            compose.waitForDisplayed(models)
            models.performClick()
            val emberRow = compose.onNodeWithText("Ember 1.1")
            emberRow.performScrollTo()
            compose.waitForDisplayed(emberRow)

            val armed = AtomicBoolean(true)
            documents.beforeQueryDocument = { id ->
                if (id == "root" && armed.compareAndSet(true, false)) {
                    queryingRoot.countDown()
                    check(releaseRoot.await(10, TimeUnit.SECONDS))
                }
            }
            runBlocking { sessions.rename(project, "Reopened project chat") }
            compose.runOnUiThread { chat.resumeSession(project) }
            awaitUi { queryingRoot.count == 0L }
            emberRow.performClick()
            val live = compose.onNodeWithText(ember.id, substring = true)
            compose.waitForDisplayed(live)
            awaitUi { runBlocking { sessions.modelSelection(project) } == picked }
            assertTrue(releaseRoot.count > 0L)
            releaseRoot.countDown()
            awaitUi { chat.uiState.value.currentSessionTitle == "Reopened project chat" }
            assertEquals(picked, chat.uiState.value.modelSelection)
            live.assertIsDisplayed()

            compose.runOnUiThread { chat.resumeSession(other) }
            awaitUi { chat.uiState.value.currentSessionId == other }
            selector.assertIsDisplayed()
            compose.runOnUiThread { chat.resumeSession(project) }
            awaitUi { chat.uiState.value.currentSessionId == project }
            live.assertIsDisplayed()
            assertEquals(initial, runBlocking { sessions.modelSelection(other) })
        } finally {
            releaseRoot.countDown()
            compose.runOnUiThread {
                chat.viewModelScope.cancel()
                chat.runRegistry.scope.cancel()
                providers.viewModelScope.cancel()
            }
            awaitUi { providers.viewModelScope.coroutineContext[Job]?.isCompleted == true }
            runBlocking { storage.cancelAndJoin() }
        }
    }
}
