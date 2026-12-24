package com.kaiser.rivet.ui.terminal

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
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
        override val emulator: TerminalEmulator,
        private val writes: MutableList<String>,
    ) : TerminalEngine {
        override val pid: Int = 4242
        override fun write(text: String) { writes += text }
        override fun resize(columns: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) {}
        override fun close() {}
    }

    private fun newEmulator(): TerminalEmulator =
        TerminalEmulator(FakeOutput(), 80, 8, 8, 16, 100, FakeClient())

    private fun append(emulator: TerminalEmulator, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        emulator.append(bytes, bytes.size)
    }

    private fun clipboard(): ClipboardManager =
        app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private fun resetClipboard() {
        clipboard().setPrimaryClip(android.content.ClipData.newPlainText("old", "old"))
    }

    private fun waitForFocus() = compose.waitUntil(5_000) {
        compose.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty()
    }

    private fun renderTerminal(
        emulator: TerminalEmulator,
        writes: MutableList<String> = mutableListOf(),
        onClose: () -> Unit = {},
    ) {
        compose.setContent {
            RivetTheme {
                val scope = rememberCoroutineScope()
                val session = remember {
                    InteractiveTerminalSession(
                        scope = scope,
                        launchFactory = { TerminalLaunch(managedId = "m", workspaceIdentity = "A", cwd = "") },
                        engineFactory = TerminalEngineFactory { _, _ ->
                            FakeEngine(emulator, writes)
                        },
                        treeWatcher = object : TerminalTreeWatcher {
                            override suspend fun watch(pid: Int, memoryCapBytes: Long?, terminate: suspend () -> Unit): String? = null
                        },
                        killGroup = {},
                        killDescendants = {},
                    )
                }
                TerminalPane(session, "Terminal: busy (1 of 4 slots)", onClose = onClose)
            }
        }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForAction(label: String) = compose.waitUntil(5_000) {
        compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }

    private fun boundsOf(text: String): androidx.compose.ui.geometry.Rect =
        compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true)[0]
            .fetchSemanticsNode().boundsInRoot

    private fun holdAndDrag(points: List<Offset>) {
        compose.onRoot().performTouchInput {
            down(points.first())
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            for (index in 1 until points.size) {
                moveTo(points[index], delayMillis = 32)
            }
            up()
        }
    }

    private fun handleBounds(description: String): androidx.compose.ui.geometry.Rect =
        compose.onNode(hasContentDescription(description)).fetchSemanticsNode().boundsInRoot

    private fun dragHandle(description: String, to: Offset) {
        val from = handleBounds(description).center
        compose.onRoot().performTouchInput {
            down(from)
            advanceEventTime(60)
            moveTo(Offset((from.x + to.x) / 2f, (from.y + to.y) / 2f), delayMillis = 60)
            moveTo(to, delayMillis = 60)
            up()
        }
        compose.waitForIdle()
    }

    @Test fun longPressSelectsWordThenCopyWritesClipboard() {
        val emulator = newEmulator()
        val line = "B6-COPY-ME"
        append(emulator, line + "\r\n")
        resetClipboard()
        renderTerminal(emulator)
        waitForText(line)
        val bounds = boundsOf(line)
        holdAndDrag(listOf(Offset(bounds.left + 0.5f, bounds.center.y)))
        waitForAction("Copy")
        assertTrue(compose.onAllNodesWithText("Select all").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("Copy").performClick()
        compose.waitForIdle()
        assertEquals(line, clipboard().primaryClip?.getItemAt(0)?.text?.toString())
        assertTrue(compose.onAllNodesWithText("Copy").fetchSemanticsNodes().isEmpty())
    }

    @Test fun dragSelectionCopiesMultipleLinesPreservingLineBreaks() {
        val emulator = newEmulator()
        append(emulator, "first line\r\nB6-COPY-ME\r\nthird line\r\n")
        resetClipboard()
        renderTerminal(emulator)
        waitForText("first line")
        waitForText("third line")
        val first = boundsOf("first line")
        val third = boundsOf("third line")
        holdAndDrag(
            listOf(
                Offset(first.left + 0.5f, first.center.y),
                Offset(third.right - 1f, third.center.y),
            ),
        )
        waitForAction("Copy")
        compose.onNodeWithText("Copy").performClick()
        compose.waitForIdle()
        assertEquals(
            "first line\nB6-COPY-ME\nthird line",
            clipboard().primaryClip?.getItemAt(0)?.text?.toString(),
        )
    }

    @Test fun selectAllCopiesEveryScrollbackRow() {
        val emulator = newEmulator()
        val lines = (0 until 30).map { "line-$it" }
        append(emulator, lines.joinToString("\r\n") + "\r\n")
        resetClipboard()
        renderTerminal(emulator)
        waitForText("line-29")
        val last = boundsOf("line-29")
        holdAndDrag(listOf(Offset(last.left + 0.5f, last.center.y)))
        waitForAction("Select all")
        compose.onNodeWithText("Select all").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Copy").performClick()
        compose.waitForIdle()
        assertEquals(
            lines.joinToString("\n"),
            clipboard().primaryClip?.getItemAt(0)?.text?.toString(),
        )
    }

    @Test fun backClearsSelectionBeforeLeavingTerminal() {
        val emulator = newEmulator()
        append(emulator, "B6-COPY-ME\r\n")
        var closeCount = 0
        renderTerminal(emulator, onClose = { closeCount++ })
        waitForText("B6-COPY-ME")
        waitForFocus()
        val bounds = boundsOf("B6-COPY-ME")
        holdAndDrag(listOf(Offset(bounds.left + 0.5f, bounds.center.y)))
        waitForAction("Copy")
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.Back) }
        compose.waitForIdle()
        assertTrue("selection must clear on Back", compose.onAllNodesWithText("Copy").fetchSemanticsNodes().isEmpty())
        assertEquals("Back with a selection must not leave the terminal", 0, closeCount)
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.Back) }
        compose.waitForIdle()
        assertEquals("Back without a selection must leave the terminal", 1, closeCount)
    }

    @Test fun selectionShowsDraggableHandlesAndBothEndsChangeTheCopiedRange() {
        val emulator = newEmulator()
        append(emulator, "alpha beta\r\nSECOND-ROW\r\nthird line\r\n")
        resetClipboard()
        renderTerminal(emulator)
        waitForText("alpha beta")
        waitForText("SECOND-ROW")
        val first = boundsOf("alpha beta")
        holdAndDrag(listOf(Offset(first.left + 0.5f, first.center.y)))
        waitForAction("Copy")
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodes(hasContentDescription("Selection start handle")).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodes(hasContentDescription("Selection end handle")).fetchSemanticsNodes().size)

        val second = boundsOf("SECOND-ROW")
        dragHandle("Selection end handle", Offset(second.right - 1f, second.center.y))
        compose.onNodeWithText("Copy").performClick()
        compose.waitForIdle()
        assertEquals("alpha beta\nSECOND-ROW", clipboard().primaryClip?.getItemAt(0)?.text?.toString())
        assertTrue("handles must disappear after Copy",
            compose.onAllNodes(hasContentDescription("Selection end handle")).fetchSemanticsNodes().isEmpty())

        holdAndDrag(listOf(Offset(first.left + 0.5f, first.center.y)))
        waitForAction("Copy")
        dragHandle("Selection end handle", Offset(second.right - 1f, second.center.y))
        dragHandle("Selection start handle", Offset(second.left + 0.5f, second.center.y))
        compose.onNodeWithText("Copy").performClick()
        compose.waitForIdle()
        assertEquals("SECOND-ROW", clipboard().primaryClip?.getItemAt(0)?.text?.toString())
    }


    @Test fun handleTipsSitOnTheRenderedSelectionEdges() {
        val emulator = newEmulator()
        append(emulator, "alpha beta\r\nSECOND-ROW\r\nthird line\r\n")
        renderTerminal(emulator)
        waitForText("alpha beta")
        waitForText("SECOND-ROW")
        val first = boundsOf("alpha beta")
        holdAndDrag(listOf(Offset(first.left + 0.5f, first.center.y)))
        waitForAction("Copy")
        compose.waitForIdle()

        fun layoutFor(text: String): Pair<androidx.compose.ui.geometry.Rect, TextLayoutResult> {
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text, substring = true, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            val node = compose.onNodeWithText(text, substring = true, useUnmergedTree = true)
                .fetchSemanticsNode()
            return node.boundsInRoot to results.first()
        }
        fun assertEdge(handle: String, row: String, offset: Int, leftEdge: Boolean) {
            val (bounds, layout) = layoutFor(row)
            val box = layout.getBoundingBox(offset)
            val expectedX = bounds.left + if (leftEdge) box.left else box.right
            val expectedY = bounds.top + box.bottom
            val handleBounds = handleBounds(handle)
            val tipX = handleBounds.center.x
            val tipY = handleBounds.top
            assertEquals("$handle x must align with the rendered selection edge", expectedX, tipX, 1.5f)
            assertEquals("$handle y must align with the rendered selection bottom", expectedY, tipY, 1.5f)
        }
        assertEdge("Selection start handle", "alpha beta", 0, leftEdge = true)
        assertEdge("Selection end handle", "alpha beta", 4, leftEdge = false)

        val second = boundsOf("SECOND-ROW")
        dragHandle("Selection end handle", Offset(second.right - 1f, second.center.y))
        waitForAction("Copy")
        assertEdge("Selection end handle", "SECOND-ROW", 9, leftEdge = false)
        assertEdge("Selection start handle", "alpha beta", 0, leftEdge = true)
    }

    @Test fun tapDismissesSelectionAndTerminalKeepsKeyInput() {
        val emulator = newEmulator()
        append(emulator, "B6-COPY-ME\r\n")
        val writes = mutableListOf<String>()
        renderTerminal(emulator, writes = writes)
        waitForText("B6-COPY-ME")
        val bounds = boundsOf("B6-COPY-ME")
        holdAndDrag(listOf(Offset(bounds.left + 0.5f, bounds.center.y)))
        waitForAction("Copy")
        compose.onRoot().performTouchInput {
            down(Offset(bounds.center.x, bounds.center.y))
            advanceEventTime(50)
            up()
        }
        compose.waitForIdle()
        assertTrue("tap must dismiss selection", compose.onAllNodesWithText("Copy").fetchSemanticsNodes().isEmpty())
        assertTrue("tap must dismiss handles",
            compose.onAllNodes(hasContentDescription("Selection start handle")).fetchSemanticsNodes().isEmpty())
        waitForFocus()
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionUp) }
        compose.waitForIdle()
        assertTrue("terminal must keep receiving key input: $writes", writes.contains("\u001b[A"))
    }
}
