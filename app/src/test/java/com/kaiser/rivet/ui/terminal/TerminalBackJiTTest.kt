package com.kaiser.rivet.ui.terminal

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.kaiser.rivet.runtime.InteractiveTerminalSession
import com.kaiser.rivet.runtime.TerminalEngine
import com.kaiser.rivet.runtime.TerminalEngineFactory
import com.kaiser.rivet.runtime.TerminalLaunch
import com.kaiser.rivet.runtime.TerminalTreeWatcher
import com.kaiser.rivet.ui.RivetTheme
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TerminalSessionClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h720dp")
class TerminalBackJiTTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private class FakeOutput : TerminalOutput() {
        override fun write(data: ByteArray, offset: Int, count: Int) {}
        override fun titleChanged(oldTitle: String?, newTitle: String?) {}
        override fun onCopyTextToClipboard(text: String) {}
        override fun onPasteTextFromClipboard() {}
        override fun onBell() {}
        override fun onColorsChanged() {}
    }

    private class FakeClient : TerminalSessionClient {
        override fun onTextChanged(changedSession: com.termux.terminal.TerminalSession) {}
        override fun onTitleChanged(changedSession: com.termux.terminal.TerminalSession) {}
        override fun onSessionFinished(finishedSession: com.termux.terminal.TerminalSession) {}
        override fun onCopyTextToClipboard(session: com.termux.terminal.TerminalSession, text: String) {}
        override fun onPasteTextFromClipboard(session: com.termux.terminal.TerminalSession?) {}
        override fun onBell(session: com.termux.terminal.TerminalSession) {}
        override fun onColorsChanged(session: com.termux.terminal.TerminalSession) {}
        override fun onTerminalCursorStateChange(state: Boolean) {}
        override fun setTerminalShellPid(session: com.termux.terminal.TerminalSession, pid: Int) {}
        override fun getTerminalCursorStyle(): Int = TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK
        override fun logError(tag: String, message: String) {}
        override fun logWarn(tag: String, message: String) {}
        override fun logInfo(tag: String, message: String) {}
        override fun logDebug(tag: String, message: String) {}
        override fun logVerbose(tag: String, message: String) {}
        override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {}
        override fun logStackTrace(tag: String, e: Exception) {}
    }

    private class FakeEngine(
        override val emulator: TerminalEmulator,
        private val writes: MutableList<String>,
    ) : TerminalEngine {
        override val pid: Int = 4242
        override fun write(text: String) { writes += text }
        override fun resize(columns: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) {}
        override fun close() {}
    }

    private fun emulator(): TerminalEmulator {
        val emulator = TerminalEmulator(FakeOutput(), 80, 8, 8, 16, 100, FakeClient())
        val bytes = "ready\r\n".toByteArray(Charsets.UTF_8)
        emulator.append(bytes, bytes.size)
        return emulator
    }

    private class Host {
        var closes = 0
    }

    private fun render(
        emulator: TerminalEmulator,
        writes: MutableList<String>,
    ): Host {
        val host = Host()
        compose.setContent {
            RivetTheme {
                var open by remember { mutableStateOf(true) }
                val scope = rememberCoroutineScope()
                val session = remember {
                    InteractiveTerminalSession(
                        scope = scope,
                        launchFactory = { TerminalLaunch(managedId = "m", workspaceIdentity = "A", cwd = "") },
                        engineFactory = TerminalEngineFactory { _, _ -> FakeEngine(emulator, writes) },
                        treeWatcher = object : TerminalTreeWatcher {
                            override suspend fun watch(pid: Int, memoryCapBytes: Long?, terminate: suspend () -> Unit): String? = null
                        },
                        killGroup = {},
                        killDescendants = {},
                    )
                }
                if (open) {
                    TerminalPane(
                        session,
                        "Terminal: busy (1 of 4 slots)",
                        onClose = {
                            host.closes++
                            open = false
                        },
                    )
                } else {
                    Text("Chat home")
                }
            }
        }
        return host
    }

    private fun waitForText(text: String) = compose.waitUntil(5_000) {
        compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForFocus() = compose.waitUntil(5_000) {
        compose.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun focusedTerminalSystemBackReturnsToChat() {
        val writes = mutableListOf<String>()
        val host = render(emulator(), writes)
        waitForText("ready")
        waitForFocus()
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.Escape) }
        compose.waitForIdle()
        assertTrue("hardware Escape must still reach the shell: $writes", writes.contains("\u001b"))
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.Back) }
        compose.waitForIdle()
        waitForText("Chat home")
        assertEquals(1, host.closes)
        assertEquals(listOf("\u001b"), writes)
    }

    @Test fun systemBackDispatcherReturnsToChat() {
        val writes = mutableListOf<String>()
        val host = render(emulator(), writes)
        waitForText("ready")
        waitForFocus()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        waitForText("Chat home")
        assertEquals(1, host.closes)
    }
}
