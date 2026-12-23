package com.kaiser.rivet.ui.chat

import android.app.Application
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.browser.BrowserSession
import com.kaiser.rivet.chat.ChatUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TranscriptScrollTest {
    @get:Rule val compose = createComposeRule()

    @Test fun scrollingUpDoesNotLoadOlderMessagesAndTapLoadsThemWithoutFollowingTheLiveTurn() {
        val app: Application = RuntimeEnvironment.getApplication()
        val browser = BrowserSession(app, models = null)
        val list = LazyListState()
        val live = (1..12).flatMap { listOf(AgentMessage.user("Question $it"), AgentMessage.assistant("Reply $it")) }
        val state = mutableStateOf(ChatUiState(messages = live, hasOlderMessages = true))
        var loads = 0
        compose.setContent {
            MessageList(state.value, onDismissError = {}, onOpenSettings = {}, onRetryProjectChanges = {},
                onDiscardProjectChanges = {}, onRetryInterruptedTurn = {}, onDismissInterruptedTurn = {},
                onRetryTurn = {}, onChooseReasoning = {}, onOpenPreview = {}, missingFiles = emptySet(),
                browser = browser, pageSize = 10_000, listState = list, modifier = Modifier.size(340.dp, 360.dp),
                onLoadOlder = {
                    loads++
                    state.value = state.value.copy(messages = listOf(AgentMessage.user("First question")) + live,
                        transcriptStart = -1, hasOlderMessages = false)
                })
        }
        compose.runOnIdle { assertEquals(0, loads) }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        drag(direction = 1f, steps = 2)
        compose.runOnIdle { assertEquals("scroll-up must not auto-load older history", 0, loads) }
        compose.onNodeWithText("Load earlier messages").performClick()
        compose.runOnIdle { assertEquals(1, loads) }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.onNodeWithText("First question").assertExists()
        compose.runOnIdle { state.value = state.value.copy(streaming = true, turnStartedAt = 1L,
            streamingText = "Live response", messages = state.value.messages + AgentMessage.user("Latest question")) }
        compose.onNodeWithText("Live response").assertDoesNotExist()
        compose.onNodeWithText("First question").assertExists()
        compose.onNodeWithText("Jump to latest").performClick()
        compose.onNodeWithText("Live response").assertExists()
        compose.onNodeWithText("First question").assertDoesNotExist()
    }

    @Test fun jumpIsAvailableEvenWhenTheLatestRowIsPartlyVisible() {
        val app: Application = RuntimeEnvironment.getApplication()
        val browser = BrowserSession(app, models = null)
        val list = LazyListState()
        val state = ChatUiState(messages = (1..20).flatMap { turn ->
            listOf(AgentMessage.user("Question $turn"), AgentMessage.assistant("Answer $turn"))
        })
        compose.setContent {
            MessageList(state, onDismissError = {}, onOpenSettings = {},
                onRetryProjectChanges = {}, onDiscardProjectChanges = {}, onRetryInterruptedTurn = {},
                onDismissInterruptedTurn = {}, onRetryTurn = {},
                onChooseReasoning = {}, onOpenPreview = {}, missingFiles = emptySet(), browser = browser, pageSize = 10_000,
                modifier = Modifier.size(340.dp, 360.dp), listState = list)
        }

        compose.runOnIdle { assertFalse(list.canScrollForward) }
        compose.onNode(hasScrollToIndexAction()).performTouchInput {
            down(center)
            repeat(3) {
                advanceEventTime(250)
                moveBy(Offset(0f, visibleSize.height / 30f))
            }
            advanceEventTime(600)
            up()
        }
        compose.runOnIdle { assertTrue(list.canScrollForward) }
        compose.onNode(hasText("Jump to latest") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        compose.runOnIdle { assertFalse(list.canScrollForward) }
        compose.onNodeWithText("Jump to latest").assertDoesNotExist()
    }

    @Test fun scrollingTowardTheEndDoesNotReattachUntilTheReaderJumpsToLatest() {
        val app: Application = RuntimeEnvironment.getApplication()
        val browser = BrowserSession(app, models = null)
        val state = mutableStateOf(ChatUiState(messages = (1..20).flatMap { turn ->
            listOf(AgentMessage.user("Question $turn"), AgentMessage.assistant("Answer $turn"))
        }))
        val list = LazyListState()
        compose.setContent {
            MessageList(state.value, onDismissError = {}, onOpenSettings = {},
                onRetryProjectChanges = {}, onDiscardProjectChanges = {}, onRetryInterruptedTurn = {},
                onDismissInterruptedTurn = {}, onRetryTurn = {},
                onChooseReasoning = {}, onOpenPreview = {}, missingFiles = emptySet(), browser = browser, pageSize = 10_000,
                modifier = Modifier.size(340.dp, 360.dp), listState = list)
        }

        compose.runOnIdle { assertFalse(list.canScrollForward) }
        drag(direction = 1f, steps = 4)
        compose.runOnIdle { assertTrue(list.canScrollForward) }
        drag(direction = -1f, steps = 2)
        val stoppedShort = compose.runOnIdle {
            assertTrue(list.canScrollForward)
            assertFalse(list.isScrollInProgress)
            list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
        }

        // The reply keeps growing while the reader is stopped short of the end: the list
        // must not move a single row, and follow must stay suspended.
        compose.runOnIdle {
            state.value = state.value.copy(streaming = true, turnStartedAt = 1L, streamingText = "Writing")
        }
        compose.runOnIdle {
            assertTrue(list.canScrollForward)
            assertEquals(stoppedShort, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
        }

        compose.onNodeWithText("Jump to latest").performClick()
        compose.runOnIdle { assertFalse(list.canScrollForward) }
        compose.runOnIdle {
            state.value = state.value.copy(streamingText = "A longer answer wraps across the viewport. ".repeat(12))
        }
        compose.runOnIdle { assertFalse(list.canScrollForward) }

        // A gesture that walks all the way back to the end re-attaches follow by itself.
        drag(direction = 1f, steps = 3)
        compose.runOnIdle { assertTrue(list.canScrollForward) }
        drag(direction = -1f, steps = 6)
        compose.runOnIdle { assertFalse(list.canScrollForward) }
        compose.runOnIdle {
            state.value = state.value.copy(streamingText = "Followed again. ".repeat(20))
        }
        compose.runOnIdle { assertFalse(list.canScrollForward) }
    }

    @Test fun scrollingUpLatchesFollowForTheRunningTurn() {
        val browser = BrowserSession(RuntimeEnvironment.getApplication(), models = null)
        val state = mutableStateOf(ChatUiState(
            messages = (1..12).flatMap { turn ->
                listOf(AgentMessage.user("Question $turn"), AgentMessage.assistant("Answer $turn"))
            } + AgentMessage.user("Read this again"),
            streaming = true,
            turnStartedAt = 1,
        ))
        val list = LazyListState()
        compose.setContent {
            MessageList(state.value, onDismissError = {}, onOpenSettings = {},
                onRetryProjectChanges = {}, onDiscardProjectChanges = {}, onRetryInterruptedTurn = {},
                onDismissInterruptedTurn = {}, onRetryTurn = {},
                onChooseReasoning = {}, onOpenPreview = {}, missingFiles = emptySet(), browser = browser, pageSize = 10_000,
                modifier = Modifier.size(340.dp, 360.dp), listState = list)
        }
        drag(direction = 1f, steps = 3)
        compose.runOnIdle { assertTrue(list.canScrollForward) }
        drag(direction = -1f, steps = 6)
        compose.runOnIdle { assertFalse(list.canScrollForward) }

        compose.runOnIdle {
            state.value = state.value.copy(streamingText = "The reply keeps growing. ".repeat(30))
        }
        compose.runOnIdle { assertTrue(list.canScrollForward) }

        compose.onNodeWithText("Jump to latest").performClick()
        compose.runOnIdle { assertFalse(list.canScrollForward) }
    }

    // A slow finger drag, so no fling: a positive direction moves the finger down and
    // walks the transcript toward older turns, a negative one back toward the end.
    fun drag(direction: Float, steps: Int) {
        compose.onNode(hasScrollToIndexAction()).performTouchInput {
            down(center)
            repeat(steps) {
                advanceEventTime(250)
                moveBy(Offset(0f, direction * visibleSize.height / 6f))
            }
            advanceEventTime(600)
            up()
        }
        compose.waitForIdle()
    }

    @Test fun aGoalReplyInACompactedChatScrollsIntoView() {
        val app: Application = RuntimeEnvironment.getApplication()
        val browser = BrowserSession(app, models = null)
        val list = LazyListState()
        val visible = (1..20).flatMap { turn ->
            listOf(AgentMessage.user("Question $turn"), AgentMessage.assistant("Answer $turn"))
        } + InternalContext.compactionNotice(null, 4000)
        val state = mutableStateOf(ChatUiState(messages = visible))
        compose.setContent {
            MessageList(state.value, onDismissError = {}, onOpenSettings = {},
                onRetryProjectChanges = {}, onDiscardProjectChanges = {}, onRetryInterruptedTurn = {},
                onDismissInterruptedTurn = {}, onRetryTurn = {},
                onChooseReasoning = {}, onOpenPreview = {}, missingFiles = emptySet(), browser = browser, pageSize = 10_000,
                modifier = Modifier.size(340.dp, 360.dp), listState = list)
        }
        compose.onNodeWithText("Compacted to 4000 tokens").assertExists()
        compose.onNode(hasScrollToIndexAction()).performTouchInput {
            down(center)
            repeat(4) {
                advanceEventTime(250)
                moveBy(Offset(0f, visibleSize.height / 6f))
            }
            advanceEventTime(600)
            up()
        }
        compose.runOnIdle { assertTrue(list.canScrollForward) }

        val goal = "Goal: ship the snake game · active · set 2026-11-18"
        compose.runOnIdle {
            state.value = state.value.copy(messages = visible + InternalContext.commandReply("/goal", goal, null),
                commandAckCount = 1)
        }
        compose.runOnIdle { assertFalse(list.canScrollForward) }
        compose.onNodeWithText("/goal\n$goal").assertExists()
    }

    @Test fun liveProcessPartsHaveTheirOwnListPositions() {
        val list = showLiveProcessParts()
        compose.runOnIdle { assertEquals(5, list.layoutInfo.totalItemsCount) }
    }

    @Test fun openingAnOlderProcessPartClosesTheCurrentOne() {
        showLiveProcessParts()
        compose.onNodeWithText("second.txt").assertExists()
        compose.onNodeWithText("Read files").performClick()
        compose.onNodeWithText("first.txt").assertExists()
        compose.onNodeWithText("second.txt").assertDoesNotExist()
    }

    @Test fun addingAnotherProcessKeepsTheEarlierReplyKey() {
        val state = mutableStateOf(liveProcessState())
        state.value = state.value.copy(messages = state.value.messages.dropLast(2))
        val list = showLiveProcessParts(state)
        val replyKey = compose.runOnIdle { list.layoutInfo.visibleItemsInfo.single { it.index == 2 }.key }

        compose.runOnIdle { state.value = liveProcessState() }
        compose.runOnIdle {
            assertEquals(replyKey, list.layoutInfo.visibleItemsInfo.single { it.index == 2 }.key)
        }
    }

    private fun liveProcessState() = ChatUiState(
        messages = listOf(
            AgentMessage.user("Check the project"),
            AgentMessage.assistant("", listOf(AgentToolCall("one", "read_file", """{"path":"first.txt"}"""))),
            AgentMessage.tools(listOf(AgentToolResult("one", "read_file", "First file"))),
            AgentMessage.assistant("First check done"),
            AgentMessage.assistant("", listOf(AgentToolCall("two", "read_file", """{"path":"second.txt"}"""))),
            AgentMessage.tools(listOf(AgentToolResult("two", "read_file", "Second file"))),
        ),
        streaming = true,
        turnStartedAt = 1,
    )

    private fun showLiveProcessParts(
        state: State<ChatUiState> = mutableStateOf(liveProcessState()),
    ): LazyListState {
        val browser = BrowserSession(RuntimeEnvironment.getApplication(), models = null)
        val list = LazyListState()
        compose.setContent {
            MessageList(state.value, onDismissError = {}, onOpenSettings = {},
                onRetryProjectChanges = {}, onDiscardProjectChanges = {}, onRetryInterruptedTurn = {},
                onDismissInterruptedTurn = {}, onRetryTurn = {},
                onChooseReasoning = {}, onOpenPreview = {}, missingFiles = emptySet(), browser = browser, pageSize = 10_000,
                modifier = Modifier.size(340.dp, 360.dp), listState = list)
        }
        return list
    }
}
