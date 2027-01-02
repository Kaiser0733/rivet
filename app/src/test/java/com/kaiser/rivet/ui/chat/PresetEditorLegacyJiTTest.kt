package com.kaiser.rivet.ui.chat

import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.PromptComposition
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.PromptPreset
import com.kaiser.rivet.storage.PromptPresetStore
import com.kaiser.rivet.storage.UserPromptMode
import com.kaiser.rivet.ui.RivetTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
@LooperMode(LooperMode.Mode.PAUSED)
class PresetEditorLegacyJiTTest {
    @get:Rule val compose = createComposeRule()
    private val app = RuntimeEnvironment.getApplication()
    private val store = CodingSessions(app)
    private val library = PromptPresetStore(app)

    private fun waitForText(label: String) = compose.waitUntil(15_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForEnabledChip() = compose.waitUntil(15_000) {
        shadowOf(Looper.getMainLooper()).idle()
        runCatching { compose.onNodeWithContentDescription("System prompt preset").assertIsEnabled() }.isSuccess
    }

    @Test fun legacyPresetEditorShowsOnlyNameAndPromptAndKeepsPromptText() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val id = runBlocking { checkNotNull(store.create(null).id) }
        val legacy = PromptPreset("custom-$id", "Legacy preset", "Legacy description line",
            "Keep this prompt text.", "Closing instructions that used to append.")
        val chat = ChatViewModel(app, store, ProviderRuntimeSource { ProviderRuntimeResult.Failure("Offline") },
            { _, _ -> error("Preset editor must not send a request") })
        var mounted = false
        val visible = mutableStateOf(true)
        try {
            runBlocking {
                library.save(legacy, null)
                withTimeout(15_000) { chat.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id } }
            }
            compose.setContent {
                if (visible.value) RivetTheme { PromptPresetControls(chat, id, busy = false) }
            }
            mounted = true
            waitForText("Default")
            waitForEnabledChip()
            compose.onNodeWithContentDescription("System prompt preset").assertIsEnabled().performClick()
            waitForText("Manage presets")
            compose.waitUntil(15_000) {
                shadowOf(Looper.getMainLooper()).idle()
                runCatching {
                    compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Legacy preset"))
                }.isSuccess
            }
            compose.onNodeWithText("Legacy preset").assertIsDisplayed()
            compose.onNodeWithText("Keep this prompt text.").assertIsDisplayed()
            compose.onNodeWithText("Legacy description line").assertDoesNotExist()
            compose.onNodeWithText("Manage presets").performClick()
            waitForText("Add a preset")
            val edit = hasText("Edit") and hasAnySibling(hasText("Legacy preset"))
            compose.waitUntil(15_000) {
                shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodes(edit).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onAllNodes(edit)[0].performClick()
            waitForText("Edit preset")
            compose.onNode(hasSetTextAction() and hasText("Name")).assertIsDisplayed()
            compose.onNode(hasSetTextAction() and hasText("Prompt")).assertIsDisplayed()
            compose.onNodeWithText("Description (optional)").assertDoesNotExist()
            compose.onNodeWithText("Closing instructions (optional)").assertDoesNotExist()
            compose.onNodeWithText("Save").assertIsEnabled().performClick()
            waitForText("Done")
            compose.waitForIdle()
            val saved = runBlocking {
                withTimeout(15_000) { library.custom.first { entries -> entries.single { it.id == legacy.id }.description.isEmpty() } }
                    .single { it.id == legacy.id }
            }
            assertEquals("Legacy preset", saved.name)
            assertEquals("Keep this prompt text.", saved.prefix)
            assertEquals("", saved.description)
            assertEquals("", saved.suffix)
            compose.onNodeWithText("Done").performClick()
            compose.runOnIdle {
                assertEquals("Keep this prompt text.", legacy.choice().text)
            }
        } finally {
            if (mounted) {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
                shadowOf(Looper.getMainLooper()).idle()
            }
            runBlocking { library.custom.first().find { it.id == legacy.id }?.let { library.remove(it.id, it.revision()) } }
            runBlocking {
                chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
                chat.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            }
            Dispatchers.resetMain()
        }
    }

