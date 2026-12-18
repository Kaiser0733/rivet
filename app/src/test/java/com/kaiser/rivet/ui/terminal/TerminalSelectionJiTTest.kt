package com.kaiser.rivet.ui.terminal

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import com.kaiser.rivet.runtime.InteractiveTerminalSession
import com.kaiser.rivet.runtime.TerminalEngine
import com.kaiser.rivet.runtime.TerminalEngineFactory
import com.kaiser.rivet.runtime.TerminalLaunch
import com.kaiser.rivet.runtime.TerminalObserver
import com.kaiser.rivet.runtime.TerminalTreeWatcher
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TerminalSessionClient
import com.kaiser.rivet.ui.RivetTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], qualifiers = "w360dp-h720dp")
class TerminalSelectionJiTTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = RuntimeEnvironment.getApplication()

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
        private val observer: TerminalObserver,
        override val emulator: TerminalEmulator,
    ) : TerminalEngine {
        override val pid: Int = 4242
        override fun write(text: String) {}
        override fun resize(columns: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) {}
        override fun close() {}
    }

    @Test fun longPressSelectsTerminalOutputAndCopyWritesClipboard() {
        val emulator = TerminalEmulator(FakeOutput(), 80, 8, 8, 16, 100, FakeClient())
        val line = "https://github.com/login/device"
        val bytes = (line + "\r\n").toByteArray(Charsets.UTF_8)
        emulator.append(bytes, bytes.size)
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("old", "old"))
        compose.setContent {
            RivetTheme {
                val scope = rememberCoroutineScope()
                val session = remember {
                    InteractiveTerminalSession(
                        scope = scope,
                        launchFactory = { TerminalLaunch(managedId = "m", workspaceIdentity = "A", cwd = "") },
                        engineFactory = TerminalEngineFactory { _, observer -> FakeEngine(observer, emulator) },
                        treeWatcher = object : TerminalTreeWatcher {
                            override suspend fun watch(pid: Int, memoryCapBytes: Long?, terminate: suspend () -> Unit): String? = null
                        },
                        killGroup = {},
                        killDescendants = {},
                    )
                }
                TerminalPane(session, "Terminal: busy (1 of 4 slots)", onClose = {})
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(line, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        val node = compose.onAllNodesWithText(line, substring = true, useUnmergedTree = true)[0]
        node.performTouchInput { longClick(androidx.compose.ui.geometry.Offset(20f, height / 2f)) }
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Copy").fetchSemanticsNodes().isNotEmpty()
        }
        if (compose.onAllNodesWithText("Select all").fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithText("Select all").performClick()
            compose.waitForIdle()
        }
        compose.onNodeWithText("Copy").performClick()
        compose.waitForIdle()
        val copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertTrue("copy did not include the terminal URL: $copied", copied.contains(line))
        assertTrue(compose.onAllNodesWithText("Copy").fetchSemanticsNodes().isEmpty())
    }
}
