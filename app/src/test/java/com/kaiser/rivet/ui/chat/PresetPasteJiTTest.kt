package com.kaiser.rivet.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextRange
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.PromptPresetStore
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
class PresetPasteJiTTest {
    @get:Rule val compose = createComposeRule()
    private val app = RuntimeEnvironment.getApplication()
    private val store = CodingSessions(app)
    private val library = PromptPresetStore(app)
    private val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private fun waitForText(label: String) = compose.waitUntil(15_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForEnabledChip() = compose.waitUntil(15_000) {
        shadowOf(Looper.getMainLooper()).idle()
        runCatching { compose.onNodeWithContentDescription("System prompt preset").assertIsEnabled() }.isSuccess
    }

    private fun settle() {
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun pasteFromMenuInto(label: String) {
        val field = compose.onNode(hasSetTextAction() and hasText(label))
        field.performSemanticsAction(SemanticsActions.OnLongClick)
        settle()
        field.assertIsFocused()
        assertTrue("clipboard must hold text", clipboard.hasPrimaryClip())
        compose.onNodeWithTag("dialog-selection-menu").assertIsDisplayed()
        compose.onNode(hasText("Paste") and hasClickAction()).assertIsDisplayed().performClick()
        settle()
    }

    @Test fun longPressPasteFillsNameAndPromptAndEnablesSave() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val id = runBlocking { checkNotNull(store.create(null).id) }
        val chat = ChatViewModel(app, store, ProviderRuntimeSource { ProviderRuntimeResult.Failure("Offline") },
            { _, _ -> error("Preset editor must not send a request") })
        var mounted = false
        val visible = mutableStateOf(true)
        val name = "Pasted " + id.take(6)
        val prompt = "Use the pasted instructions."
        try {
            clipboard.setPrimaryClip(ClipData.newPlainText("preset", name))
            runBlocking { withTimeout(15_000) { chat.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id } } }
            compose.setContent {
                if (visible.value) RivetTheme { PromptPresetControls(chat, id, busy = false) }
            }
            mounted = true
            waitForText("Default")
            waitForEnabledChip()
            compose.onNodeWithContentDescription("System prompt preset").assertIsEnabled().performClick()
            waitForText("Manage presets")
            compose.onNodeWithText("Manage presets").assertIsDisplayed().performClick()
            waitForText("Add a preset")
            compose.onNodeWithText("Add a preset").performClick()
            compose.onNode(hasSetTextAction() and hasText("Name")).assertIsDisplayed()
            compose.onNodeWithText("Save").assertIsNotEnabled()

            pasteFromMenuInto("Name")
            val nameField = compose.onNode(hasSetTextAction() and hasText(name))
            nameField.assertExists()
            assertEquals(TextRange(name.length, name.length),
                nameField.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
            compose.onNodeWithText("Save").assertIsNotEnabled()

            clipboard.setPrimaryClip(ClipData.newPlainText("preset", prompt))
            pasteFromMenuInto("Prompt")
            val promptField = compose.onNode(hasSetTextAction() and hasText(prompt))
            promptField.assertExists()
            assertEquals(TextRange(prompt.length, prompt.length),
                promptField.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
            compose.onNodeWithText("Save").assertIsEnabled().performClick()
            waitForText("Done")
            compose.waitForIdle()
            val saved = runBlocking {
                withTimeout(15_000) {
                    library.custom.first { entries -> entries.any { it.name == name && it.prefix == prompt } }
                }.single { it.name == name }
            }
            org.junit.Assert.assertEquals(prompt, saved.prefix)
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
}
