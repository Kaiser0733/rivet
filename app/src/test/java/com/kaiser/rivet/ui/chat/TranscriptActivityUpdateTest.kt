package com.kaiser.rivet.ui.chat

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.kaiser.rivet.agent.AgentMessage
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
class TranscriptActivityUpdateTest {
    @get:Rule val compose = createComposeRule()

    @Test fun reopenedTurnShowsExpiredApprovalWithoutExpandingTools() {
        val app: Application = RuntimeEnvironment.getApplication()
        val browser = BrowserSession(app, models = null)
        val command = AgentToolCall("cmd", "run_command", """{"command":"python --version"}""")
        val receipt = AgentToolResult(command.id, command.name, """{"error":"approval_expired"}""", error = true)
        val messages = listOf(AgentMessage.user("Check Python"), AgentMessage.assistant("", listOf(command)),
            AgentMessage.tools(listOf(receipt)), AgentMessage.assistant("Want me to try again?"))
        val state = ChatUiState(messages = messages, turnDurationsMs = mapOf(0 to 312_000L))
        compose.setContent {
            MessageList(state, onDismissError = {}, onOpenSettings = {}, onRetryProjectChanges = {},
                onDiscardProjectChanges = {}, onRetryInterruptedTurn = {}, onDismissInterruptedTurn = {},
                onRetryTurn = {}, onChooseReasoning = {}, onOpenPreview = {}, missingFiles = emptySet(), browser = browser)
        }
        compose.onNodeWithText("Want me to try again?").assertExists()
        compose.onNodeWithText("Approval expired · command not run").assertExists()
        compose.onNodeWithText("Completed in 5m12s").assertDoesNotExist()
    }

    @Test fun arrivingAnswerDoesNotReadAnEarlierToolsReceiptAgain() {
        val app: Application = RuntimeEnvironment.getApplication()
        val browser = BrowserSession(app, models = null)
        val read = AgentToolCall("r", "read_file", """{"path":"script.kt"}""")
        val receipt = AgentToolResult(read.id, read.name, "{}")
        var reads = 0
        val tracked = object : AbstractList<AgentToolResult>() {
            override val size = 1
            override fun get(index: Int): AgentToolResult {
                check(index == 0)
                reads++
                return receipt
            }
        }
        val messages = listOf(AgentMessage.user("Inspect the file"), AgentMessage.assistant("", listOf(read)),
            AgentMessage.tools(tracked))
        val state = mutableStateOf(ChatUiState(messages = messages))
        compose.setContent {
            MessageList(state.value, onDismissError = {}, onOpenSettings = {}, onRetryProjectChanges = {},
                onDiscardProjectChanges = {}, onRetryInterruptedTurn = {}, onDismissInterruptedTurn = {},
                onRetryTurn = {}, onChooseReasoning = {}, onOpenPreview = {}, missingFiles = emptySet(), browser = browser)
        }
        compose.runOnIdle {
            assertTrue("First projection didn't read the receipt", reads > 0)
            reads = 0
            state.value = state.value.copy(messages = messages + AgentMessage.assistant("Found the file"))
        }
        compose.onNodeWithText("Found the file").assertExists()
        compose.runOnIdle { assertEquals("Looked up a completed tool's receipt again", 0, reads) }
    }
}
