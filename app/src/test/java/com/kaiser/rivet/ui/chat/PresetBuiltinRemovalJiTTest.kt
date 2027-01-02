package com.kaiser.rivet.ui.chat

import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.PromptComposition
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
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
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class PresetBuiltinRemovalJiTTest {
    @get:Rule val compose = createComposeRule()
    private val app = RuntimeEnvironment.getApplication()
    private val store = CodingSessions(app)
    private val library = PromptPresetStore(app)

    private fun withPicker(intro: (String) -> Unit = {}, test: (String) -> Unit) {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val id = runBlocking { checkNotNull(store.create(null).id) }
        val before = runBlocking { library.custom.first().associate { it.id to it.revision() } }
        val chat = ChatViewModel(app, store, ProviderRuntimeSource { ProviderRuntimeResult.Failure("Offline") },
            { _, _ -> error("Preset UI must not send a request") })
        var mounted = false
        val visible = mutableStateOf(true)
        try {
            runBlocking { withTimeout(15_000) { chat.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id } } }
            intro(id)
            compose.setContent {
                if (visible.value) RivetTheme { PromptPresetControls(chat, id, busy = false) }
            }
            mounted = true
            test(id)
        } finally {
            if (mounted) {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
                shadowOf(Looper.getMainLooper()).idle()
            }
            runBlocking {
                library.custom.first().filter { before[it.id] != it.revision() }.forEach {
                    library.remove(it.id, it.revision())
                }
            }
            runBlocking {
                chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
                chat.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            }
            Dispatchers.resetMain()
        }
    }

    private suspend fun installLegacyLocked(id: String, preset: PromptPreset) {
        store.withAlarmDatabase { db ->
            val put = "INSERT OR REPLACE INTO metadata(key,value) VALUES(?,?)"
            db.execSQL(put, arrayOf("prompt-preset/$id", preset.encode()))
            db.execSQL(put, arrayOf("prompt-preset-lock/$id", preset.revision()))
            db.execSQL("DELETE FROM metadata WHERE key=?", arrayOf("prompt-preset-open/$id"))
        }
    }

    private fun waitForText(label: String) = compose.waitUntil(15_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForEnabledChip() = compose.waitUntil(15_000) {
        shadowOf(Looper.getMainLooper()).idle()
        runCatching { compose.onNodeWithContentDescription("System prompt preset").assertIsEnabled() }.isSuccess
    }

    @Test fun presetsSheetHasDefaultAndManageOnlyWithoutBuiltIns() = withPicker {
        waitForText("Default")
        waitForEnabledChip()
        compose.onNodeWithContentDescription("System prompt preset").assertIsEnabled().performClick()
        waitForText("Manage presets")
        compose.onNodeWithText("Built-in").assertDoesNotExist()
        for (name in listOf("Standard", "PTC", "Minimal", "Creator")) {
            compose.onNodeWithText(name).assertDoesNotExist()
        }
        compose.onNode(hasText("Default") and hasText("Use this chat’s original instructions.")).assertIsDisplayed()
        compose.onNodeWithText("Manage presets").assertIsDisplayed()
        compose.onNodeWithText("Add a preset").assertDoesNotExist()
    }

    @Test fun customPresetStillShowsItsPromptSubtitleAndCanBePickedAndCleared() = withPicker(
        intro = { id ->
            runBlocking {
                library.save(PromptPreset("custom-$id", "Apricot custom", "Legacy description line",
                    "Use apricot examples.", ""), null)
            }
        },
    ) { id ->
        waitForEnabledChip()
        compose.onNodeWithContentDescription("System prompt preset").performClick()
        waitForText("Manage presets")
        compose.onNodeWithText("Built-in").assertDoesNotExist()
        compose.onNode(hasText("Default") and hasText("Use this chat’s original instructions.")).assertIsDisplayed()
        compose.waitUntil(15_000) {
            shadowOf(Looper.getMainLooper()).idle()
            runCatching {
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Apricot custom"))
            }.isSuccess
        }
        compose.onNodeWithText("Apricot custom").assertIsDisplayed()
        compose.onNodeWithText("Use apricot examples.").assertIsDisplayed()
        compose.onNodeWithText("Legacy description line").assertDoesNotExist()
        compose.onNodeWithText("Apricot custom").performClick()
        compose.waitUntil(15_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText("Manage presets").fetchSemanticsNodes().isEmpty()
        }
        assertEquals("Use apricot examples.", runBlocking { store.userPrompt(id).text })
        assertEquals("Apricot custom", runBlocking { store.promptPresetSession(id).preset?.name })
        compose.waitForIdle()
        waitForEnabledChip()
        // Default stays reachable and clears the selection.
        compose.onNodeWithContentDescription("System prompt preset").performClick()
        waitForText("Manage presets")
        compose.onNodeWithText("Default").performClick()
        compose.waitUntil(15_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText("Manage presets").fetchSemanticsNodes().isEmpty()
        }
        assertEquals(com.kaiser.rivet.storage.UserPromptChoice.Defaults, runBlocking { store.userPrompt(id) })
    }

    @Test fun legacyLockedBuiltinSnapshotFallsBackToDefaultLabelButKeepsStoredInstructions() = withPicker(
        intro = { id ->
            val legacy = PromptPreset("builtin-ptc", "PTC", "Batch related work and keep tool results short.",
                "Stored PTC instruction text.", "")
            runBlocking { installLegacyLocked(id, legacy) }
        },
    ) { id ->
        compose.waitUntil(15_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText("Default · Locked").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Default · Locked").assertIsDisplayed()
        compose.onNodeWithContentDescription("System prompt preset").assertDoesNotExist()
        val choice = runBlocking { store.userPrompt(id) }
        assertEquals(UserPromptMode.Custom, choice.mode)
        assertEquals("Stored PTC instruction text.", choice.text)
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "fixture-model")
        val composed = PromptComposition.build(config, false, emptyList<AgentToolDefinition>(), choice)
        assertTrue(composed.system.contains("Stored PTC instruction text."))
    }

    @Test fun legacyBuiltinSemanticsAndRemovalFromSelectableLibrary() = runBlocking<Unit> {
        val legacyChoices = mapOf(
            "builtin-standard" to PromptPreset("builtin-standard", "Standard", "Rivet’s usual guidance."),
            "builtin-minimal" to PromptPreset("builtin-minimal", "Minimal", "Keep required rules and omit optional guidance."),
            "builtin-ptc" to PromptPreset("builtin-ptc", "PTC", "Batch related work and keep tool results short.",
                "Stored PTC instructions.", ""),
            "builtin-creator" to PromptPreset("builtin-creator", "Creator", "Explore a design, make a small prototype, and refine it.",
                "Stored Creator instructions.", ""),
        )
        val guided = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "fixture-model")
        val lean = guided.copy(type = ProviderType.ChatGptPlan, baseUrl = "https://api.openai.com/v1",
            model = "gpt-6.2-astra", reasoning = ReasoningLevel.Max)
        for ((presetId, preset) in legacyChoices) {
            val id = checkNotNull(store.create(null).id)
            installLegacyLocked(id, preset)
            val choice = store.promptForAdmission(id).choice
            val reopened = CodingSessions(app)
            assertEquals(choice, reopened.userPrompt(id))
            assertTrue(reopened.promptPresetSession(id).locked)
            val system = PromptComposition.build(guided, false, emptyList(), choice).system
            when (presetId) {
                "builtin-standard" -> {
                    assertEquals(com.kaiser.rivet.storage.UserPromptMode.Defaults, choice.mode)
                    assertNotNull(choice.presetRevision)
                    assertTrue(system.contains("Help with the user's request."))
                    assertFalse(system.contains("Check the actual exit status."))
                    assertEquals(system, PromptComposition.build(lean, false, emptyList(), choice).system)
                }
                "builtin-minimal" -> {
                    assertEquals(com.kaiser.rivet.storage.UserPromptMode.Blank, choice.mode)
                    assertFalse(system.contains("Check the actual exit status."))
                }
                "builtin-ptc" -> {
                    assertEquals(com.kaiser.rivet.storage.UserPromptMode.Custom, choice.mode)
                    assertTrue(system.contains("Stored PTC instructions."))
                }
                "builtin-creator" -> {
                    assertEquals(com.kaiser.rivet.storage.UserPromptMode.Custom, choice.mode)
                    assertTrue(system.contains("Stored Creator instructions."))
                }
            }
            // Built-in snapshots are legacy data now, never new picker choices.
            assertTrue(runCatching { library.withCurrent(preset) { true } }.isFailure)
            val fresh = checkNotNull(store.create(null).id)
            assertFalse(store.selectPromptPreset(fresh, preset))
            assertNull(store.promptPresetSession(fresh).preset)
        }
    }
}
