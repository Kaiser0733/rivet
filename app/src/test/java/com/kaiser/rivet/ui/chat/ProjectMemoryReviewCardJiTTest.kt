package com.kaiser.rivet.ui.chat

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.kaiser.rivet.chat.MemoryReviewDecision
import com.kaiser.rivet.chat.ProjectMemoryReviewActions
import com.kaiser.rivet.storage.MemoryReviewStatus
import com.kaiser.rivet.storage.ProjectMemoryReview
import com.kaiser.rivet.ui.RivetTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h720dp-port-night-mdpi")
class ProjectMemoryReviewCardJiTTest {
    @get:Rule val compose = createComposeRule()

    @Test fun inlineActionsReviewExactNoteAndRouteDiscardOrRetry() {
        val first = ProjectMemoryReview("memo", "fixture", "Chess training", 1, "binding", null,
            "Run evaluation after training completes.")
        val second = first.copy(id = "memo-two", fact = "Keep the 118M run.")
        val rows = mutableStateOf(listOf(first, second))
        val calls = mutableListOf<Pair<String, MemoryReviewDecision>>()
        compose.setContent {
            RivetTheme {
                ProjectMemoryReviewCard(rows.value, canApply = true) { item, decision ->
                    calls += item.id to decision
                    if (decision == MemoryReviewDecision.Discard) rows.value = rows.value.drop(1)
                }
            }
        }
        compose.onNodeWithText("Project memory waiting · 2 notes").assertIsDisplayed()
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Add to Chess training:").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithText(second.fact).assertIsDisplayed()
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle {
            rows.value = listOf(second.copy(status = MemoryReviewStatus.Failed,
                reason = ProjectMemoryReviewActions.NOTEBOOK_CHANGED))
        }
        compose.onNodeWithText("Project memory not saved").assertIsDisplayed()
        compose.onNodeWithText("Retry").performClick()
        assertEquals(listOf(first.id to MemoryReviewDecision.Discard, second.id to MemoryReviewDecision.Apply,
            second.id to MemoryReviewDecision.Refresh), calls)
    }
}
