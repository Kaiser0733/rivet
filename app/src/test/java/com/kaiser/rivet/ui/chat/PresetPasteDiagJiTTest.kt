package com.kaiser.rivet.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.kaiser.rivet.ui.RivetTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
@LooperMode(LooperMode.Mode.PAUSED)
class PresetPasteDiagJiTTest {
    @get:Rule val compose = createComposeRule()
    private val app = RuntimeEnvironment.getApplication()

    @Test fun directToolbarMenuAppearsAndPastesWithoutDialog() {
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("preset", "Direct paste"))
        compose.setContent {
            RivetTheme {
                ProvideRivetTextToolbar {
                    var value by remember { mutableStateOf("") }
                    Column(Modifier.fillMaxWidth()) {
                        OutlinedTextField(value, { value = it }, label = { Text("Name") })
                    }
                }
            }
        }
        compose.waitForIdle()
        val field = compose.onNode(hasSetTextAction() and hasText("Name"))
        field.performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        field.assertIsFocused()
        compose.waitUntil(15_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText("Paste").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Paste").performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and hasText("Direct paste")).assertExists()
    }
}
