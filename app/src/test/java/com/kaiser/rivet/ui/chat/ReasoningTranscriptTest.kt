package com.kaiser.rivet.ui.chat

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentReasoning
import com.kaiser.rivet.agent.AgentReasoningBlock
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ReasoningTranscriptTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aStoppedMessageShowsItsStoredReasoningAndTheStoppedBadge() {
        val message = AgentMessage.assistant("", reasoning =
            AgentReasoning("anthropic", "claude-x",
                listOf(AgentReasoningBlock("Read the parser before editing.", "sig"))),
            interrupted = true)
        val restored = com.kaiser.rivet.storage.AgentSessionCodec.decode(
            com.kaiser.rivet.storage.AgentSessionCodec.encode(listOf(message)).value).single()

        compose.setContent { MessageRow(restored, messageKey = 1) }

        compose.onNodeWithText("Think · stopped").assertIsDisplayed()
        compose.onNodeWithText("Think · stopped").performClick()
        compose.onAllNodesWithText("Read the parser before editing.").assertCountEquals(2)
    }
}
