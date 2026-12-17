package com.kaiser.rivet.ui.chess

import android.content.Context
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
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.ui.RivetTheme
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
class ChessTurnBudgetJiTTest {
    @get:Rule val compose = createComposeRule()
    private val visible = mutableStateOf(true)
    private val main get() = shadowOf(Looper.getMainLooper())
    private val store by lazy {
        RuntimeEnvironment.getApplication().getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
    }

    private fun await(ready: () -> Boolean) = compose.waitUntil(10_000) {
        main.idle()
        compose.waitForIdle()
        ready()
    }

    private fun game(apiDefault: Boolean = false, check: (ChessFixture, ChessViewModel) -> Unit) =
        ChessFixture().use { fixture ->
            runBlocking { fixture.save(fixture.config.copy(reasoning = ReasoningLevel.High)) }
            val vm = ChessViewModel(SavedStateHandle(), fixture.api, archive = store)
            try {
                compose.setContent {
                    if (visible.value) RivetTheme {
                        ChessScreen(vm, true, false, { true }, { visible.value = false }, {})
                    }
                }
                await { vm.state.value.accounts.isNotEmpty() }
                compose.onNodeWithText("Chess API", substring = true).performClick()
                if (apiDefault) compose.onNodeWithText("Use API default effort").performScrollTo().performClick()
                compose.onNodeWithText("Demo").performScrollTo().performClick()
                await { vm.state.value.opponent != null }
                check(fixture, vm)
            } finally {
                vm.stop()
                vm.viewModelScope.cancel()
                main.idle()
            }
        }

    private fun e4() {
        compose.onNodeWithContentDescription("e2 · White pawn").performClick()
        compose.onNodeWithContentDescription("e4 · empty").performClick()
    }

    private fun ChessFixture.checkRequest(apiDefault: Boolean) {
        val body = checkNotNull(server.takeRequest(2, SECONDS)).body.readUtf8()
        assertFalse("max_completion_tokens" in body || "max_tokens" in body)
        if (apiDefault) assertFalse("reasoning_effort" in body)
        else assertTrue("\"reasoning_effort\":\"high\"" in body)
    }

    private fun inspect() = MockResponse().setHeader("Content-Type", "application/json").setBody(
        """{"choices":[{"message":{"role":"assistant","tool_calls":[{"type":"function","id":"a","function":{"name":"chess_position","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}"""
    )

    @Test fun productionDeadlineCoversAllRequestsAndRetryStartsOneFreshTurn() = game { f, vm ->
        val release = CountDownLatch(1)
        f.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (f.server.requestCount) {
                1 -> { release.await(15, SECONDS); inspect() }
                2 -> MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                else -> moveResponse()
            }
        }
        try {
            e4()
            await { f.server.requestCount == 1 }
            main.idleFor(Duration.ofSeconds(75))
            assertTrue(vm.state.value.asking)
            release.countDown()
            await { f.server.requestCount == 2 }
            main.idleFor(Duration.ofSeconds(46))
            assertEquals("The request timed out.", vm.state.value.notice)
            compose.onNodeWithText("The request timed out.").assertIsDisplayed()
            compose.onNodeWithContentDescription("e4 · White pawn").assertIsDisplayed()
            assertEquals(2, f.server.requestCount)
            compose.onNodeWithText("Retry").performClick()
            await { vm.state.value.board.game.moves.size == 2 }
            compose.onNodeWithContentDescription("e5 · Black pawn").assertIsDisplayed()
            assertEquals(3, f.server.requestCount)
        } finally {
            release.countDown()
        }
    }

    @Test fun boardInspectionAdvancesTheVisibleRequestCountWithoutAnotherMove() = game { f, vm ->
        f.server.enqueue(inspect())
        f.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        e4()
        await { f.server.requestCount == 2 }
        compose.onNodeWithText("Request 2", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        await { vm.state.value.canAsk }
        compose.onNodeWithText("Request 2", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Retry").assertIsDisplayed()
        assertEquals(2, f.server.requestCount)
    }

    @Test fun leavingAndReturningKeepsOneTurnAndDoesNotPostAgain() = game { f, vm ->
        val release = CountDownLatch(1)
        f.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                release.await(15, SECONDS)
                return moveResponse()
            }
        }
        try {
            e4()
            await { f.server.requestCount == 1 }
            val since = vm.state.value.thinkingSince
            compose.onNodeWithText("Return to task").performClick()
            compose.waitForIdle()
            assertFalse(visible.value)
            assertTrue(vm.state.value.asking)
            compose.runOnIdle { visible.value = true }
            compose.onNodeWithText("Cancel").assertIsDisplayed()
            assertEquals(since, vm.state.value.thinkingSince)
            release.countDown()
            await { vm.state.value.board.game.moves.size == 2 }
            compose.onNodeWithContentDescription("e5 · Black pawn").assertIsDisplayed()
            assertEquals(1, f.server.requestCount)
        } finally {
            release.countDown()
        }
    }

    @Test fun completedMoveWinsOverActivitySnapshotTakenWhileBlackWasThinking() = game { f, vm ->
        f.server.enqueue(moveResponse())
        e4()
        await { vm.state.value.board.game.moves.size == 2 }
        f.checkRequest(apiDefault = false)
        val stale = SavedStateHandle(mapOf("board" to "1:1:e2e4"))
        val reopened = ChessViewModel(stale, f.api, archive = store)
        try {
            reopened.open()
            await { !reopened.state.value.busy }
            assertEquals(listOf("e2e4", "e7e5"), reopened.state.value.board.game.moves.map { it.uci })
            assertEquals("demo", reopened.state.value.opponent?.route?.modelId)
            assertEquals(1, f.server.requestCount)
        } finally {
            reopened.viewModelScope.cancel()
        }
    }

    @Test fun apiDefaultEffortIsOptInForThisOpponentAndSurvivesReopen() = game(apiDefault = true) { f, vm ->
        f.server.enqueue(moveResponse())
        e4()
        await { vm.state.value.board.game.moves.size == 2 }
        f.checkRequest(apiDefault = true)
        val reopened = ChessViewModel(SavedStateHandle(), f.api, archive = store)
        try {
            reopened.open()
            await { !reopened.state.value.busy }
            assertEquals(1, f.server.requestCount)
            f.server.enqueue(moveResponse("b8c6"))
            reopened.tap(6)
            reopened.tap(21)
            await { reopened.state.value.board.game.moves.size == 4 }
            f.checkRequest(apiDefault = true)
            assertEquals(ReasoningLevel.High, runBlocking { f.source.configs().single().reasoning })
        } finally {
            reopened.viewModelScope.cancel()
        }
    }
}
