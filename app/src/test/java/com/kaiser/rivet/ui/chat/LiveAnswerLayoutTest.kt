package com.kaiser.rivet.ui.chat

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.browser.BrowserSession
import com.kaiser.rivet.chat.ChatUiState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class LiveAnswerLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theLiveTailIsBoundedAndTheReaderCanScrollBackToTheFirstWord() {
        val raw = "HEAD_MARKER " + "wrap here ".repeat(1600) + "TAIL_MARKER"
        val browser = BrowserSession(RuntimeEnvironment.getApplication(), models = null)
        val list = LazyListState()
        val state = mutableStateOf(ChatUiState(messages = listOf(AgentMessage.user("Show me")),
            streaming = true, turnStartedAt = 1L, streamingText = raw))
        compose.setContent {
            MessageList(state.value, onDismissError = {}, onOpenSettings = {},
                onRetryProjectChanges = {}, onDiscardProjectChanges = {}, onRetryInterruptedTurn = {},
                onDismissInterruptedTurn = {}, onRetryTurn = {}, onChooseReasoning = {}, onOpenPreview = {},
                missingFiles = emptySet(), browser = browser, modifier = Modifier.size(360.dp, 480.dp),
                listState = list)
        }
        compose.runOnIdle { state.value = state.value.copy(streamingText = raw + " delta") }
        val tail = compose.onNodeWithText("TAIL_MARKER delta", substring = true)
            .fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        assertTrue("one Text received ${tail.length} characters", tail.length <= 2048)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.onNodeWithText("HEAD_MARKER", substring = true).assertExists()

        compose.runOnIdle {
            state.value = state.value.copy(streaming = false, turnStartedAt = null, streamingText = "",
                messages = state.value.messages + AgentMessage.assistant("**Markdown is back**"))
        }
        compose.onNodeWithText("Markdown is back").assertExists()
    }
}
