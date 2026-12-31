package com.kaiser.rivet.ui.provider

import android.os.Looper
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.storage.ProviderStore
import com.kaiser.rivet.storage.SecretStore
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
import org.junit.Assert.assertTrue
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
class DefaultModelPickerJiTTest {
    @get:Rule val compose = createComposeRule()

    @get:Rule val files = TemporaryFolder()

    private val alpha = ProviderConfig(
        "a", ProviderType.OpenAiCompatible, "Alpha", "https://example.invalid/v1", "first",
        rememberedModels = mapOf(
            "first" to ModelInfo("first", "First model"),
            "second" to ModelInfo("second", "Second model"),
        ),
        chatModelIds = setOf("first"),
    )

    private fun awaitUi(ready: () -> Boolean) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        ready()
    }

    private fun withEditor(config: ProviderConfig = alpha, content: (ProvidersViewModel) -> Unit) {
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
                store.save(config)
                store.setActive(config.id)
            }
            val providers = compose.runOnUiThread { ProvidersViewModel(app, key, store) }
            providers.clientFactory = { _, _ -> error("Provider UIs must work from saved models here") }
            try {
                awaitUi {
                    providers.listState.value.run {
                        loadError != null || activeId == config.id && configs == listOf(config)
                    }
                }
                assertNull(providers.listState.value.loadError)
                content(providers)
            } finally {
                compose.runOnUiThread { providers.viewModelScope.cancel() }
                awaitUi { providers.viewModelScope.coroutineContext[Job]?.isCompleted == true }
            }
        } finally {
            runBlocking { storage.cancelAndJoin() }
        }
    }

    private fun openEditor(providers: ProvidersViewModel) {
        compose.runOnUiThread { providers.startEdit(alpha.id) }
        compose.setContent { ProviderEditor(providers) {} }
        showChatModels()
    }

    private fun showChatModels() {
        if (compose.onAllNodesWithText("Second model").fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithText("Chat models").performScrollTo().performClick()
        }
    }

    private fun row(label: String) = compose.onNode(isSelectable() and hasText(label))

    private fun tick(id: String) = compose.onNodeWithContentDescription("Show $id in chat")

    private fun defaultField(value: String) = compose.onNode(hasSetTextAction() and hasText(value))

    @Test fun rowTapSetsDefaultImmediatelyAndTickOnlyTogglesVisibility() = withEditor { providers ->
        openEditor(providers)
        row("First model").performScrollTo().assertIsSelected()
        row("Second model").performScrollTo().assertIsNotSelected()
        defaultField("first").assertExists()

        tick("second").performScrollTo().assertIsOff().performClick()
        compose.waitForIdle()
        tick("second").assertIsOn()
        defaultField("first").assertExists()
        row("First model").performScrollTo().assertIsSelected()

        row("Second model").performScrollTo().performClick()
        compose.waitForIdle()
        defaultField("second").assertExists()
        row("Second model").performScrollTo().assertIsSelected()
        row("First model").performScrollTo().assertIsNotSelected()

        tick("first").performScrollTo().assertIsOn().performClick()
        compose.waitForIdle()
        tick("first").assertIsOff()
        defaultField("second").assertExists()
        row("Second model").performScrollTo().assertIsSelected()
    }

    @Test fun untickingDefaultMovesToFirstTickedModelAndKeepsTheLast() =
        withEditor(alpha.copy(chatModelIds = setOf("first", "second"))) { providers ->
            openEditor(providers)
            tick("first").performScrollTo().assertIsOn()
            tick("second").performScrollTo().assertIsOn()
            row("First model").performScrollTo().assertIsSelected()

            tick("first").performScrollTo().performClick()
            compose.waitForIdle()
            defaultField("second").assertExists()
            row("Second model").performScrollTo().assertIsSelected()
            row("First model").performScrollTo().assertIsNotSelected()
            tick("first").performScrollTo().assertIsOff()
            tick("second").performScrollTo().assertIsOn()

            tick("second").performScrollTo().performClick()
            compose.waitForIdle()
            defaultField("second").assertExists()
            row("Second model").performScrollTo().assertIsSelected()
            tick("second").performScrollTo().assertIsOn()
        }

    @Test fun savePersistsNewDefaultAndCancelDiscardsIt() = withEditor { providers ->
        openEditor(providers)
        row("Second model").performScrollTo().performClick()
        compose.waitForIdle()
        defaultField("second").assertExists()

        compose.onNodeWithText("Save").performClick()
        awaitUi {
            providers.listState.value.configs.singleOrNull { it.id == alpha.id }?.model == "second" &&
                providers.editorState.value.config.id.isEmpty()
        }
        val saved = providers.listState.value.configs.first { it.id == alpha.id }
        assertEquals("second", saved.model)
        assertTrue(saved.chatModelIds.orEmpty().contains("second"))

        compose.runOnUiThread { providers.startEdit(alpha.id) }
        compose.waitForIdle()
        showChatModels()
        defaultField("second").assertExists()
        row("Second model").performScrollTo().assertIsSelected()

        row("First model").performScrollTo().performClick()
        compose.waitForIdle()
        defaultField("first").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertEquals("second", providers.listState.value.configs.first { it.id == alpha.id }.model)

        compose.runOnUiThread { providers.startEdit(alpha.id) }
        compose.waitForIdle()
        showChatModels()
        defaultField("second").assertExists()
        row("Second model").performScrollTo().assertIsSelected()
    }
}
