package com.kaiser.rivet.ui.chess

import android.os.Looper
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
class ChessScreenTest {
    @get:Rule val compose = createComposeRule()

    private val visible = mutableStateOf(true)
    private val approval = mutableStateOf(false)
    private fun label(text: String) = compose.onNodeWithText(text, substring = true)
    private fun tap(text: String) = label(text).assertIsDisplayed().performClick()
    private fun square(text: String) = compose.onNodeWithContentDescription(text)
    private fun menu() = square("Game options").performClick()
    private fun play() {
        square("e2 · White pawn").performClick()
        square("e4 · empty").performClick()
    }

    private fun awaitUi(ready: () -> Boolean) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            ready()
        }
    }

    private fun withGame(block: (ChessFixture, ChessViewModel) -> Unit) {
        ChessFixture().use { fixture ->
            runBlocking { fixture.save() }
            val model = ChessViewModel(SavedStateHandle(), fixture.api, timeout = 30_000)
            try {
                compose.setContent {
                    if (visible.value) RivetTheme {
                        ChessScreen(model, running = true, approval = approval.value, canSend = { !approval.value },
                            onChat = { visible.value = false }, onBack = { visible.value = false })
                    }
                }
                awaitUi { model.state.value.accounts.isNotEmpty() }
                tap("Chess API")
                label("Demo").performScrollTo().performClick()
                awaitUi { model.state.value.opponent != null }
                assertEquals(0, fixture.server.requestCount)
                block(fixture, model)
            } finally {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
                runBlocking { model.viewModelScope.coroutineContext[Job]!!.cancelAndJoin() }
            }
        }
    }

    @Test fun inspectLocallyThenPlayAndReopenWithoutSendingAgain() = withGame { f, model ->
        menu()
        tap("Position")
        for (line in listOf("FEN:", "Legal:", "Captures:", "Threats:")) {
            label(line).performScrollTo().assertIsDisplayed()
        }
        assertEquals(0, f.server.requestCount)
        tap("Done")
        f.server.enqueue(moveResponse())
        play()
        awaitUi { model.state.value.board.game.moves.size == 2 }
        square("e5 · Black pawn").assertIsDisplayed()
        tap("Return to task")
        compose.waitForIdle()
        compose.runOnIdle { visible.value = true }
        square("e5 · Black pawn").assertIsDisplayed()
        assertEquals(1, f.server.requestCount)
        menu()
        tap("New game")
        tap("Start over")
        square("e2 · White pawn").assertIsDisplayed()
        assertEquals(1, f.server.requestCount)
    }

    @Test fun approvalPausesTheGameAndDoesNotPostOnReturn() = withGame { f, model ->
        f.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        play()
        awaitUi { f.server.requestCount == 1 }
        compose.runOnIdle { approval.value = true }
        awaitUi { !model.state.value.busy }
        tap("Review approval")
        compose.waitForIdle()
        compose.runOnIdle { approval.value = false; visible.value = true }
        label("Retry").assertIsDisplayed()
        assertTrue(model.state.value.canAsk)
        assertEquals(1, model.state.value.board.attempts)
        assertEquals(1, f.server.requestCount)
    }

    @Test fun timeoutKeepsThePositionAndRetryPlaysOnce() = withGame { f, model ->
        f.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        play()
        awaitUi { f.server.requestCount == 1 }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        awaitUi { model.state.value.canAsk }
        label("timed out").assertIsDisplayed()
        square("e4 · White pawn").assertIsDisplayed()
        f.server.enqueue(moveResponse())
        tap("Retry")
        awaitUi { model.state.value.board.game.moves.size == 2 }
        assertEquals(listOf("e2e4", "e7e5"), model.state.value.board.game.moves.map { it.uci })
        assertEquals(2, f.server.requestCount)
    }

    @Test fun resignClosesTheGameAndNewGameClearsItsResult() = withGame { f, model ->
        menu()
        tap("Resign")
        compose.onNodeWithText("Resign").performClick()
        awaitUi { !model.state.value.playing }
        label("resigned").assertIsDisplayed()
        tap("New game")
        tap("Start over")
        label("White to move").assertIsDisplayed()
        assertEquals(0, f.server.requestCount)
    }
}
