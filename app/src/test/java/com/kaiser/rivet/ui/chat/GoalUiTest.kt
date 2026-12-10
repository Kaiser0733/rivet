package com.kaiser.rivet.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import com.kaiser.rivet.agent.GoalCreated
import com.kaiser.rivet.agent.GoalDocument
import com.kaiser.rivet.agent.GoalRoundSource
import com.kaiser.rivet.agent.GoalState
import com.kaiser.rivet.ui.RivetTheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w393dp-h780dp")
class GoalUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun goalActionsFollowThePhase() {
        assertEquals(listOf(GoalBarAction.Edit, GoalBarAction.Clear, GoalBarAction.Pause),
            goalBarActions(GoalState.Active))
        assertEquals(listOf(GoalBarAction.Edit, GoalBarAction.Clear, GoalBarAction.Resume),
            goalBarActions(GoalState.Paused))
        for (hidden in listOf(null, GoalState.Done, GoalState.Dropped)) {
            assertEquals(emptyList<GoalBarAction>(), goalBarActions(hidden))
        }
    }

    @Test fun modelBlockerIsVisibleOnTheBarAndReadableInFullWithOneTap() {
        val reason = "Sign in to Kaggle in the browser. " +
            "Open the account menu and check which account owns this project. ".repeat(8) + "Then resume."
        val saved = """{"text":"Train the model","state":"Paused","setOn":"today",
            "pause":{"type":"model","reason":${JsonPrimitive(reason)}}}"""
        val goal = Json { ignoreUnknownKeys = true }.decodeFromString(GoalDocument.serializer(), saved)
        compose.setContent { RivetTheme { GoalBar(goal, true, false, {}, {}, {}, {}, {}) } }
        compose.onNodeWithText("Agent paused").assertExists()
        val compact = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(reason).assertDoesNotExist()
        compose.onNodeWithText("Sign in to Kaggle", substring = true, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(compact) }
        assertTrue(compact.single().lineCount <= 2)
        assertTrue(compact.single().layoutInput.text.text.endsWith("…"))
        compose.onNodeWithText("Sign in to Kaggle", substring = true).performClick()
        compose.onNodeWithText("Why the agent paused").assertExists()
        compose.onNodeWithContentDescription("Goal objective").assertExists()
        val full = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(reason).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(full) }
        assertFalse(full.single().isLineEllipsized(full.single().lineCount - 1))
        assertEquals(reason.length, full.single().getLineEnd(full.single().lineCount - 1))
    }

    @Test fun userPauseIsDistinctAndResumeStillUsesTheExistingAction() {
        val initial = GoalDocument.newGoal("Train the model", "session")
        val goal = mutableStateOf(initial.withState(GoalState.Paused, "session"))
        compose.setContent {
            RivetTheme {
                GoalBar(goal.value, true, false, {}, { goal.value = goal.value.withState(GoalState.Active, "session") },
                    {}, {}, {})
            }
        }
        compose.onNodeWithText("Paused by you").assertExists()
        compose.onNodeWithText("Agent paused").assertDoesNotExist()
        compose.onNodeWithContentDescription("Resume goal").performClick()
        compose.onNodeWithText("Ongoing goal").assertExists()
        compose.onNodeWithText("Paused by you").assertDoesNotExist()
    }

    @Test fun replacingTheGoalClosesItsInlineEditor() {
        val initial = GoalDocument.newGoal("Ship the docs", "session")
        val goal = mutableStateOf(initial)
        val ready = mutableStateOf(false)
        var edited: String? = null
        compose.setContent {
            RivetTheme {
                GoalBar(goal.value, ready.value, false, {}, {}, { edited = it }, {}, {})
            }
        }
        compose.onNodeWithContentDescription("Pause goal").assertIsNotEnabled()
        compose.runOnIdle { ready.value = true }
        compose.onNodeWithContentDescription("Edit goal").performClick()
        compose.onNodeWithContentDescription("Goal objective").performTextReplacement("Draft")
        compose.runOnIdle { goal.value = GoalDocument.newGoal("Ship the docs", "session") }
        compose.onNodeWithContentDescription("Save goal").assertDoesNotExist()
        compose.onNodeWithContentDescription("Edit goal").performClick()
        compose.onNodeWithContentDescription("Goal objective").performTextReplacement("Verify the docs")
        compose.onNodeWithContentDescription("Save goal").performClick()
        compose.runOnIdle { assertEquals("Verify the docs", edited) }

        compose.runOnIdle { goal.value = goal.value.copy(state = GoalState.Paused) }
        compose.onNodeWithContentDescription("Resume goal").assertExists()
        compose.onNodeWithContentDescription("Pause goal").assertDoesNotExist()
        compose.runOnIdle { goal.value = goal.value.copy(state = GoalState.Done) }
        compose.onNodeWithContentDescription("Resume goal").assertDoesNotExist()
        compose.onNodeWithContentDescription("Pause goal").assertDoesNotExist()
        compose.onNodeWithContentDescription("Edit goal").assertDoesNotExist()
        compose.onNodeWithContentDescription("Clear goal").assertDoesNotExist()
        compose.onNodeWithText("Ongoing goal").assertDoesNotExist()
    }

    @Test fun aSaveThatDoesNotChangeTheGoalKeepsTheEditorOpen() {
        val goal = GoalDocument.newGoal("Ship the docs", "session")
        var attempts = 0
        compose.setContent {
            RivetTheme {
                GoalBar(goal, true, false, {}, {}, { attempts++ }, {}, {})
            }
        }
        compose.onNodeWithContentDescription("Edit goal").performClick()
        compose.onNodeWithContentDescription("Goal objective").performTextReplacement("Stale text")
        compose.onNodeWithContentDescription("Save goal").performClick()
        compose.runOnIdle { assertEquals(1, attempts) }
        compose.onNodeWithContentDescription("Goal objective").assertExists()
    }

    @Test fun aProjectSwitchHidesTheOldProjectBar() {
        val goal = GoalDocument.newGoal("Ship the docs", "session")
            .copy(workspaceId = "content://test/tree/project-a")
        assertSame(goal, goalForBar(goal, false, "content://test/tree/project-a"))
        assertNull(goalForBar(goal, false, "content://test/tree/project-b"))
        assertNull(goalForBar(goal, true, "content://test/tree/project-a"))

        val sessionGoal = GoalDocument.newGoal("Ship the docs", "session")
        assertSame(sessionGoal, goalForBar(sessionGoal, false, "content://test/tree/project-b"))
    }

    @Test fun createdGoalAndRoundHaveSeparateCompactRows() {
        compose.setContent {
            RivetTheme {
                Column {
                    GoalCreatedCard(GoalCreated("Ship the docs", 12))
                    GoalRoundRow(GoalRoundSource(1, 12, 1_765_191_600_000L), 1)
                }
            }
        }
        compose.onNodeWithText("Goal created").assertExists()
        compose.onNodeWithText("Rounds: 0/12").assertExists()
        compose.onNodeWithText("Round 1/12").assertDoesNotExist()
        compose.onNodeWithText("Continuing goal").performClick()
        compose.onNodeWithText("Round 1/12").assertExists()
        compose.onNodeWithText("Continuing goal").performClick()
        compose.onNodeWithText("Round 1/12").assertDoesNotExist()
    }
}
