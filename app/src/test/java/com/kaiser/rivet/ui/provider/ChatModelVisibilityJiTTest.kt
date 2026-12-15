package com.kaiser.rivet.ui.provider

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.withChatModel
import com.kaiser.rivet.storage.ProviderStore
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.ui.chat.ModelSheet
import com.kaiser.rivet.ui.RivetThemeMode
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
class ChatModelVisibilityJiTTest {
    @get:Rule val compose = createComposeRule()

    @Before fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun tearDown() = Dispatchers.resetMain()

    private val alpha = ProviderConfig("a", ProviderType.OpenAiCompatible, "Alpha", "https://example.invalid/v1",
        "first", rememberedModels = mapOf("second" to ModelInfo("second", "Second model")))
    private val beta = alpha.copy(id = "b", name = "Beta", model = "third", rememberedModels = emptyMap())

    private fun withProviders(configured: Boolean = true, content: (ProvidersViewModel) -> Unit) {
        val app = RuntimeEnvironment.getApplication()
        val store = ProviderStore(app)
        runBlocking {
            if (configured) {
                store.save(alpha)
                store.save(beta)
                store.setActive(alpha.id)
            } else {
                // Robolectric can reuse this app's DataStore between test methods.
                store.configSnapshot().forEach { store.delete(it.id) }
                store.setActive(null)
            }
        }
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        try {
            if (configured) compose.waitUntil(10_000) {
                providers.listState.value.run { activeId == alpha.id && configs.size == 2 }
            }
            content(providers)
        } finally {
            runBlocking { withTimeout(10_000) { providers.viewModelScope.coroutineContext[Job]?.cancelAndJoin() } }
        }
    }

    @Test fun pickerListsSavedModelsAcrossProvidersWithoutKeysOrCatalogAccess() = withProviders { providers ->
        var selected: SessionModelSelection? = null
        compose.setContent {
            ModelSheet(providers, alpha.id, alpha.model, { selected = it }, {}, {})
        }
        compose.onNodeWithText("Model").performClick()
        compose.onNodeWithText("Fetch models").assertDoesNotExist()
        compose.onNodeWithText("Second model").assertIsDisplayed()
        compose.onNodeWithText("third").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(SessionModelSelection("b", "third"), selected) }
    }

    @Test fun modelEditorHasAClosedConnectionAndOffersSavedExtrasOffline() = withProviders { providers ->
        providers.startEdit(alpha.id)
        compose.setContent { ProviderEditor(providers) {} }
        compose.onNodeWithText("Test connection").assertDoesNotExist()
        compose.onNodeWithText("Connection").assertIsDisplayed().performClick()
        compose.onNodeWithText("Test connection").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Connection").performScrollTo().performClick()
        compose.onNodeWithText("Chat models").performScrollTo().performClick()
        compose.onNodeWithText("Second model").performScrollTo().assertIsDisplayed()
    }

    @Test fun hidingAnExtraChangesThePickerButKeepsTheOldChatBinding() = withProviders { providers ->
        val editing = mutableStateOf(true)
        providers.startEdit(alpha.id)
        providers.setContextWindowInput("65536")
        compose.setContent {
            if (editing.value) ProviderEditor(providers) { editing.value = false }
            else ModelSheet(providers, alpha.id, alpha.model, {}, {}, {})
        }
        compose.onNodeWithText("Chat models").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Show second in chat").performScrollTo().performClick()
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(10_000) { !editing.value && providers.listState.value.configs.first() != alpha }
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
