package com.kaiser.rivet.ui.chess

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chess.ChessFixture
import com.kaiser.rivet.chess.moveResponse
import com.kaiser.rivet.chess.startChessLoopback
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderHeader
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.providerClient
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionModelSelection
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ConcurrentChessTest {
    @Before fun setup() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun cleanup() = Dispatchers.resetMain()

    @Test fun stoppingOneOfTwoOpenSocketsNeverStopsOrReplaysTheOther() = runBlocking<Unit> {
        ChessFixture().use { fixture ->
            MockWebServer().use { taskApi ->
                val releaseChat = CountDownLatch(1)
                val firstMove = CountDownLatch(1)
                val secondMove = CountDownLatch(1)
                val gameArrivals = AtomicInteger()
                taskApi.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        releaseChat.await(25, TimeUnit.SECONDS)
                        return moveResponse("Late task answer")
                    }
                }
                fixture.server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val latch = if (gameArrivals.incrementAndGet() == 1) firstMove else secondMove
                        latch.await(25, TimeUnit.SECONDS)
                        return moveResponse()
                    }
                }
                val app = RuntimeEnvironment.getApplication()
                val route = ProviderConfig("task", ProviderType.OpenAiCompatible, "Task", taskApi.startChessLoopback(),
                    "chat-one", headers = listOf(ProviderHeader("X-Account", "chat-only-header")),
                    rememberedModels = mapOf("chat-two" to ModelInfo("chat-two", "Other")))
                fixture.save()
                fixture.store.save(route)
                assertTrue(fixture.secrets.saveApiKey(route.id, "chat-only-key"))
                fixture.store.setActive(route.id)
                val sessions = CodingSessions(app)
                val other = checkNotNull(sessions.create(null).id)
                val owner = checkNotNull(sessions.create(null).id)
                for (id in listOf(owner, other)) {
                    sessions.clearAutoTitle(id)
                    sessions.setModelSelection(id, SessionModelSelection(route.id, route.model))
                }
                val vm = ChatViewModel(app, sessions, fixture.source, ::providerClient)
                val saved = SavedStateHandle()
                val board = ChessViewModel(saved, fixture.api)
                val reopened by lazy { ChessViewModel(saved, fixture.api) }
                suspend fun select(game: ChessViewModel) {
                    game.open()
                    val ready = game.state.first { !it.busy }
                    game.choose(ready.accounts.single { it.pin.providerId == "game" }, "demo")
                    checkNotNull(game.state.first { !it.busy }.opponent)
                }
                fun request(server: MockWebServer) = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                fun verifyMove() {
                    val post = request(fixture.server)
                    assertEquals("stored-header", post.getHeader("X-Account"))
                    assertEquals("Bearer fixture-key", post.getHeader("Authorization"))
                    val json = post.body.readUtf8()
                    assertTrue("chess_position" in json && "Legal:" in json)
                    assertFalse(listOf("chat-only", "NOTEBOOK", "chat-one", "chat-two", "run_command").any { it in json })
                }
                try {
                    withTimeout(25_000) {
                        vm.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == owner }
                        assertTrue(vm.send("Keep NOTEBOOK in this task."))
                        val chatPost = request(taskApi)
                        assertEquals("Bearer chat-only-key", chatPost.getHeader("Authorization"))
                        assertEquals("chat-only-header", chatPost.getHeader("X-Account"))
                        val task = chatPost.body.readUtf8()
                        assertTrue("NOTEBOOK" in task && "chat-one" in task)
                        assertFalse("fixture-key" in task || "FEN:" in task)
                        val usage = sessions.usage(owner)

                        select(board)
                        board.tap(12)
                        board.tap(28)
                        val review = board.state.first { it.asking }
                        board.ask(review) { true }
                        board.ask(review) { true }
                        verifyMove()
                        board.stop()
                        firstMove.countDown()
                        assertTrue(vm.uiState.value.streaming)
                        assertEquals(usage, sessions.usage(owner))
                        board.viewModelScope.coroutineContext[Job]?.cancelAndJoin()

                        select(reopened)
                        val retry = reopened.state.first { it.canAsk }
                        assertEquals(1, retry.board.attempts)
                        assertEquals(1, fixture.server.requestCount)
                        reopened.ask(retry) { true }
                        verifyMove()
                        vm.resumeSession(other)
                        vm.uiState.first { it.currentSessionId == other && !it.projectLoading && it.ready }
                        val changed = SessionModelSelection(route.id, "chat-two")
                        vm.setSessionModel(other, changed)
                        while (sessions.modelSelection(other) != changed) delay(5)
                        vm.resumeSession(owner)
                        vm.uiState.first { it.currentSessionId == owner && it.streaming }
                        assertEquals(route.model, vm.uiState.value.modelSelection?.modelId)
                        vm.stop()
                        while (vm.runRegistry.hasActiveRuns()) delay(5)
                        assertTrue(reopened.state.value.asking)
                        releaseChat.countDown()
                        secondMove.countDown()
                        val done = reopened.state.first { !it.busy }
                        assertEquals(listOf("e2e4", "e7e5"), done.board.game.moves.map { it.uci })
                        assertEquals(2, done.board.requests)
                        assertEquals(1, taskApi.requestCount)
                        assertEquals(2, fixture.server.requestCount)
                        assertEquals(route.id, fixture.store.activeIdSnapshot())
                        val fresh = CodingSessions(app)
                        assertEquals(changed, fresh.modelSelection(other))
                        assertEquals(route.model, fresh.modelSelection(owner)?.modelId)
                        val rows = fresh.load(owner).messages
                        assertEquals(1, rows.count { "NOTEBOOK" in it.text })
                        assertFalse(rows.any { it.text == "Late task answer" || "e7e5" in it.text })
                        assertFalse(fresh.load(other).messages.any { "NOTEBOOK" in it.text })
                    }
                } finally {
                    releaseChat.countDown()
                    firstMove.countDown()
                    secondMove.countDown()
                    listOf(board.viewModelScope, reopened.viewModelScope, vm.viewModelScope, vm.runRegistry.scope)
                        .forEach { it.coroutineContext[Job]?.cancelAndJoin() }
                }
            }
        }
    }
}
