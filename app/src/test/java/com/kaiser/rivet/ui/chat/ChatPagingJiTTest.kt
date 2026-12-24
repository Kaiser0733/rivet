package com.kaiser.rivet.ui.chat

import android.app.Application
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.browser.BrowserSession
import com.kaiser.rivet.chat.ChatUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ChatPagingJiTTest {
    @get:Rule val compose = createComposeRule()

    private val browser: BrowserSession
        get() = BrowserSession(RuntimeEnvironment.getApplication(), models = null)

    private fun pairs(count: Int): List<AgentMessage> =
        (1..count).flatMap { turn ->
            listOf(AgentMessage.user("Question $turn"), AgentMessage.assistant("Answer $turn"))
        }

    private fun render(
        state: androidx.compose.runtime.State<ChatUiState>,
        list: LazyListState,
        height: Int = 360,
    ) {
        compose.setContent {
            MessageList(state.value, onDismissError = {}, onOpenSettings = {}, onRetryProjectChanges = {},
                onDiscardProjectChanges = {}, onRetryInterruptedTurn = {}, onDismissInterruptedTurn = {},
                onRetryTurn = {}, onChooseReasoning = {}, onOpenPreview = {}, missingFiles = emptySet(),
                browser = browser, modifier = Modifier.size(340.dp, height.dp), listState = list)
        }
    }

    @Test fun longChatShowsLatestEightAndLoaderAdds8EachTap() {
        val list = LazyListState()
        val state = mutableStateOf(ChatUiState(messages = pairs(10)))
        render(state, list)
        compose.waitForIdle()
        assertEquals(9, list.layoutInfo.totalItemsCount) // load control + 4 turns x 2 rows
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        assertTrue("load-more control must exist at the top",
            compose.onAllNodesWithText("Load earlier messages").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("Question 7", substring = true).assertExists()
        compose.onNodeWithText("Question 6", substring = true).assertDoesNotExist()

        compose.onNodeWithText("Load earlier messages").performClick()
        compose.waitForIdle()
        assertEquals(17, list.layoutInfo.totalItemsCount) // load control + 8 turns x 2 rows
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        compose.onNodeWithText("Question 3", substring = true).assertExists()
        compose.onNodeWithText("Question 2", substring = true).assertDoesNotExist()

        compose.onNodeWithText("Load earlier messages").performClick()
        compose.waitForIdle()
        assertTrue("load-more must disappear when nothing remains",
            compose.onAllNodesWithText("Load earlier messages").fetchSemanticsNodes().isEmpty())
        assertEquals(20, list.layoutInfo.totalItemsCount)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        compose.onNodeWithText("Question 1", substring = true).assertExists()
    }

    @Test fun shortChatIsUnchangedWithNoLoadMore() {
        val list = LazyListState()
        val state = mutableStateOf(ChatUiState(messages = pairs(2)))
        render(state, list, height = 600)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Load earlier messages").fetchSemanticsNodes().isEmpty())
        assertEquals(4, list.layoutInfo.totalItemsCount)
        compose.onNodeWithText("Question 1", substring = true).assertExists()
        compose.onNodeWithText("Question 2", substring = true).assertExists()
    }

    @Test fun liveRowsStayVisibleAndToolFoldsRideWithTheirTurn() {
        val list = LazyListState()
        val messages = listOf(
            AgentMessage.user("Old prompt"),
            AgentMessage.assistant("", listOf(AgentToolCall("old-read", "read_file", """{"path":"old.txt"}"""))),
            AgentMessage.tools(listOf(AgentToolResult("old-read", "read_file", "old"))),
        ) + pairs(10)
        val state = mutableStateOf(ChatUiState(
            messages = messages, streaming = true, turnStartedAt = 1L, streamingText = "LIVE-STREAM-ROW",
            error = "ERROR-CARD-ROW",
        ))
        render(state, list)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("LIVE-STREAM-ROW", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithText("ERROR-CARD-ROW", substring = true).fetchSemanticsNodes().isNotEmpty())
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Load earlier messages").fetchSemanticsNodes().isNotEmpty())
        assertTrue("a tool fold from a hidden turn must not render on its own",
            compose.onAllNodesWithText("Tools").fetchSemanticsNodes().isEmpty())

        compose.onNodeWithText("Load earlier messages").performClick()
        compose.waitForIdle()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        compose.onNodeWithText("Load earlier messages").performClick()
        compose.waitForIdle()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        compose.onAllNodesWithText("Tools")[0].performClick()
        compose.waitForIdle()
        assertTrue("the old turn's tool card appears with its turn's fold",
            compose.onAllNodesWithText("Read files", substring = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun loadingEarlierKeepsAnchorAndNewMessagesDoNotYankScroll() {
        val list = LazyListState()
        val state = mutableStateOf(ChatUiState(messages = pairs(10)))
        render(state, list)
        compose.waitForIdle()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        val oldest = compose.onNodeWithText("Question 7", substring = true).fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("Load earlier messages").performClick()
        compose.waitForIdle()
        val after = compose.onNodeWithText("Question 7", substring = true).fetchSemanticsNode().boundsInRoot
        assertEquals("previously oldest visible line must keep its viewport place", oldest.top, after.top, 1f)
        compose.onNodeWithText("Question 7", substring = true).assertIsDisplayed()

        val beforeScroll = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
        state.value = state.value.copy(messages = state.value.messages + AgentMessage.assistant("LATE-ASSISTANT"))
        compose.waitForIdle()
        assertEquals("appended assistant must not move the reader", beforeScroll,
            list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
        state.value = state.value.copy(messages = state.value.messages + AgentMessage.user("LATE-USER"),
            acceptedMessageCount = 1)
        compose.waitForIdle()
        assertEquals("new user message while paged up must not move the reader", beforeScroll,
            list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
        assertFalse("late message must not be displayed at the anchored old line",
            compose.onAllNodesWithText("LATE-USER", substring = true).fetchSemanticsNodes().isNotEmpty())
    }
}
