package com.kaiser.rivet.storage

import android.app.Application
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.receiptsForCallsAt
import com.kaiser.rivet.agent.GoalRoundSource
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.chat.ChatUiState
import com.kaiser.rivet.chat.appendTranscript
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class TranscriptPagingTest {
    @Test fun aToolCardAtThePageSeamCanStillShowItsResult() = runBlocking {
        val app: Application = RuntimeEnvironment.getApplication()
        val store = CodingSessions(app)
        val id = requireNotNull(store.create(null).id)
        val call = AgentToolCall("seam", "list_directory", "{}")
        val assistant = AgentMessage.assistant("", listOf(call))
        val result = AgentToolResult(call.id, call.name, "Directory read")
        val tools = AgentMessage.tools(listOf(result))
        val raw = listOf(AgentMessage.user("List the files")) + List(100) { AgentMessage.assistant("Step $it") } +
            assistant + tools + List(98) { AgentMessage.assistant("Later $it") }
        store.save(raw, false, id)
        val page = requireNotNull(store.olderTranscript(id))
        assertEquals(100, page.messages.size)
        assertEquals(assistant, page.messages.last())
        assertEquals(result, page.displayMessages().receiptsForCallsAt(page.messages.lastIndex)[call.id])
        val newer = requireNotNull(store.newerTranscript(id, requireNotNull(page.newerCursor)))
        assertEquals(tools, newer.messages.first())
    }

    @Test fun pinnedPromptDoesNotSkipTheGapAndDuplicateRowsHaveDistinctCursors() = runBlocking {
        val app: Application = RuntimeEnvironment.getApplication()
        val store = CodingSessions(app)
        val id = requireNotNull(store.create(null).id)
        val prompt = AgentMessage.user("Keep this question")
        val duplicate = AgentMessage.assistant("Same reply")
        val goal = AgentMessage.user("Work on the goal").copy(goalRound = GoalRoundSource(2, 3))
        val hidden = InternalContext.summary("not a transcript row", null)
        val older = List(130) { if (it % 2 == 0) AgentMessage.user("Old $it") else duplicate }
        val raw = older + prompt + List(85) { duplicate } + List(160) { hidden } +
            goal + List(140) { AgentMessage.assistant("Update $it") } + List(40) { hidden }
        store.save(raw, false, id)
        val other = requireNotNull(store.create(null).id)
        store.save(listOf(AgentMessage.user("Another conversation")), false, other)

        val reopened = CodingSessions(app)
        val live = reopened.liveTranscript(id)
        assertEquals(100, live.messages.size)
        assertEquals(prompt, live.messages.first())
        val streaming = raw.fold(ChatUiState()) { state, row -> state.appendTranscript(row) }
        assertEquals("Model-only rows must not cut a gap at the page boundary", live.messages, streaming.messages)
        val seen = live.messages.drop(1).toMutableList()
        var cursor = live.olderCursor
        var pages = 0
        var oldest: TranscriptPage? = null
        while (cursor != null) {
            val page = requireNotNull(reopened.olderTranscript(id, cursor))
            assertTrue(page.messages.size in 1..100)
            val next = page.olderCursor
            assertTrue(next == null || next < cursor)
            seen.addAll(0, page.messages)
            cursor = next
            oldest = page
            pages++
        }
        assertTrue("Walk at least two boundaries", pages >= 2)
        assertEquals(raw.filterNot { it === hidden }, seen)
        assertNotNull(oldest)
        val start = requireNotNull(oldest)
        val forward = start.messages.toMutableList()
        var after = start.newerCursor
        while (after != null) {
            val newer = requireNotNull(reopened.newerTranscript(id, after))
            assertTrue(newer.messages.size in 1..100)
            forward += newer.messages
            after = newer.newerCursor
        }
        assertEquals(seen, forward)
        assertNull(reopened.olderTranscript(other))
    }
}
