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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
@LooperMode(LooperMode.Mode.PAUSED)
class PresetDialogFocusJiTTest {
    @get:Rule val compose = createComposeRule()

    @Composable
    private fun DialogField(wrap: Boolean) {
        Dialog(
            onDismissRequest = {},
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            val content: @Composable () -> Unit = {
                var value by remember { mutableStateOf("") }
                Column(Modifier.fillMaxWidth()) {
                    Text("Window focused: ${LocalWindowInfo.current.isWindowFocused}")
                    OutlinedTextField(value, { value = it }, label = { Text("Name") })
                }
            }
            if (wrap) ProvideRivetTextToolbar(content) else content()
        }
    }

    @Test fun modalDialogTextFieldReportsWindowFocus() {
        compose.setContent { RivetTheme { DialogField(wrap = true) } }
        compose.waitForIdle()
        compose.onNodeWithText("Window focused: true").assertIsDisplayed()
    }
}
