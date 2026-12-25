package com.kaiser.rivet.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kaiser.rivet.ui.RivetTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * Parent-red probe for dialog text-field focus. On parent 632b0ae9 a Compose modal Dialog's
 * text field reports `isWindowFocused = false`, so CoreTextField's selection toolbar and
 * handles are gated off in the dialog. The branch provides a focused WindowInfo for modal
 * dialogs so long-press Paste completes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
@LooperMode(LooperMode.Mode.PAUSED)
class PresetDialogFocusJiTTest {
    @get:Rule val compose = createComposeRule()

    @Composable
    private fun DialogField() {
        val apply: (@Composable () -> Unit) -> Unit = runCatching {
            Class.forName("com.kaiser.rivet.ui.chat.ComposeSelectionTextToolbarKt")
                .getDeclaredMethod("ProvideRivetTextToolbar", Function1::class.java, Int::class.javaPrimitiveType)
                .let { method ->
                    @Suppress("UNCHECKED_CAST")
                    { content: @Composable () -> Unit ->
                        method.invoke(null, content, 0)
                    }
                }
        }.getOrElse { { content -> content() } }
        Dialog(
            onDismissRequest = {},
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            apply {
                var value by remember { mutableStateOf("") }
                Column(Modifier.fillMaxWidth()) {
                    Text("Window focused: ${LocalWindowInfo.current.isWindowFocused}")
                    OutlinedTextField(value, { value = it }, label = { Text("Name") })
                }
            }
        }
    }

    @Test fun modalDialogTextFieldReportsWindowFocus() {
        compose.setContent { RivetTheme { DialogField() } }
        compose.waitForIdle()
        compose.onNodeWithText("Window focused: true").assertIsDisplayed()
    }
}
