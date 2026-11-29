package com.kaiser.rivet.ui.chat

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.ActivityOutcome
import com.kaiser.rivet.agent.AgentActivityOperation
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.RunPhase
import com.kaiser.rivet.browser.BrowserSession
import com.kaiser.rivet.chat.ChatUiState
import com.kaiser.rivet.subagent.WorkerRecord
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
class TranscriptWorkerFoldTest {
    @get:Rule val compose = createComposeRule()

    @Test fun workerModelAndCostWrapWithoutClipping() {
        val detail = "DeepSeek Reasoning Model · 16k · unknown price"
        compose.setContent {
            Box(Modifier.width(180.dp)) {
                ActivityOperationRow(AgentActivityOperation(
                    "work", "Worker", detail, ActivityOutcome.Completed, toolName = "spawn_subagent",
                ))
            }
        }
        val layout = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(detail).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
        val text = layout.single()
        val lastLine = text.lineCount - 1
        val minimumDetailWidth = with(compose.density) { 160.dp.roundToPx() }
        assertTrue("model details have only ${text.layoutInput.constraints.maxWidth}px in a 180dp row",
            text.layoutInput.constraints.maxWidth >= minimumDetailWidth)
        assertFalse("the model line was ellipsized", text.isLineEllipsized(lastLine))
        assertEquals("part of the model line was clipped", detail.length, text.getLineEnd(lastLine, visibleEnd = true))
    }

    @Test fun finishedWorkerIsTappableAndExpandedStateSurvivesRestore() {
        val app = RuntimeEnvironment.getApplication()
        val browser = BrowserSession(app, models = null)
        val worker = WorkerRecord("worker", "run", "chat", "project", "Inspect docs", "",
            configId = "cloud", model = "m", modelLabel = "Example model", state = RunPhase.Done)
        val messages = listOf(
            AgentMessage.user("Inspect the project"),
            AgentMessage.assistant("", listOf(AgentToolCall("spawn", "spawn_subagent", """{"job":"Inspect docs"}"""))),
            AgentMessage.tools(listOf(AgentToolResult("spawn", "spawn_subagent", """{"worker_id":"worker","state":"done"}"""))),
            AgentMessage.assistant("Done"),
        )
        val state = ChatUiState(messages = messages, turnDurationsMs = mapOf(0 to 57_000))
        val restore = StateRestorationTester(compose)
        var selected: String? = null
        restore.setContent {
            CompositionLocalProvider(LocalOpenTranscriptWorker provides { selected = it }) {
                MessageList(state, onDismissError = {}, onOpenSettings = {}, onRetryProjectChanges = {},
                    onDiscardProjectChanges = {}, onRetryInterruptedTurn = {}, onDismissInterruptedTurn = {},
                    onAttachGoal = {}, onRetryTurn = {}, onChooseReasoning = {}, onOpenPreview = {},
                    missingFiles = emptySet(), browser = browser, modifier = Modifier.size(380.dp, 620.dp),
                    workers = listOf(worker))
            }
        }
        compose.onNodeWithText("Completed in ", substring = true).performClick()
        compose.onNodeWithText("Coordinated subagents", substring = true).performClick()
        compose.onNodeWithText("Inspect docs").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals("worker", selected) }
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Inspect docs").assertIsDisplayed()
    }
}
