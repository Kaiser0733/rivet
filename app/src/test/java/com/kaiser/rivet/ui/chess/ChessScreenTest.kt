package com.kaiser.rivet.ui.chess

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chess.ChessFixture
import com.kaiser.rivet.chess.moveResponse
import com.kaiser.rivet.ui.RivetTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
class ChessScreenTest {
    @get:Rule val compose = createComposeRule()

    private val visible = mutableStateOf(true)
    private val approval = mutableStateOf(false)

    private fun label(text: String) = compose.onNodeWithText(text, substring = true)
    private fun tap(text: String) = label(text).performScrollTo().performClick()
    private fun square(text: String) = compose.onNodeWithContentDescription(text)

    private fun awaitUi(ready: () -> Boolean) {
        compose.waitUntil(10_000) {
            compose.waitForIdle()
            ready()
        }
    }

    private fun withGame(block: (ChessFixture, ChessViewModel) -> Unit) {
        ChessFixture().use { fixture ->
            runBlocking { fixture.save() }
            val model = ChessViewModel(SavedStateHandle(), fixture.api)
            try {
                compose.setContent {
                    if (visible.value) RivetTheme {
                        ChessScreen(model, running = true, approval = approval.value, canSend = { !approval.value },
                            onChat = { visible.value = false }, onBack = { visible.value = false })
                    }
                }
                awaitUi { model.state.value.accounts.isNotEmpty() }
                tap("Chess API ·")
                tap("demo")
                awaitUi { model.state.value.opponent != null }
                square("e2 · White pawn").performScrollTo().performClick()
                square("e4 · empty").performClick()
                awaitUi { model.state.value.canAsk }
                label("Price unknown").performScrollTo().assertIsDisplayed()
                assertEquals(0, fixture.server.requestCount)
                block(fixture, model)
            } finally {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
                runBlocking { model.viewModelScope.coroutineContext[Job]!!.cancelAndJoin() }
            }
        }
    }

    @Test fun localBoardCommandsAndModelRequestNeverTriggerAnUnconfirmedPost() = withGame { f, model ->
        tap("Position")
        label("FEN:").performScrollTo().assertIsDisplayed()
        label("Legal:").performScrollTo().assertIsDisplayed()
        label("Captures:").performScrollTo().assertIsDisplayed()
        label("Threats:").performScrollTo().assertIsDisplayed()
        assertEquals(0, f.server.requestCount)
        f.server.enqueue(moveResponse("?threats"))
        tap("Ask for one move")
        awaitUi { !model.state.value.busy && model.state.value.board.attempts == 1 }
        assertEquals(1, f.server.requestCount)
        assertEquals(1, model.state.value.board.game.moves.size)
        f.server.enqueue(moveResponse())
        tap("Send threats")
        awaitUi { model.state.value.board.game.moves.size == 2 }
        assertEquals(2, f.server.requestCount)
        assertTrue(f.server.takeRequest().body.readUtf8().contains("Threats:"))
        assertTrue(f.server.takeRequest().body.readUtf8().contains("?threats:"))
    }

    @Test fun onlyAnExplicitApiMovePostsAndReopeningPreservesTheBoard() = withGame { f, model ->
        f.server.enqueue(moveResponse())
        tap("Ask for one move")
        awaitUi { model.state.value.board.game.moves.size == 2 }
        square("e5 · Black pawn").performScrollTo().assertIsDisplayed()
        label("Return to task").performClick()
        compose.waitForIdle()
        compose.runOnIdle { visible.value = true }
        square("e5 · Black pawn").assertIsDisplayed()
        assertEquals(1, f.server.requestCount)
        tap("New game")
        label("Start over").performClick()
        square("e2 · White pawn").assertIsDisplayed()
        assertEquals(1, f.server.requestCount)
    }

    @Test fun approvalCancelsOnlyTheGameAndRequiresAnotherTapAfterReturning() = withGame { f, model ->
        f.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        tap("Ask for one move")
        awaitUi { f.server.requestCount == 1 }
        compose.runOnIdle { approval.value = true }
        awaitUi { !model.state.value.busy }
        label("Review approval").performClick()
        compose.waitForIdle()
        compose.runOnIdle { approval.value = false; visible.value = true }
        label("Retry once").performScrollTo().assertIsDisplayed()
        assertTrue(model.state.value.canAsk)
        assertEquals(1, model.state.value.board.attempts)
        assertEquals(1, f.server.requestCount)
    }
}
