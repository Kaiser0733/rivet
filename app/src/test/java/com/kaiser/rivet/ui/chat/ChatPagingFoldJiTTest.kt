package com.kaiser.rivet.ui.chat

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentReasoning
import com.kaiser.rivet.agent.AgentReasoningBlock
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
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
class ChatPagingFoldJiTTest {
    @get:Rule val compose = createComposeRule()
    private val browser: BrowserSession
        get() = BrowserSession(RuntimeEnvironment.getApplication(), models = null)

    private fun reasoning(text: String) =
        AgentReasoning("fixture", "chess", listOf(AgentReasoningBlock(text)))

    private fun richTurn(turn: Int): List<AgentMessage> {
        val read = AgentToolCall("read-$turn", "read_file", """{"path":"file$turn.txt"}""")
        val command = AgentToolCall("cmd-$turn", "run_command", """{"command":"echo $turn"}""")
        return listOf(
            AgentMessage.user("Question $turn"),
            AgentMessage.assistant("", reasoning = reasoning("THINK-$turn-A"), toolCalls = listOf(read)),
            AgentMessage.tools(listOf(AgentToolResult(read.id, read.name, """{"path":"file$turn.txt"}"""))),
            AgentMessage.assistant("", reasoning = reasoning("THINK-$turn-B"), toolCalls = listOf(command)),
            AgentMessage.tools(listOf(AgentToolResult(command.id, command.name, """{"exit_code":0}"""))),
            AgentMessage.assistant("Answer $turn", reasoning = reasoning("THINK-$turn-FINAL")),
        )
    }

    private fun render(state: State<ChatUiState>, list: LazyListState, height: Int = 900) {
        compose.setContent {
            MessageList(
                state.value,
                onDismissError = {}, onOpenSettings = {}, onRetryProjectChanges = {},
                onDiscardProjectChanges = {}, onRetryInterruptedTurn = {}, onDismissInterruptedTurn = {},
                onRetryTurn = {}, onChooseReasoning = {}, onOpenPreview = {}, missingFiles = emptySet(),
                browser = browser, modifier = Modifier.size(360.dp, height.dp), listState = list,
            )
        }
    }

    @Test fun pagingCountsRealMessagesNotThinkRowsAndLoadsFoldsWithTheTurn() {
        val list = LazyListState()
        val state = mutableStateOf(ChatUiState(messages = (1..10).flatMap(::richTurn)))
        render(state, list, height = 900)
        compose.waitForIdle()
        assertEquals("collapsed rich turns are header + answer rows only", 9, list.layoutInfo.totalItemsCount)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        compose.onNodeWithText("Question 7", substring = true).assertExists()
        compose.onNodeWithText("Answer 7", substring = true).assertExists()
        assertTrue("think rows are hidden inside the folded turn",
            compose.onAllNodesWithText("THINK-10-A", substring = true).fetchSemanticsNodes().isEmpty())

        val oldTop = compose.onNodeWithText("Question 7", substring = true).fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithText("Load earlier messages").performClick()
        compose.waitForIdle()
        assertEquals(17, list.layoutInfo.totalItemsCount)
        assertEquals("oldest visible real entry holds its viewport position after loading",
            oldTop, compose.onNodeWithText("Question 7", substring = true).fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        compose.onNodeWithText("Question 3", substring = true).assertExists()
        compose.onNodeWithText("Answer 3", substring = true).assertExists()

        compose.onNodeWithText("Load earlier messages").performClick()
        compose.waitForIdle()
        assertTrue("load control must disappear when nothing older remains",
            compose.onAllNodesWithText("Load earlier messages").fetchSemanticsNodes().isEmpty())
        assertEquals(20, list.layoutInfo.totalItemsCount)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        compose.onNodeWithText("Question 1", substring = true).assertExists()
        assertEquals(1, compose.onAllNodesWithText("Answer 1", substring = true).fetchSemanticsNodes().size)

        compose.onAllNodesWithText("Tools")[0].performClick()
        compose.waitForIdle()
        compose.onNodeWithText("THINK-1-A", substring = true).assertExists()
        compose.onNodeWithText("THINK-1-B", substring = true).assertExists()
        compose.onNodeWithText("THINK-1-FINAL", substring = true).assertExists()
        compose.onNodeWithText("file1.txt", substring = true).assertExists()
        compose.onNodeWithText("echo 1", substring = true).assertExists()
        assertEquals("loaded chunk must not duplicate a model reply",
            1, compose.onAllNodesWithText("Answer 1", substring = true).fetchSemanticsNodes().size)
    }

    @Test fun collapsedFoldHidesThinkAndToolsAndExpandedFoldShowsThemInOrder() {
        val list = LazyListState()
        val state = mutableStateOf(ChatUiState(
            messages = richTurn(1), turnDurationsMs = mapOf(0 to 5_000L),
        ))
        render(state, list)
        compose.waitForIdle()
        compose.onNodeWithText("Completed in ", substring = true).assertExists()
        compose.onNodeWithText("Answer 1", substring = true).assertIsDisplayed()
        assertTrue("collapsed fold must not compose Think rows",
            compose.onAllNodesWithText("Think").fetchSemanticsNodes().isEmpty())
        assertTrue("collapsed fold must not compose think previews or tool rows",
            compose.onAllNodesWithText("THINK-1-A", substring = true).fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithText("file1.txt", substring = true).fetchSemanticsNodes().isEmpty())

        compose.onNodeWithText("Completed in ", substring = true).performClick()
        compose.waitForIdle()
        val thinkA = compose.onNodeWithText("THINK-1-A", substring = true).fetchSemanticsNode().boundsInRoot.top
        val readRow = compose.onNodeWithText("file1.txt", substring = true).fetchSemanticsNode().boundsInRoot.top
        val thinkB = compose.onNodeWithText("THINK-1-B", substring = true).fetchSemanticsNode().boundsInRoot.top
        val commandRow = compose.onNodeWithText("echo 1", substring = true).fetchSemanticsNode().boundsInRoot.top
        val thinkFinal = compose.onNodeWithText("THINK-1-FINAL", substring = true).fetchSemanticsNode().boundsInRoot.top
        assertTrue("expanded fold must show think/tools in transcript order: $thinkA,$readRow,$thinkB,$commandRow,$thinkFinal",
            thinkA < readRow && readRow < thinkB && thinkB < commandRow && commandRow < thinkFinal)
        compose.onNodeWithText("Answer 1", substring = true).assertExists()

        compose.onNodeWithText("Completed in ", substring = true).performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Think").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("THINK-1-A", substring = true).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Answer 1", substring = true).assertExists()
    }

