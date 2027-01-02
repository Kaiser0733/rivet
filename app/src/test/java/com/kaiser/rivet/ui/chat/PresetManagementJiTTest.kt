package com.kaiser.rivet.ui.chat

import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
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
class PresetManagementJiTTest {
    @get:Rule val compose = createComposeRule()
    private val app = RuntimeEnvironment.getApplication()
    private val store = CodingSessions(app)
    private val library = PromptPresetStore(app)

    private fun withPicker(legacy: Boolean = false, test: (String) -> Unit) {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val id = runBlocking {
            val id = checkNotNull(store.load().id)
            if (legacy) store.save(listOf(AgentMessage.user("Earlier turn")), false, id)
            id
        }
        val before = runBlocking { library.custom.first().associate { it.id to it.revision() } }
        val chat = ChatViewModel(app, store, ProviderRuntimeSource { ProviderRuntimeResult.Failure("Offline") },
            { _, _ -> error("Preset management must not send a request") })
        var mounted = false
        val visible = mutableStateOf(true)
        try {
            runBlocking { withTimeout(15_000) { chat.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id } } }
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

    private fun waitForText(label: String) = compose.waitUntil(15_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun oldChatShowsLockedDefaultAndNoPicker() = withPicker(legacy = true) {
        waitForText("Default · Locked")
        compose.onNodeWithContentDescription("System prompt preset").assertDoesNotExist()
        compose.onNodeWithText("Default · Locked").assertIsDisplayed()
    }

    @Test fun manageFromChipCreatesAndEditsWithoutSendingOrAutoSelecting() = withPicker { id ->
        val name = "Apricot " + id.take(6)
        val prompt = "Use apricots."
        fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))
        fun item(label: String) = compose.onNodeWithText(label)
        compose.waitUntil(15_000) {
            shadowOf(Looper.getMainLooper()).idle()
            runCatching { compose.onNodeWithContentDescription("System prompt preset").assertIsDisplayed().assertIsEnabled() }.isSuccess
        }
        compose.onNodeWithContentDescription("System prompt preset").performClick()
        waitForText("Manage presets")
        item("Built-in").assertDoesNotExist()
        item("Manage presets").assertIsDisplayed().performClick()
        item("Add a preset").performClick()
        item("Description (optional)").assertDoesNotExist()
        item("Closing instructions (optional)").assertDoesNotExist()
        item("Cancel").performClick()
        item("Add a preset").performClick()
        field("Name").performTextInput(name)
        field("Prompt").performTextInput(prompt)
        item("Save").performClick()
        // The name alone also matches the editor while the save is in flight.
        val edit = hasText("Edit") and hasAnySibling(hasText(name))
        compose.waitUntil(15_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodes(edit).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodes(edit)[0].performClick()
        field("Prompt").performTextReplacement("Use cherries.")
        item("Save").performClick()
        waitForText("Done")
        runBlocking { withTimeout(15_000) { library.custom.first { entries -> entries.any { it.name == name && it.prefix == "Use cherries." } } } }
        compose.waitForIdle()
        waitForText(name)
        item("Done").performClick()
        assertEquals(null, runBlocking { store.promptPresetSession(id).preset })
        compose.waitUntil(15_000) {
            shadowOf(Looper.getMainLooper()).idle()
            runCatching {
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(name))
            }.isSuccess
        }
        item(name).performScrollTo().performClick()
        compose.waitUntil(15_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText("Manage presets").fetchSemanticsNodes().isEmpty()
        }
        assertEquals("Use cherries.", runBlocking { store.userPrompt(id).text })
        assertTrue(runBlocking { store.load(id).messages.isEmpty() })
    }
}
