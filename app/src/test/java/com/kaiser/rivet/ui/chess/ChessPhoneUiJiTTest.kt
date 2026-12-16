package com.kaiser.rivet.ui.chess

import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chess.ChessFixture
import com.kaiser.rivet.chess.moveResponse
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.ui.RivetTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
class ChessPhoneUiJiTTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pickerOmitsConnectionMetadataAndSelectsTheExactDuplicate() = openChess(two = true) { fixture, model ->
        val (first, second) = model.state.value.accounts
        compose.onNode(hasText("Chess API · 1") and hasClickAction()).assertIsDisplayed()
        compose.onNode(hasText("Chess API · 2") and hasClickAction()).performClick()
        compose.onNodeWithText(first.pin.transportFingerprint.take(6), substring = true).assertDoesNotExist()
        compose.onNodeWithText(second.pin.transportFingerprint.take(6), substring = true).assertDoesNotExist()
        compose.onNodeWithText("127.0.0.1", substring = true).assertDoesNotExist()
        compose.onNode(hasText("Demo · 1") and hasClickAction()).performScrollTo().performClick()
        awaitUi { model.state.value.opponent != null }
        assertEquals(second.pin.copy(modelId = "first/demo"), model.state.value.opponent?.route)
        assertEquals(0, fixture.server.requestCount)
    }

    @Test fun pickingOnceStartsExactlyOneReplyAfterWhiteMoves() = openChess { fixture, model ->
        fixture.server.enqueue(moveResponse())
        compose.onNodeWithText("automatically", substring = true).assertIsDisplayed()
        selectFixture()
        awaitUi { model.state.value.opponent != null }
        assertEquals(0, fixture.server.requestCount)
        whiteMove()
        compose.onNodeWithText("Ask for one move").assertDoesNotExist()
        compose.onNodeWithText("output tokens", substring = true).assertDoesNotExist()
        awaitUi { model.state.value.board.game.moves.size == 2 }
        compose.onNodeWithContentDescription("e5 · Black pawn").assertIsDisplayed()
        assertEquals(1, fixture.server.requestCount)
    }

    @Test fun largerTextLeavesTheBoardAndControlsReachable() = openChess(large = true) { fixture, model ->
        selectFixture()
        awaitUi { model.state.value.opponent != null }
        compose.onNodeWithText("White to move").assertIsDisplayed()
        compose.onNodeWithText("You").assertIsDisplayed()
        val bounds = compose.onNodeWithTag("chess.board").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(bounds.width, bounds.height, 1f)
        assertTrue(bounds.width > 0)
        compose.onNodeWithContentDescription("a8 · Black rook").assertIsDisplayed()
        compose.onNodeWithContentDescription("h1 · White rook").assertIsDisplayed()
        compose.onNodeWithContentDescription("Move list").performClick()
        compose.onNodeWithText("Play your first move as White.").assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithContentDescription("Game options").performClick()
        compose.onNodeWithText("Position").performClick()
        compose.onNodeWithText("Legal:", substring = true).performScrollTo().assertIsDisplayed()
        assertEquals(0, fixture.server.requestCount)
    }

    @Test fun switchStopsThePreviousTurnWithoutSendingItTwice() = openChess { fixture, model ->
        selectFixture()
        awaitUi { model.state.value.opponent != null }
        fixture.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        whiteMove()
        awaitUi { fixture.server.requestCount == 1 }
        compose.onNodeWithText("Thinking · ", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Game options").performClick()
        compose.onNodeWithText("Switch opponent").assertIsEnabled().performClick()
        awaitUi { !model.state.value.busy && model.state.value.opponent == null }
        selectFixture()
        awaitUi { model.state.value.canAsk }
        compose.onNodeWithContentDescription("e4 · White pawn").assertIsDisplayed()
        compose.onNodeWithText("Retry").assertIsDisplayed()
        assertEquals(1, fixture.server.requestCount)
    }

    @Test fun cancelStopsTheClockAndLeavesTheMoveInPlace() = openChess { fixture, model ->
        selectFixture()
        awaitUi { model.state.value.opponent != null }
        fixture.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        whiteMove()
        awaitUi { fixture.server.requestCount == 1 }
        compose.onNodeWithText("Cancel").performClick()
        awaitUi { model.state.value.canAsk }
        compose.onNodeWithText("Thinking · ", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("e4 · White pawn").assertIsDisplayed()
        compose.onNodeWithText("Retry").assertIsDisplayed()
        assertEquals(1, fixture.server.requestCount)
    }

    private fun whiteMove() {
        compose.onNodeWithContentDescription("e2 · White pawn").performClick()
        compose.onNodeWithContentDescription("e4 · empty").performClick()
    }

    private fun awaitUi(ready: () -> Boolean) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        ready()
    }

    private fun selectFixture() {
        compose.onNode(hasText("Chess API", substring = true) and hasClickAction()).performClick()
        compose.onNode(hasText("demo", ignoreCase = true) and hasClickAction()).performScrollTo().performClick()
    }

    private fun openChess(two: Boolean = false, large: Boolean = false,
                          check: (ChessFixture, ChessViewModel) -> Unit) = ChessFixture().use { fixture ->
        runBlocking {
            val config = if (two) fixture.config.copy(model = "first/demo",
                rememberedModels = mapOf("second/demo" to ModelInfo("second/demo", "demo"))) else fixture.config
            fixture.save(config)
            if (two) fixture.save(config.copy(id = "other"))
        }
        val model = ChessViewModel(SavedStateHandle(), fixture.api)
        try {
            compose.setContent {
                RivetTheme {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density,
                        if (large) 1.5f else 1f)) {
                        ChessScreen(model, running = false, approval = false, canSend = { true },
                            onChat = {}, onBack = {})
                    }
                }
            }
            awaitUi {
                compose.waitForIdle()
                model.state.value.accounts.size == if (two) 2 else 1
            }
            check(fixture, model)
        } finally {
            model.stop()
            model.viewModelScope.coroutineContext[Job]!!.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