    @Test fun newPresetDialogIsNameAndPromptOnlyAndSavesNoLegacyFields() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val id = runBlocking { checkNotNull(store.create(null).id) }
        val chat = ChatViewModel(app, store, ProviderRuntimeSource { ProviderRuntimeResult.Failure("Offline") },
            { _, _ -> error("Preset editor must not send a request") })
        val name = "Name $id"
        var mounted = false
        val visible = mutableStateOf(true)
        try {
            runBlocking { withTimeout(15_000) { chat.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id } } }
            compose.setContent {
                if (visible.value) RivetTheme { PromptPresetControls(chat, id, busy = false) }
            }
            mounted = true
            waitForText("Default")
            waitForEnabledChip()
            compose.onNodeWithContentDescription("System prompt preset").performClick()
            waitForText("Manage presets")
            compose.onNodeWithText("Manage presets").performClick()
            waitForText("Add a preset")
            compose.onNodeWithText("Add a preset").performClick()
            compose.onNodeWithText("Description (optional)").assertDoesNotExist()
            compose.onNodeWithText("Closing instructions (optional)").assertDoesNotExist()
            compose.onNode(hasSetTextAction() and hasText("Name")).performTextInput(name)
            compose.onNode(hasSetTextAction() and hasText("Prompt")).performTextInput("Use clean prompts.")
            compose.onNodeWithText("Save").performClick()
            waitForText("Done")
            compose.waitForIdle()
            val saved = runBlocking {
                withTimeout(15_000) { library.custom.first { entries -> entries.any { it.name == name && it.prefix == "Use clean prompts." } } }
                    .single { it.name == name }
            }
            assertEquals("Use clean prompts.", saved.prefix)
            assertEquals("", saved.description)
            assertEquals("", saved.suffix)
        } finally {
            if (mounted) {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
                shadowOf(Looper.getMainLooper()).idle()
            }
            runBlocking { library.custom.first().find { it.name == name }?.let { library.remove(it.id, it.revision()) } }
            runBlocking {
                chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
                chat.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            }
            Dispatchers.resetMain()
        }
    }

    @Test fun legacyClosingTextStopsReachingTheWireButPromptTextSurvives() = runBlocking<Unit> {
        val id = checkNotNull(store.create(null).id)
        val legacy = PromptPreset("custom-wire-$id", "Legacy wire", "Legacy description",
            "Keep this prompt text.", "Closing instructions that used to append.")
        assertTrue(store.selectPromptPreset(id, legacy))
        val choice = store.promptForAdmission(id).choice
        store.lockPromptPresetForRequest(id, choice)
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "fixture-model")
        val composed = PromptComposition.build(config, false, emptyList<AgentToolDefinition>(), choice)
        assertTrue("prompt text must survive", composed.system.contains("Keep this prompt text."))
        assertEquals(1, Regex(Regex.escape("Keep this prompt text.")).findAll(composed.system).count())
        assertFalse("closing text must not be appended", composed.system.contains("Closing instructions that used to append."))
        assertEquals(UserPromptMode.Custom, choice.mode)

        // A reopened locked session keeps matching its stored revision and drops the suffix.
        val reopened = CodingSessions(app)
        val reopenedChoice = reopened.userPrompt(id)
        assertEquals(choice, reopenedChoice)
        assertTrue(reopened.promptPresetSession(id).locked)
        assertFalse(PromptComposition.build(config, false, emptyList(), reopenedChoice).system
            .contains("Closing instructions that used to append."))

        // A legacy suffix-only preset must not crash and must not emit its closing text.
        val suffixOnly = PromptPreset("custom-suffix-$id", "Suffix only", "", "", "Closing only.")
        val suffixChoice = suffixOnly.choice()
        assertFalse(suffixChoice.text.contains("Closing only."))
        assertFalse(PromptComposition.build(config, false, emptyList(), suffixChoice).system.contains("Closing only."))
    }

    @Test fun legacyCustomPresetDecodesWithoutCrashingAndRevisionStillVerifies() = runBlocking<Unit> {
        val id = checkNotNull(store.create(null).id)
        val legacy = PromptPreset("custom-decode-$id", "Decode legacy", "Old description",
            "Prompt survives.", "End text.")
        val encoded = legacy.encode()
        val decoded = PromptPreset.decode(encoded)
        assertEquals(legacy.revision(), decoded.revision())
        assertEquals("Prompt survives.", decoded.prefix)
        assertTrue(store.selectPromptPreset(id, legacy))
        val choice = store.promptForAdmission(id).choice
        store.lockPromptPresetForRequest(id, choice)
        assertEquals(choice, CodingSessions(app).userPrompt(id))
        assertEquals("Prompt survives.", decoded.choice().text)
    }
}
