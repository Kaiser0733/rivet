package com.kaiser.rivet.ui.provider

import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.withChatModel
import com.kaiser.rivet.storage.ProviderStore
import com.kaiser.rivet.storage.SecretStore
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.ui.chat.ModelSheet
import com.kaiser.rivet.ui.RivetThemeMode
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
@LooperMode(LooperMode.Mode.PAUSED)
class ChatModelVisibilityJiTTest {
    @get:Rule val compose = createComposeRule()

    @get:Rule val files = TemporaryFolder()

    private val alpha = ProviderConfig("a", ProviderType.OpenAiCompatible, "Alpha", "https://example.invalid/v1",
        "first", rememberedModels = mapOf("second" to ModelInfo("second", "Second model")))
    private val beta = alpha.copy(id = "b", name = "Beta", model = "third", rememberedModels = emptyMap())

    private fun awaitUi(ready: () -> Boolean) = compose.waitUntil(10_000) {
        // The Compose clock does not drain ViewModel continuations posted by DataStore.
        shadowOf(Looper.getMainLooper()).idle()
        ready()
    }

    private fun withProviders(configured: Boolean = true, other: ProviderConfig = beta,
                              content: (ProvidersViewModel) -> Unit) {
        val app = RuntimeEnvironment.getApplication()
        val key = SecretKeySpec(ByteArray(32), "AES")
        val storage = SupervisorJob()
        val directory = files.newFolder()
        val data = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + storage)) {
            directory.resolve("fixture.preferences_pb")
        }
        val store = ProviderStore(app, SecretStore(app, key), data)
        try {
            runBlocking {
                if (configured) {
                    store.save(alpha)
                    store.save(other)
                    store.setActive(alpha.id)
                }
            }
            val providers = compose.runOnUiThread { ProvidersViewModel(app, key, store) }
            providers.clientFactory = { _, _ -> error("Provider UIs must work from saved models here") }
            try {
                if (configured) {
                    awaitUi {
                        providers.listState.value.run {
                            loadError != null || activeId == alpha.id && configs == listOf(alpha, other)
                        }
                    }
                    assertNull(providers.listState.value.loadError)
                }
                content(providers)
            } finally {
                compose.runOnUiThread { providers.viewModelScope.cancel() }
                awaitUi { providers.viewModelScope.coroutineContext[Job]?.isCompleted == true }
            }
        } finally {
            runBlocking { storage.cancelAndJoin() }
        }
    }

    @Test fun pickerListsSavedModelsAcrossProvidersWithoutKeysOrCatalogAccess() {
        val app = RuntimeEnvironment.getApplication()
        val prior = alpha.copy(id = "previous-test", name = "Other fixture", model = "unrelated")
        val shared = ProviderStore(app)
        runBlocking { shared.save(prior) }
        try {
            withProviders { providers -> exerciseSavedPicker(providers) }
        } finally {
            runBlocking { shared.delete(prior.id) }
        }
    }

    private fun exerciseSavedPicker(providers: ProvidersViewModel) {
        var selected: SessionModelSelection? = null
        compose.setContent {
            ModelSheet(providers, alpha.id, alpha.model, { selected = it }, {}, {})
        }
        compose.onNodeWithText("Model").performClick()
        compose.onNodeWithText("Fetch models").assertDoesNotExist()
        compose.onNodeWithText("Other fixture").assertDoesNotExist()
        compose.onNodeWithText("Second model").assertIsDisplayed()
        compose.onNodeWithText("Beta").performScrollTo().performClick()
        compose.onNodeWithText("third").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(SessionModelSelection("b", "third"), selected) }
    }

    @Test fun tappingProviderHeadersOnlyTogglesSelectedModels() = withProviders { providers ->
        var selected: SessionModelSelection? = null
        var dismissed = 0
        compose.setContent {
            ModelSheet(providers, alpha.id, alpha.model, { selected = it }, { dismissed++ }, {})
        }
        compose.onNodeWithText("Model").performClick()
        compose.onNodeWithText("Second model").assertIsDisplayed()
        compose.onNodeWithText("third").assertDoesNotExist()
        compose.onNodeWithText("Alpha").performClick()
        compose.onNodeWithText("Second model").assertDoesNotExist()
        compose.onNodeWithText("Beta").performScrollTo().performClick()
        compose.onNodeWithText("third").assertIsDisplayed()
        compose.onNodeWithText("Beta").performScrollTo().performClick()
        compose.onNodeWithText("third").assertDoesNotExist()
        compose.runOnIdle {
            assertNull(selected)
            assertEquals(alpha.id, providers.listState.value.activeId)
            assertEquals(0, dismissed)
        }
        compose.onNodeWithText("Beta").performScrollTo().performClick()
        compose.onNodeWithText("third").performClick()
        compose.runOnIdle {
            assertEquals(SessionModelSelection(beta.id, "third"), selected)
            assertEquals(1, dismissed)
        }
    }

    @Test fun searchCanRevealSelectedMatchesButDoesNotOpenTheProviderLater() {
        val known = (1..4).associate { "extra-$it" to ModelInfo("extra-$it", "Extra $it") }
        val other = beta.copy(rememberedModels = known + ("private" to ModelInfo("private", "Private model")),
            chatModelIds = known.keys)
        withProviders(other = other) { providers ->
            var selected: SessionModelSelection? = null
            compose.setContent { ModelSheet(providers, alpha.id, alpha.model, { selected = it }, {}, {}) }
            compose.onNodeWithText("Model").performClick()
            compose.onNodeWithText("third").assertDoesNotExist()
            val search = compose.onNode(hasSetTextAction())
            search.performTextInput("third")
            compose.onNode(hasText("third") and !hasSetTextAction()).assertIsDisplayed()
            search.performTextClearance()
            compose.onNodeWithText("third").assertDoesNotExist()
            search.performTextInput("private")
            compose.onNodeWithText("Private model").assertDoesNotExist()
            compose.runOnIdle {
                assertNull(selected)
                assertEquals(alpha.id, providers.listState.value.activeId)
            }
        }
    }

    @Test fun modelEditorHasAClosedConnectionAndOffersSavedExtrasOffline() = withProviders { providers ->
        compose.runOnUiThread { providers.startEdit(alpha.id) }
        compose.setContent { ProviderEditor(providers) {} }
        compose.onNodeWithText("Check connection").assertDoesNotExist()
        compose.onNodeWithText("Connection").assertIsDisplayed().performClick()
        compose.onNodeWithText("Check connection").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Connection").performScrollTo().performClick()
        compose.onNodeWithText("Chat models").performScrollTo().performClick()
        compose.onNodeWithText("Second model").performScrollTo().assertIsDisplayed()
    }

    @Test fun hidingAnExtraChangesThePickerButKeepsTheOldChatBinding() = withProviders { providers ->
        val editing = mutableStateOf(true)
        compose.runOnUiThread {
            providers.startEdit(alpha.id)
            providers.setContextWindowInput("65536")
        }
        compose.setContent {
            if (editing.value) ProviderEditor(providers) { editing.value = false }
            else ModelSheet(providers, alpha.id, alpha.model, {}, {}, {})
        }
        compose.onNodeWithText("Chat models").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Show second in chat").performScrollTo().performClick()
        compose.onNodeWithText("Save").performClick()
        awaitUi {
            !editing.value && providers.listState.value.configs.singleOrNull { it.id == alpha.id }
                ?.chatModelIds?.contains("second") == false
        }
        compose.onNodeWithText("Model").performClick()
        compose.onNodeWithText("first").assertIsDisplayed()
        compose.onNodeWithText("Second model").assertDoesNotExist()
        val stored = providers.listState.value.configs.first { it.id == alpha.id }
        assertEquals("second", stored.withChatModel("second")?.model)
    }

    @Test fun emptyProvidersOffersAnExplicitConnectAction() = withProviders(configured = false) { providers ->
        var requested: ProviderType? = null
        compose.setContent {
            SettingsScreen(
                viewModel = providers, versionName = "test", onClose = {}, onEditProvider = {},
                onNewProvider = { requested = it },
                themeMode = RivetThemeMode.System, themeSaving = false, onThemeChange = {},
                appearanceError = null, autonomyMode = AutonomyMode.Ask, autonomySaving = false,
                autonomyError = null, onAutonomyChange = {},
            )
        }
        compose.onNodeWithText("Account & providers").performClick()
        compose.onNodeWithText("OpenRouter").assertDoesNotExist()
        compose.onNodeWithText("Connect a provider").assertIsDisplayed().performClick()
        compose.onNodeWithText("OpenRouter").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(ProviderType.OpenRouter, requested) }
    }

    @Test fun providerActionsAndAddOptionsStartHidden() = withProviders { providers ->
        val visible = mutableStateOf(true)
        compose.setContent {
            if (visible.value) SettingsScreen(
                viewModel = providers, versionName = "test", onClose = {}, onEditProvider = {}, onNewProvider = {},
                themeMode = RivetThemeMode.System, themeSaving = false, onThemeChange = {},
                appearanceError = null, autonomyMode = AutonomyMode.Ask, autonomySaving = false,
                autonomyError = null, onAutonomyChange = {},
            )
        }
        compose.onNodeWithText("Account & providers").performClick()
        compose.onNodeWithText("Remove provider").assertDoesNotExist()
        compose.onNodeWithText("Beta").assertDoesNotExist()
        compose.onNodeWithText("OpenRouter").assertDoesNotExist()
        compose.onNodeWithText("Other providers").performClick()
        compose.onNodeWithText("Beta").assertIsDisplayed()
        compose.onNodeWithText("Alpha").performClick()
        compose.onNodeWithText("Remove provider").assertIsDisplayed()
        compose.onNodeWithText("Add a provider").performScrollTo().performClick()
        compose.onNodeWithText("OpenRouter").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { visible.value = false }
    }
}
