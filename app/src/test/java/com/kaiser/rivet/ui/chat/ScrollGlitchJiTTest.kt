package com.kaiser.rivet.ui.chat

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentReasoning
import com.kaiser.rivet.agent.AgentReasoningBlock
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.chat.appendTranscript
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.subagent.WorkerSessionStore
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w400dp-h700dp")
class ScrollGlitchJiTTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var vm: ChatViewModel
    private lateinit var id: String
    private lateinit var other: String
    private val list = LazyListState()
    private val arrivals = mutableStateOf(emptyList<AgentMessage>())
    private val rows = monsterTranscript()
    private var olderRequests = 0

    @After fun close() {
        if (::vm.isInitialized) compose.runOnIdle {
            vm.viewModelScope.cancel()
            vm.runRegistry.scope.cancel()
        }
    }

    @Test fun tappingLoadEarlierKeepsTheSameTextAtTheSamePixelAfterTheDatabasePageArrives() {
        open()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        dragTowardOlder()
        check(olderRequests == 0) { "Scrolling up must not auto-load older history" }
        val before = textTop("Move 0")
        assertNotNull("No readable row beside the page boundary", before)
        compose.onNodeWithText("Load earlier messages").performClick()
        check(olderRequests > 0) { "The tap never reached the page boundary" }

        // Deliver the real database page after the tap: the anchor must not move.
        pageIn()
        val after = textTop("Move 0")
        assertEquals("Reading Move 0; after loading the previous 100 events: ${visibleLabels()}", before, after)
    }

    @Test fun streamingBelowTheReaderNeitherEvictsTheirTextNorLeavesAGapAtLatest() {
        open()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(18)
        dragTowardOlder()
        val reading = compose.onAllNodesWithText("Move ", substring = true).fetchSemanticsNodes()
            .first { it.positionInRoot.y > 0f }
        val label = reading.config[SemanticsProperties.Text].single().text
        val before = reading.positionInRoot.y
        compose.runOnIdle {
            arrivals.value = (1..40).map { AgentMessage.assistant("Incoming $it") }
        }
        assertEquals("40 new events below $label: ${visibleLabels()}", before, textTop(label))
        compose.onNodeWithText("Jump to latest").performClick()
        compose.onNodeWithText("Still writing").assertExists()
        compose.runOnIdle { assertFalse("The bottom has a gap", list.canScrollForward) }
    }

    @Test fun reopeningFromHistoryCanReadEveryStoredEventInOrderIncludingIdenticalRows() {
        open()
        pageIn()
        compose.runOnIdle { vm.resumeSession(other) }
        waitFor { vm.uiState.value.currentSessionId == other && vm.uiState.value.ready }
        compose.runOnIdle { vm.resumeSession(id) }
        waitFor { vm.uiState.value.currentSessionId == id && vm.uiState.value.ready }
        var loaded = vm.uiState.value.messages.size
        while (vm.uiState.value.hasOlderMessages) {
            pageIn()
            val next = vm.uiState.value.messages.size
            assertTrue("The reopened list had $loaded events; paging returned $next without retaining the neighbour",
                next > loaded)
            loaded = next
        }
        assertEquals(rows, vm.uiState.value.messages)
    }

    private fun open() {
        val app: Application = RuntimeEnvironment.getApplication()
        val store = CodingSessions(app)
        runBlocking {
            other = requireNotNull(store.create(null).id)
            store.save(listOf(AgentMessage.user("Other conversation")), false, other)
            id = requireNotNull(store.create(null).id)
            store.rename(id, "Chess analysis")
            store.save(rows, false, id)
        }
        compose.runOnUiThread {
            vm = ChatViewModel(app, store, ProviderRuntimeSource { ProviderRuntimeResult.Failure("Offline") },
                clientFactory = { _, _ -> error("A transcript read does not need a model") },
                workerStore = WorkerSessionStore.inMemory())
        }
        waitFor { vm.uiState.value.ready && vm.uiState.value.currentSessionId == id }
        compose.setContent {
            val session = vm.uiState.collectAsState().value
            val events = arrivals.value
            val state = if (events.isEmpty()) session else events.fold(session) { s, event ->
                s.appendTranscript(event)
            }.copy(streaming = true, turnStartedAt = 1L, streamingText = "Still writing")
            key(session.currentSessionId) {
                MessageList(state, onDismissError = {}, onOpenSettings = {}, onRetryProjectChanges = {},
                    onDiscardProjectChanges = {}, onRetryInterruptedTurn = {}, onDismissInterruptedTurn = {},
                    onRetryTurn = {}, onChooseReasoning = {}, onOpenPreview = {}, missingFiles = emptySet(),
                    browser = vm.browser, listState = list, modifier = Modifier.size(340.dp, 360.dp), pageSize = 10_000,
                    onLoadOlder = { olderRequests++ })
            }
        }
        compose.waitForIdle()
    }

    private fun pageIn() {
        val before = vm.uiState.value
        compose.runOnIdle { vm.loadOlderMessages() }
        waitFor { before != vm.uiState.value }
        compose.waitForIdle()
    }

    private fun waitFor(condition: () -> Boolean) = compose.waitUntil(15_000) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    private fun dragTowardOlder() {
        compose.onNode(hasScrollToIndexAction()).performTouchInput {
            down(center)
            repeat(2) {
                advanceEventTime(220)
                moveBy(Offset(0f, 18f))
            }
            advanceEventTime(500)
            up()
        }
        compose.waitForIdle()
    }

    private fun textTop(label: String): Float? =
        compose.onAllNodesWithText(label).fetchSemanticsNodes().singleOrNull()?.positionInRoot?.y

    private fun visibleLabels(): List<String> =
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
            .flatMap { n -> n.config[SemanticsProperties.Text].map { it.text.take(32) } }
}

private fun monsterTranscript() = buildList {
    repeat(24) { turn ->
        add(AgentMessage.user("Opening $turn"))
        add(AgentMessage.assistant("The same answer"))
        add(AgentMessage.assistant("Variation $turn\n" + "knight takes pawn ".repeat(3072),
            reasoning = AgentReasoning("fixture", "chess", listOf(AgentReasoningBlock("Line $turn")))))
    }
    add(AgentMessage.user("Analyse each line"))
    repeat(150) { n ->
        val call = AgentToolCall("c$n", "read_file", """{"path":"line-$n.txt"}""")
        add(AgentMessage.assistant("", listOf(call)))
        add(AgentMessage.tools(listOf(AgentToolResult(call.id, call.name, "knight on f3"))))
    }
    repeat(50) { turn ->
        add(AgentMessage.user("Move $turn"))
        add(AgentMessage.assistant("Reply $turn"))
    }
}
