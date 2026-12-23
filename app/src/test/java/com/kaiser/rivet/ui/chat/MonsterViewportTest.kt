package com.kaiser.rivet.ui.chat

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentReasoning
import com.kaiser.rivet.agent.AgentReasoningBlock
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.browser.BrowserSession
import com.kaiser.rivet.chat.ChatUiState
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.subagent.WorkerSessionStore
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MonsterViewportTest {
    @get:Rule val compose = createComposeRule()
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val list = LazyListState()

    @Test fun olderPagePreservesTheMessageAndItsPixelOffset() {
        val store = CodingSessions(app)
        runBlocking {
            val id = requireNotNull(store.create(null).id)
            val rows = (1..120).flatMap { turn ->
                val earlier = if (turn == 96) listOf(AgentMessage.user("Long calculation")) +
                    List(210) { AgentMessage.assistant("Variation $it") } else emptyList()
                earlier + AgentMessage.user("Chess move $turn") + read("move-$turn", "square $turn ".repeat(1000)) +
                    AgentMessage.assistant("Position $turn", reasoning = AgentReasoning("fixture", "chess",
                        listOf(AgentReasoningBlock("Checking lines $turn"))))
            }
            store.save(rows, false, id)
        }
        val vm = ChatViewModel(app, store, ProviderRuntimeSource { ProviderRuntimeResult.Failure("Offline") },
            { _, _ -> error("No model needed") }, WorkerSessionStore.inMemory())
        try {
            val browser = BrowserSession(app, models = null)
            compose.setContent {
                val state by vm.uiState.collectAsState()
                Body(state, browser)
            }
            waitFor { vm.uiState.value.ready && list.layoutInfo.totalItemsCount > 20 }
            leaveBottom(fast = false)
            val anchor = "Chess move 105"
            val userIndex = vm.uiState.value.messages.indexOfFirst { it.text == anchor }
            assertTrue("Expected the chosen message in the live tail", userIndex >= 0)
            // One header and one reply per turn, plus the earlier-history button.
            scrollList().performScrollToIndex(1 + userIndex / 4 * 2)
            compose.onAllNodesWithContentDescription("Expand turn process")[0].performClick()
            compose.onAllNodesWithText("Read files")[0].performClick()
            val before = lineY(anchor)
            val detail = lineY("move-105")
            val previousCount = compose.runOnIdle { list.layoutInfo.totalItemsCount }
            compose.runOnIdle { vm.loadOlderMessages() }
            waitFor { list.layoutInfo.totalItemsCount != previousCount }
            compose.waitForIdle()
            assertEquals("The line under the reader moved after older rows arrived", before, lineY(anchor), 0f)
            assertEquals("The open tool detail lost its place", detail, lineY("move-105"), 0f)
        } finally {
            vm.viewModelScope.cancel()
            vm.runRegistry.scope.cancel()
        }
    }

    @Test fun lastPageReplacesThePagingButtonWithoutMovingTheNextPrompt() {
        val store = CodingSessions(app)
        runBlocking {
            val id = requireNotNull(store.create(null).id)
            val turns = (1..50).flatMap { listOf(AgentMessage.user("Board $it"), AgentMessage.assistant("Move $it")) }
            store.save(listOf(AgentMessage.user("Long opening notes. ".repeat(500))) + turns, false, id)
        }
        val vm = ChatViewModel(app, store, ProviderRuntimeSource { ProviderRuntimeResult.Failure("Offline") },
            { _, _ -> error("No model needed") }, WorkerSessionStore.inMemory())
        try {
            waitFor { vm.uiState.value.ready && vm.uiState.value.hasOlderMessages }
            compose.setContent {
                val state by vm.uiState.collectAsState()
                Body(state, vm.browser, vm::loadOlderMessages)
            }
            scrollList().performScrollToIndex(0)
            val before = lineY("Board 1")
            val count = list.layoutInfo.totalItemsCount
            compose.onNodeWithText("Load earlier messages").performClick()
            waitFor { !vm.uiState.value.hasOlderMessages || list.layoutInfo.totalItemsCount != count }
            assertEquals("One older row and one removed button are not the same height",
                before, lineY("Board 1"), 0f)
        } finally {
            vm.viewModelScope.cancel()
            vm.runRegistry.scope.cancel()
        }
    }

    @Test fun aNewToolBelowDoesNotCollapseTheProcessBeingRead() = liveProcessChanges(finish = false)

    @Test fun completingBelowDoesNotRemoveTheProcessBeingRead() = liveProcessChanges(finish = true)

    private fun liveProcessChanges(finish: Boolean) {
        val prior = (1..40).flatMap { listOf(AgentMessage.user("Question $it"), AgentMessage.assistant("Answer $it")) }
        val active = prior + AgentMessage.user("Inspect the board") + read("old.txt", "first file") +
            AgentMessage.assistant("Looking ahead. ".repeat(250))
        val state = mutableStateOf(ChatUiState(messages = active, streaming = true, turnStartedAt = 1L))
        val browser = BrowserSession(app, models = null)
        compose.setContent { Body(state.value, browser) }
        leaveBottom(fast = true)
        scrollList().performScrollToIndex(prior.size + 1)
        val before = lineY("old.txt")
        val keyAndHeight = compose.runOnIdle {
            list.layoutInfo.visibleItemsInfo.first { it.index == prior.size + 1 }.let { it.key to it.size }
        }
        compose.runOnIdle {
            state.value = if (finish) state.value.copy(
                streaming = false, messages = active + AgentMessage.assistant("All checks finished"),
            ) else state.value.copy(messages = active + read("new.txt", "second file"))
        }
        assertEquals("The tool detail under the reader moved", before, lineY("old.txt"), 0f)
        compose.runOnIdle {
            val row = list.layoutInfo.visibleItemsInfo.single { it.key == keyAndHeight.first }
            assertEquals("A visible process changed height without the reader folding it", keyAndHeight.second, row.size)
        }
    }

    @Test fun flungHistoryStaysPutThroughStreamGrowthAndJumpStillFindsLatest() {
        val state = mutableStateOf(ChatUiState(
            messages = (1..200).flatMap { listOf(AgentMessage.user("Q$it"), AgentMessage.assistant("A$it")) },
            streaming = true, turnStartedAt = 1L, streamingText = "Starting", streamingTextId = 7,
        ))
        val browser = BrowserSession(app, models = null)
        compose.setContent { Body(state.value, browser) }
        leaveBottom(fast = true)
        val before = compose.runOnIdle { list.layoutInfo.visibleItemsInfo.map { Triple(it.key, it.offset, it.size) } }
        repeat(3) { n ->
            compose.runOnIdle { state.value = state.value.copy(streamingText = "Starting " + "more lines ".repeat(2000 * (n + 1))) }
            compose.runOnIdle { assertEquals(before, list.layoutInfo.visibleItemsInfo.map { Triple(it.key, it.offset, it.size) }) }
        }
        compose.onNodeWithText("Jump to latest").performClick()
        compose.runOnIdle { assertFalse("Explicit jump must reach the content end", list.canScrollForward) }
    }

    @Test fun tallCompletedAnswerKeepsItsMeasuredHeightDuringAnUpdateBelow() {
        val words = (1..360).joinToString("\n") { "Line $it: check the position and the diagonal." }
        val state = mutableStateOf(ChatUiState(messages = listOf(AgentMessage.user("Annotate"),
            AgentMessage.assistant(words), AgentMessage.user("Next board")), streaming = true, turnStartedAt = 1L))
        val browser = BrowserSession(app, models = null)
        compose.setContent { Body(state.value, browser) }
        leaveBottom(fast = false)
        scrollList().performScrollToIndex(1)
        compose.runOnIdle { list.dispatchRawDelta(170f) }
        fun geometry() = list.layoutInfo.visibleItemsInfo.single { it.index == 1 }.let { Triple(it.key, it.offset, it.size) }
        val before = compose.runOnIdle {
            geometry().also { row ->
                assertTrue("The fixture must measure a genuinely tall static answer",
                    row.third > 2 * (list.layoutInfo.viewportEndOffset - list.layoutInfo.viewportStartOffset))
                assertTrue("Reading inside the long answer", row.second < 0)
            }
        }
        compose.runOnIdle { state.value = state.value.copy(streamingText = "The next variation. ".repeat(1000)) }
        compose.runOnIdle { assertEquals(before, geometry()) }
    }

    private fun waitFor(check: () -> Boolean) = compose.waitUntil(20_000) {
        shadowOf(Looper.getMainLooper()).idle()
        check()
    }

    @Test fun appendingToAVisibleToolGroupKeepsTheThoughtTheReaderOpened() {
        val prior = (1..20).flatMap { listOf(AgentMessage.user("Question $it"), AgentMessage.assistant("A$it")) }
        val thought = "Check the board.\n\nKeep the queenside square."
        val info = AgentReasoning("fixture", "chess", listOf(AgentReasoningBlock(thought)))
        val reads = read("old.txt", "file")
        val state = mutableStateOf(ChatUiState(messages = prior + AgentMessage.user("Examine files") +
            reads.first().copy(reasoning = info) + reads.last(),
            streaming = true, turnStartedAt = 1L, streamingText = "Later lines. ".repeat(800)))
        val browser = BrowserSession(app, models = null)
        compose.setContent { Body(state.value, browser) }
        leaveBottom(fast = false)
        scrollList().performScrollToIndex(prior.size + 2)
        fun toggleThought() {
            val thoughts = compose.onAllNodesWithText("Think")
            thoughts[thoughts.fetchSemanticsNodes().lastIndex].performClick()
        }
        toggleThought()
        val before = lineY(thought)
        compose.runOnIdle { state.value = state.value.copy(messages = state.value.messages + read("new.txt", "more")) }
        assertEquals(before, lineY(thought), 0f)
        toggleThought()
        compose.onNodeWithText(thought).assertDoesNotExist()
        compose.onNodeWithText("old.txt").assertExists()
        toggleThought()
        assertEquals(before, lineY(thought), 0f)
    }

    private fun lineY(text: String): Float {
        val nodes = compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("Expected '$text' to remain rendered; first row is " +
            "${list.firstVisibleItemIndex}+${list.firstVisibleItemScrollOffset}px", 1, nodes.size)
        return nodes.single().positionInRoot.y
    }

    private fun scrollList() = compose.onNode(hasScrollToIndexAction())

    private fun leaveBottom(fast: Boolean) {
        scrollList().performTouchInput {
            down(center)
            repeat(3) {
                advanceEventTime(if (fast) 16 else 220)
                moveBy(Offset(0f, visibleSize.height / 7f))
            }
            if (!fast) advanceEventTime(500)
            up()
        }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue("Reader left the bottom", list.canScrollForward) }
    }

    private fun read(path: String, content: String): List<AgentMessage> {
        val call = AgentToolCall(path, "read_file", """{"path":"$path"}""")
        return listOf(AgentMessage.assistant("", listOf(call)), AgentMessage.tools(listOf(AgentToolResult(path, call.name, content))))
    }

    @androidx.compose.runtime.Composable
    private fun Body(state: ChatUiState, browser: BrowserSession, older: () -> Unit = {}) {
        key(state.currentSessionId) {
            MessageList(state, onDismissError = {}, onOpenSettings = {}, onRetryProjectChanges = {},
                onDiscardProjectChanges = {}, onRetryInterruptedTurn = {}, onDismissInterruptedTurn = {},
                onRetryTurn = {}, onChooseReasoning = {}, onOpenPreview = {}, missingFiles = emptySet(), browser = browser,
                modifier = Modifier.size(340.dp, 360.dp), listState = list, onLoadOlder = older, pageSize = 10_000)
        }
    }
}
