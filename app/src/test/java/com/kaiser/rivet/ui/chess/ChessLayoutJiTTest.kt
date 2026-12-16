package com.kaiser.rivet.ui.chess

import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chess.ChessFixture
import com.kaiser.rivet.ui.RivetTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [28], qualifiers = "w900dp-h900dp-mdpi")
class ChessLayoutJiTTest {
    @get:Rule val compose = createComposeRule()

    private fun waitFor(ready: () -> Boolean) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        ready()
    }

    @Test fun aRestoredBoardCanShowAHistoryNoticeOnWhitesTurnWithoutPosting() {
        ChessFixture().use { f ->
            val opponent = runBlocking { f.save(); f.select() }
            val model = ChessViewModel(SavedStateHandle(), f.api)
            val notice = "Board restored. The model history starts fresh."
            val state = ChessState(opponent = opponent, accounts = runBlocking { f.api.accounts() },
                notice = notice)
            try {
                compose.setContent {
                    RivetTheme {
                        Box(Modifier.requiredSize(360.dp, 750.dp)) {
                            ChessMatch(state, opponent, model, "Back to chat", false, {}, {})
                        }
                    }
                }
                compose.onNodeWithText("White to move").assertIsDisplayed()
                compose.onNodeWithText(notice).assertIsDisplayed()
                compose.onNodeWithText("Retry").assertDoesNotExist()
                assertEquals(0, f.server.requestCount)
            } finally {
                model.viewModelScope.coroutineContext[Job]?.cancel()
            }
        }
    }

    @Test fun resizeKeepsTheSameThinkingTurnAndBoardAcrossBothLayouts() {
        ChessFixture().use { f ->
            runBlocking { f.save() }
            val model = ChessViewModel(SavedStateHandle(), f.api)
            val wide = mutableStateOf(false)
            try {
                compose.setContent {
                    RivetTheme {
                        Box(if (wide.value) Modifier.requiredSize(750.dp, 360.dp)
                            else Modifier.requiredSize(360.dp, 750.dp)) {
                            ChessScreen(model, false, false, { true }, {}, {})
                        }
                    }
                }
                waitFor { model.state.value.accounts.isNotEmpty() }
                compose.onNodeWithText("Chess API", substring = true).performClick()
                compose.onNodeWithText("Demo", ignoreCase = true).performClick()
                waitFor { model.state.value.opponent != null }
                val opening = compose.onNodeWithTag("chess.board").fetchSemanticsNode().boundsInRoot
                f.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
                compose.onNodeWithContentDescription("e2 · White pawn").performClick()
                compose.onNodeWithContentDescription("e4 · empty").performClick()
                waitFor { f.server.requestCount == 1 }
                val fen = model.state.value.board.game.position.fen
                for (landscape in listOf(false, true, false)) {
                    compose.runOnIdle { wide.value = landscape }
                    val board = compose.onNodeWithTag("chess.board").assertIsDisplayed().fetchSemanticsNode()
                    if (!landscape) assertEquals(opening, board.boundsInRoot)
                    assertEquals(360f, board.boundsInRoot.width, 1f)
                    assertEquals(360f, board.boundsInRoot.height, 1f)
                    compose.onNodeWithText("Cancel").assertIsDisplayed()
                    compose.onNodeWithContentDescription("e4 · White pawn").assertIsDisplayed()
                    assertEquals(fen, model.state.value.board.game.position.fen)
                    assertEquals(1, f.server.requestCount)
                }
            } finally {
                model.stop()
                model.viewModelScope.coroutineContext[Job]?.cancel()
            }
        }
    }
}
