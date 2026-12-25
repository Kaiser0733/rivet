package com.kaiser.rivet.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.PromptPresetStore
import com.kaiser.rivet.ui.RivetTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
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

    private fun pasteInto(label: String) {
        val field = compose.onNode(hasSetTextAction() and hasText(label))
        field.performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        field.assertIsFocused()
        compose.waitForIdle()
        val tags = compose.onAllNodes(SemanticsMatcher("menuTag") { node ->
            (node.config.getOrNull(SemanticsProperties.TestTag) ?: "").startsWith("selection-menu-")
        }).fetchSemanticsNodes().mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
        assertTrue("no showMenu call", tags.any { it.contains(":show=true") })
        val caller = tags.joinToString("\n")
        assertTrue("hidden by menu overlay", !caller.contains("SelectionMenu"))
        assertTrue("hidden by action click", !caller.contains("runAction"))
        assertTrue("hidden by SelectionToolbarAndHandles", !caller.contains("SelectionToolbarAndHandles"))
        assertTrue("hidden by touch drag/start", !caller.contains("touchSelectionObserver"))
        assertTrue("hidden by deselect", !caller.contains("deselect"))
        assertTrue("hidden by focus/selection end", !caller.contains("exitSelectionMode"))
        assertTrue("hidden by CoreTextField", !caller.contains("CoreTextFieldKt"))
        assertTrue("hidden by dispose", !caller.contains("ProvideRivetTextToolbar"))
        assertTrue("hide still called", tags.none { it.contains(":hide=true") })
        assertTrue("menu not open", tags.any { it.startsWith("selection-menu-open") })
        compose.waitUntil(15_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText("Paste").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Paste").performClick()
        compose.waitForIdle()
    }

    @Test fun longPressPasteFillsNameAndPromptAndEnablesSave() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val id = runBlocking { checkNotNull(store.create(null).id) }
        val chat = ChatViewModel(app, store, ProviderRuntimeSource { ProviderRuntimeResult.Failure("Offline") },
            { _, _ -> error("Preset editor must not send a request") })
        val name = "Pasted " + id.take(6)
        val prompt = "Use the pasted instructions."
        try {
            clipboard.setPrimaryClip(ClipData.newPlainText("preset", name))
            runBlocking { withTimeout(15_000) { chat.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id } } }
            compose.setContent { RivetTheme { PromptPresetControls(chat, id, busy = false) } }
            waitForText("Default")
            compose.onNodeWithContentDescription("System prompt preset").assertIsEnabled().performClick()
            waitForText("Manage presets")
            compose.onNodeWithText("Manage presets").assertIsDisplayed().performClick()
            waitForText("Add a preset")
            compose.onNodeWithText("Add a preset").performClick()
            compose.onNode(hasSetTextAction() and hasText("Name")).assertIsDisplayed()
            compose.onNodeWithText("Save").assertIsNotEnabled()
            compose.onNodeWithText("PRESET-CLASS:ComposeSelectionTextToolbar").assertExists()
            compose.onNodeWithText("PRESET-CLIP:true").assertExists()
            compose.onNodeWithText("PRESET-FOCUS:true").assertExists()
            compose.onNodeWithText("EDITOR-CLASS:ComposeSelectionTextToolbar").assertExists()
            compose.onNodeWithText("EDITOR-FOCUS:true").assertExists()

            pasteInto("Name")
            compose.onNode(hasSetTextAction() and hasText(name)).assertExists()
            compose.onNodeWithText("Save").assertIsNotEnabled()

            clipboard.setPrimaryClip(ClipData.newPlainText("preset", prompt))
            pasteInto("Prompt")
            compose.onNode(hasSetTextAction() and hasText(prompt)).assertExists()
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
            runBlocking { library.custom.first().find { it.name == name }?.let { library.remove(it.id, it.revision()) } }
            chat.viewModelScope.cancel()
            chat.runRegistry.scope.cancel()
            Dispatchers.resetMain()
        }
    }
}
