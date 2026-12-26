package com.kaiser.rivet.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.storage.ProviderStore
import com.kaiser.rivet.storage.SecretStore
import com.kaiser.rivet.ui.RivetTheme
import com.kaiser.rivet.ui.provider.ProvidersViewModel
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
class DialogClipboardJiTTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val files = TemporaryFolder()
    private val app = RuntimeEnvironment.getApplication()
    private val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private val alpha = ProviderConfig("a", ProviderType.OpenAiCompatible, "Alpha", "https://example.invalid/v1",
        "first", rememberedModels = (1..5).associate { "m$it" to ModelInfo("m$it", "Model $it") })

    private fun settle() {
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun clipText(): String? =
        clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()

    private fun editable(): String =
        compose.onNode(hasSetTextAction()).fetchSemanticsNode()
            .config[SemanticsProperties.EditableText].text

    private fun selection(): TextRange =
        compose.onNode(hasSetTextAction()).fetchSemanticsNode()
            .config[SemanticsProperties.TextSelectionRange]

    private fun clickMenu(label: String) {
        compose.onNodeWithTag("dialog-selection-menu").assertIsDisplayed()
        compose.onNode(hasText(label) and hasClickAction()).assertIsDisplayed().performClick()
        settle()
    }

    private fun select(start: Int, end: Int) {
        compose.onNode(hasSetTextAction())
            .performSemanticsAction(SemanticsActions.SetSelection) { action -> action(start, end, false) }
        settle()
    }

    @Composable
    private fun DialogField(initial: String) {
        Dialog(
            onDismissRequest = {},
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            ProvideRivetTextToolbar {
                var value by remember { mutableStateOf(initial) }
                Column(Modifier.fillMaxSize().padding(16.dp)) {
                    OutlinedTextField(value, { value = it }, label = { Text("Field") },
                        modifier = Modifier.fillMaxWidth())
                    Text("Value: $value")
                }
            }
        }
    }

    @Test fun longPressPasteAndKeyboardPasteInsertAtCursorInDialog() {
        clipboard.setPrimaryClip(ClipData.newPlainText("field", "first"))
        compose.setContent { RivetTheme { DialogField("") } }
        settle()
        compose.onNode(hasSetTextAction()).performSemanticsAction(SemanticsActions.OnLongClick)
        settle()
        clickMenu("Paste")
        assertEquals("first", editable())
        assertEquals(TextRange(5, 5), selection())

        clipboard.setPrimaryClip(ClipData.newPlainText("field", " second"))
        compose.onNode(hasSetTextAction()).performSemanticsAction(SemanticsActions.PasteText)
        settle()
        assertEquals("first second", editable())
        assertEquals(TextRange(12, 12), selection())
    }

    @Test fun htmlOnlyClipboardItemPastesPlainTextInDialog() {
        clipboard.setPrimaryClip(ClipData.newHtmlText("html", null, "<b>bold pasted</b>"))
        compose.setContent { RivetTheme { DialogField("") } }
        settle()
        compose.onNode(hasSetTextAction()).performSemanticsAction(SemanticsActions.OnLongClick)
        settle()
        clickMenu("Paste")
        assertEquals("bold pasted", editable())
        assertEquals(TextRange(11, 11), selection())
    }

    @Test fun copySelectAllAndCutWorkFromDialogMenu() {
        clipboard.setPrimaryClip(ClipData.newPlainText("other", "unused"))
        compose.setContent { RivetTheme { DialogField("hello world") } }
        settle()
        select(0, 5)
        clickMenu("Copy")
        assertEquals("hello", clipText())
        assertEquals("hello world", editable())

        select(0, 1)
        clickMenu("Select all")
        assertEquals(TextRange(0, 11), selection())
        clickMenu("Cut")
        assertEquals("", editable())
        assertEquals("hello world", clipText())
    }

    private fun awaitUi(ready: () -> Boolean) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        ready()
    }

    private fun withProviders(content: (ProvidersViewModel) -> Unit) {
        val key = SecretKeySpec(ByteArray(32), "AES")
        val storage = SupervisorJob()
        val directory = files.newFolder()
        val data = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + storage)) {
            directory.resolve("fixture.preferences_pb")
        }
        val store = ProviderStore(app, SecretStore(app, key), data)
        try {
            runBlocking {
                store.save(alpha)
                store.setActive(alpha.id)
            }
            val providers = compose.runOnUiThread { ProvidersViewModel(app, key, store) }
            providers.clientFactory = { _, _ -> error("Provider UIs must work from saved models here") }
            try {
                awaitUi {
                    providers.listState.value.run {
                        loadError != null || activeId == alpha.id && configs == listOf(alpha)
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

    @Test fun modelSearchDialogLongPressPasteInsertsText() = withProviders { providers ->
        val text = "pasted model query"
        clipboard.setPrimaryClip(ClipData.newPlainText("search", text))
        compose.setContent { RivetTheme { ModelSheet(providers, alpha.id, alpha.model, {}, {}, {}) } }
        settle()
        compose.onNodeWithText("Model").performClick()
        settle()
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnLongClick)
        settle()
        clickMenu("Paste")
        assertEquals(text, editable())
        assertEquals(TextRange(text.length, text.length), selection())
    }
}
