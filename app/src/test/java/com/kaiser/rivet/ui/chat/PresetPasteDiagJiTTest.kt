package com.kaiser.rivet.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kaiser.rivet.ui.RivetTheme
import org.junit.Assert.assertTrue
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

    private fun probe(backdrop: Boolean, surface: Boolean, scroll: Boolean) {
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("preset", "Dialog paste"))
        compose.setContent {
            RivetTheme {
                Dialog(
                    onDismissRequest = {},
                    properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
                ) {
                    ProvideRivetTextToolbar {
                        val field: @Composable () -> Unit = {
                            var value by remember { mutableStateOf("") }
                            Column(
                                if (scroll) Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                                else Modifier.fillMaxWidth()
                            ) {
                                OutlinedTextField(value, { value = it }, label = { Text("Name") })
                            }
                        }
                        if (backdrop) {
                            Box(Modifier.fillMaxSize()) {
                                Box(Modifier.fillMaxSize().clickable(onClickLabel = "Back", onClick = {}))
                                if (surface) {
                                    Surface(Modifier.safeDrawingPadding().imePadding().padding(16.dp).widthIn(max = 420.dp)) {
                                        field()
                                    }
                                } else field()
                            }
                        } else if (surface) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Surface(Modifier.padding(16.dp).widthIn(max = 420.dp)) { field() }
                            }
                        } else field()
                    }
                }
            }
        }
        compose.waitForIdle()
        val field = compose.onNode(hasSetTextAction() and hasText("Name"))
        field.performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Paste").fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun plain() = probe(backdrop = false, surface = false, scroll = false)
    @Test fun backdropOnly() = probe(backdrop = true, surface = false, scroll = false)
    @Test fun surfaceOnly() = probe(backdrop = false, surface = true, scroll = false)
    @Test fun scrollOnly() = probe(backdrop = false, surface = false, scroll = true)
    @Test fun allWrappers() = probe(backdrop = true, surface = true, scroll = true)
}
