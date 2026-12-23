package com.kaiser.rivet.ui.chat

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.alarm.ALARM_CONTEXT
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.browser.BrowserSession
import com.kaiser.rivet.chat.ChatUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ChatPagingRepliesJiTTest {
    @get:Rule val compose = createComposeRule()
    private val browser: BrowserSession
        get() = BrowserSession(RuntimeEnvironment.getApplication(), models = null)

    private fun pairs(count: Int): List<AgentMessage> = (1..count).flatMap { turn ->
        listOf(AgentMessage.user("Question $turn"), AgentMessage.assistant("Answer $turn"))
    }

    private fun render(state: State<ChatUiState>, list: LazyListState, height: Int = 600,
                       onLoadOlder: () -> Unit = {}) {
        compose.setContent {
            MessageList(state.value, onDismissError = {}, onOpenSettings = {}, onRetryProjectChanges = {},
                onDiscardProjectChanges = {}, onRetryInterruptedTurn = {}, onDismissInterruptedTurn = {},
                onRetryTurn = {}, onChooseReasoning = {}, onOpenPreview = {}, missingFiles = emptySet(),
                browser = browser, modifier = Modifier.size(360.dp, height.dp), listState = list,
                onLoadOlder = onLoadOlder)
        }
    }

    private fun drag(direction: Float, steps: Int) {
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

    @Test fun modelTextAlongsideAToolCallRendersWhenTheTurnIsFolded() {
        val call = AgentToolCall("call-1", "read_file", """{"path":"a.txt"}""")
        val messages = listOf(
            AgentMessage.user("Inspect the file"),
            AgentMessage.assistant("MODEL-TEXT-WITH-TOOL-99853", listOf(call)),
            AgentMessage.tools(listOf(AgentToolResult("call-1", "read_file", "fixture"))),
            AgentMessage.assistant("FINAL-MODEL-REPLY-99853"),
        )
        val state = mutableStateOf(ChatUiState(messages = messages))
        render(state, LazyListState(), height = 900)
        compose.waitForIdle()
        compose.onNodeWithText("MODEL-TEXT-WITH-TOOL-99853", substring = true).assertExists()
        compose.onNodeWithText("FINAL-MODEL-REPLY-99853", substring = true).assertExists()
        assertEquals(1, compose.onAllNodesWithText("MODEL-TEXT-WITH-TOOL-99853", substring = true)
            .fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithText("FINAL-MODEL-REPLY-99853", substring = true)
            .fetchSemanticsNodes().size)
    }

    @Test fun aTurnEndingWithAToolCallStillShowsItsModelReply() {
        val call = AgentToolCall("call-1", "read_file", """{"path":"a.txt"}""")
        val messages = listOf(
            AgentMessage.user("Use the tool"),
            AgentMessage.assistant("TRAILING-MODEL-REPLY-99853", listOf(call)),
            AgentMessage.tools(listOf(AgentToolResult("call-1", "read_file", "fixture"))),
        )
        val state = mutableStateOf(ChatUiState(messages = messages))
        render(state, LazyListState(), height = 900)
        compose.waitForIdle()
        compose.onNodeWithText("TRAILING-MODEL-REPLY-99853", substring = true).assertExists()
    }

    @Test fun everyLoadedChunkRendersModelRepliesWithoutDuplicatesAndKeepsAlarmRows() {
        val alarmContent = "AI alarm · 10:00:00 · 0s late\nLanded at: 1\nModel's own note: \"ALARM-ROW-99853\""
        val alarm = InternalContext(kind = ALARM_CONTEXT, workspaceId = null, content = alarmContent,
            digest = InternalContext.digest(alarmContent)).event()
        val messages = listOf(alarm) + pairs(10)
        val state = mutableStateOf(ChatUiState(messages = messages))
        val list = LazyListState()
        render(state, list, height = 700)
        compose.waitForIdle()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        compose.onNodeWithText("ALARM-ROW-99853", substring = true).assertExists()
        compose.onNodeWithText("Question 7", substring = true).assertExists()
        compose.onNodeWithText("Answer 7", substring = true).assertExists()
        compose.onNodeWithText("Load earlier messages").performClick()
        compose.waitForIdle()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        compose.onNodeWithText("Question 3", substring = true).assertExists()
        compose.onNodeWithText("Answer 3", substring = true).assertExists()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(10)
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithText("Answer 7", substring = true).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithText("Question 7", substring = true).fetchSemanticsNodes().size)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        compose.onNodeWithText("Load earlier messages").performClick()
        compose.waitForIdle()
        assertTrue("load control must disappear when no older remain",
            compose.onAllNodesWithText("Load earlier messages").fetchSemanticsNodes().isEmpty())
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        compose.onNodeWithText("Question 1", substring = true).assertExists()
        compose.onNodeWithText("Answer 1", substring = true).assertExists()
        assertEquals(1, compose.onAllNodesWithText("Answer 1", substring = true).fetchSemanticsNodes().size)
    }

    @Test fun scrollingUpNeverAutoLoadsAndOnlyTapRequestsOlderHistory() {
        val list = LazyListState()
        val live = pairs(12)
        val state = mutableStateOf(ChatUiState(messages = live, hasOlderMessages = true))
        var loads = 0
        render(state, list, onLoadOlder = {
            loads++
            state.value = state.value.copy(
                messages = listOf(AgentMessage.user("First question"), AgentMessage.assistant("First answer")) +
                    state.value.messages,
                transcriptStart = -2,
                hasOlderMessages = false,
            )
        })
        compose.waitForIdle()
        assertEquals(0, loads)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        drag(direction = 1f, steps = 2)
        assertEquals("scroll-up must not trigger history loading", 0, loads)

        compose.onNodeWithText("Load earlier messages").performClick()
        compose.waitForIdle()
        assertEquals("local chunk tap must not hit the database loader", 0, loads)
        assertEquals(17, list.layoutInfo.totalItemsCount)

        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        compose.onNodeWithText("Load earlier messages").performClick()
        compose.waitForIdle()
        assertEquals(25, list.layoutInfo.totalItemsCount)
        assertEquals(0, loads)

        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        compose.onNodeWithText("Load earlier messages").performClick()
        compose.waitForIdle()
        assertEquals(1, loads)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        compose.onNodeWithText("First question", substring = true).assertExists()
        compose.onNodeWithText("First answer", substring = true).assertExists()
    }
}
