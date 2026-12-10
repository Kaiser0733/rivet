package com.kaiser.rivet.storage

import android.app.Application
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.GoalRoundSource
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.agent.receiptsForCallsAt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class TranscriptPagingTest {
    @Test fun aPageNeverSeparatesAToolCallFromItsReceipt() = runBlocking {
        val app: Application = RuntimeEnvironment.getApplication()
        val store = CodingSessions(app)
        val id = requireNotNull(store.create(null).id)
        val call = AgentToolCall("seam", "list_directory", "{}")
        val assistant = AgentMessage.assistant("", listOf(call))
        val result = AgentToolResult(call.id, call.name, "Directory read")
        val tools = AgentMessage.tools(listOf(result))
        val earlier = listOf(AgentMessage.user("Old question"), AgentMessage.assistant("Old answer"))
        val turn = listOf(AgentMessage.user("List the files")) + List(80) { AgentMessage.assistant("Step $it") } +
            assistant + tools + List(99) { AgentMessage.assistant("Later $it") }
        store.save(earlier + turn, false, id)
        val page = store.transcriptBefore(id)
        assertEquals(turn, page.messages)
        assertEquals(result, page.messages.receiptsForCallsAt(page.messages.indexOf(assistant))[call.id])
        assertEquals(earlier, store.transcriptBefore(id, requireNotNull(page.olderCursor)).messages)
    }

    @Test fun pinnedPromptGapDuplicateRowsAndAnAppendAtTheOldSeamSurviveReopen() = runBlocking {
        val app: Application = RuntimeEnvironment.getApplication()
        val store = CodingSessions(app)
        val id = requireNotNull(store.create(null).id)
        val prompt = AgentMessage.user("Keep this question")
        val duplicate = AgentMessage.assistant("Same reply")
        val goal = AgentMessage.user("Work on the goal").copy(goalRound = GoalRoundSource(2, 3))
        val hidden = InternalContext.summary("not a transcript row", null)
        val older = List(230) { if (it % 2 == 0) AgentMessage.user("Old $it") else duplicate }
        val raw = older + prompt + List(85) { duplicate } + List(160) { hidden } +
            goal + List(140) { AgentMessage.assistant("Update $it") } + List(40) { hidden }
        store.save(raw, false, id)
        val other = requireNotNull(store.create(null).id)
        store.save(listOf(AgentMessage.user("Another conversation")), false, other)
        val reopened = CodingSessions(app)
        val live = reopened.transcriptBefore(id)
        assertEquals(prompt, live.messages.first())
        assertEquals(raw.drop(older.size).filterNot { it === hidden }, live.messages)
        val appended = AgentMessage.assistant("While the reader was at the seam")
        reopened.save(raw + appended, false, id)

        val seen = live.messages.toMutableList()
        var cursor = live.olderCursor
        var pages = 0
        while (cursor != null) {
            val page = reopened.transcriptBefore(id, cursor)
            assertTrue(page.messages.first().isComposerPrompt())
            assertTrue(page.olderCursor == null || page.olderCursor < cursor)
            seen.addAll(0, page.messages)
            cursor = page.olderCursor
            pages++
        }
        assertTrue("Walk at least two boundaries", pages >= 2)
        assertEquals(raw.filterNot { it === hidden }, seen)
        val fresh = CodingSessions(app).transcriptBefore(id)
        assertEquals(appended, fresh.messages.last())
        assertNotNull(fresh.olderCursor)
    }
}