    @Test fun liveStreamingThinkStaysInsideItsFoldWhileAnswerStaysOutside() {
        val list = LazyListState()
        val state = mutableStateOf(ChatUiState(
            messages = listOf(AgentMessage.user("Stream a reply")),
            streaming = true,
            turnStartedAt = 1L,
            streamingReasoning = "LIVE-THINK-PREVIEW\nmore lines",
            streamingText = "LIVE-STREAM-ANSWER",
        ))
        render(state, list, height = 600)
        compose.waitForIdle()
        compose.onNodeWithText("LIVE-STREAM-ANSWER", substring = true).assertExists()
        compose.onNodeWithText("Analyzing the request", substring = true).performClick()
        compose.waitForIdle()
        assertTrue("collapsing the live fold hides streaming think",
            compose.onAllNodesWithText("Think").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("LIVE-STREAM-ANSWER", substring = true).assertExists()
    }

    @Test fun liveToolFoldCarriesBothPersistedAndStreamingThinkWithoutNakedDuplicates() {
        val read = AgentToolCall("read-live", "read_file", """{"path":"live.txt"}""")
        val messages = listOf(
            AgentMessage.user("Inspect"),
            AgentMessage.assistant("", reasoning = reasoning("PERSISTED-THINK"), toolCalls = listOf(read)),
            AgentMessage.tools(listOf(AgentToolResult(read.id, read.name, """{"path":"live.txt"}"""))),
        )
        val list = LazyListState()
        val state = mutableStateOf(ChatUiState(
            messages = messages,
            streaming = true,
            turnStartedAt = 1L,
            streamingReasoning = "STREAM-REASONING",
            streamingText = "LIVE-ANSWER-2",
        ))
        render(state, list, height = 900)
        compose.waitForIdle()
        assertEquals("one persisted Think and one streaming Think, both inside the live fold",
            2, compose.onAllNodesWithText("Think").fetchSemanticsNodes().size)
        compose.onNodeWithText("live.txt", substring = true).assertExists()
        compose.onNodeWithText("LIVE-ANSWER-2", substring = true).assertExists()
        compose.onNodeWithText("Analyzing the request", substring = true).performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Think").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("LIVE-ANSWER-2", substring = true).assertExists()
    }

    @Test fun manyThinkRowsAreOneFoldRowNotHundredsOfRowsAndFoldStateCollapsesToDefault() {
        val messages = buildList {
            add(AgentMessage.user("Explain everything"))
            repeat(40) { add(AgentMessage.assistant("", reasoning = reasoning("THINK-ROW-$it"))) }
            add(AgentMessage.assistant("FINAL-ANSWER"))
        }
        val list = LazyListState()
        val state = mutableStateOf(ChatUiState(messages = messages, turnDurationsMs = mapOf(0 to 5_000L)))
        render(state, list, height = 600)
        compose.waitForIdle()
        assertEquals("collapsed think rows must not become list rows", 2, list.layoutInfo.totalItemsCount)
        assertTrue(compose.onAllNodesWithText("Think").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("FINAL-ANSWER").assertExists()

        compose.onNodeWithText("Completed in ", substring = true).performClick()
        compose.waitForIdle()
        assertEquals("expanded think rows live inside one fold row", 3, list.layoutInfo.totalItemsCount)
        assertEquals(40, compose.onAllNodesWithText("Think").fetchSemanticsNodes().size)
        compose.onNodeWithText("FINAL-ANSWER").assertExists()

        compose.onNodeWithText("Completed in ", substring = true).performClick()
        compose.waitForIdle()
        assertEquals(2, list.layoutInfo.totalItemsCount)
        assertTrue(compose.onAllNodesWithText("Think").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("FINAL-ANSWER").assertExists()
    }
}
