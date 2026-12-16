package com.kaiser.rivet.storage

import android.app.Application
import android.content.ContentValues
import com.kaiser.rivet.agent.AgentContext
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.PreparedAgentTool
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.subagent.WorkerRecord
import com.kaiser.rivet.subagent.WorkerSessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class ToolReceiptsJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val prompt = AgentMessage.user("Write one file")
    private val call = AgentToolCall("call_0", "write_file", "{}")
    private val pending = listOf(prompt, AgentMessage.assistant("", listOf(call)))
    private val first = AgentToolResult(call.id, call.name, "committed")
    private val result = AgentMessage.tools(listOf(first))
    private val replay = AgentMessage.tools(listOf(first.copy(content = "late second result")))
    private val turn = pending + result

    @Test fun retryAfterReopenCannotAppendASecondResultOrHideTheNextQuestion() = runBlocking {
        val store = CodingSessions(app)
        val id = store.create(null).id!!
        store.save(pending, true, id)
        store.save(turn, true, id)
        val reopened = CodingSessions(app)
        val next = AgentMessage.user("New topic")
        reopened.save(reopened.load(id).messages + replay + next, true, id)
        assertEquals(turn + next, reopened.recent(id))
        assertEquals(turn + next, CodingSessions(app).load(id).messages)
        assertEquals(4, reopened.fullEventCount(id))
    }

    @Test fun interruptedRecoveryWinsOverAReplayedCallback() = runBlocking {
        val store = CodingSessions(app)
        val id = store.create(null).id!!
        store.save(pending, true, id)
        val recovered = CodingSessions(app).load(id).messages
        assertTrue(recovered.last().toolResults.single().error)
        store.save(recovered + result, true, id)
        assertEquals(recovered, CodingSessions(app).load(id).messages)
        assertEquals(recovered, store.recent(id))
    }

    @Test fun resumeCannotUpgradeAnUnknownSideEffectToDoneOrExecuteItAgain() = runBlocking {
        val store = CodingSessions(app)
        val id = store.create(null).id!!
        store.save(pending, true, id)
        val recovered = CodingSessions(app).load(id).messages
        store.save(recovered + result, true, id)
        var executions = 0
        var requests = 0
        var durable = CodingSessions(app).load(id).messages
        val run = AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = listOf(call.copy(id = "retry")))
                else AgentResponse("Done")
            },
            prepareTool = { next -> PreparedAgentTool(next, null) {
                executions++
                first.copy(callId = next.id)
            } },
            requestApproval = { error("No second approval") },
        ).run(durable, emptyList(), onMessage = { row ->
            durable = durable + row
            store.save(durable, true, id)
        })
        assertEquals(0, executions)
        val outcomes = run.messages.flatMap { it.toolResults }
        assertTrue(outcomes.last().content.contains("outcome_unknown"))
        assertEquals(listOf(call.id, "retry"), outcomes.map { it.callId })
        assertEquals(run.messages, CodingSessions(app).load(id).messages)
    }

    @Test fun lateMutationCannotOverwriteTheFirstCommittedResult() = runBlocking {
        val store = CodingSessions(app)
        val id = store.create(null).id!!
        store.save(turn, true, id)
        assertTrue(runCatching { CodingSessions(app).save(pending + replay, true, id) }.isFailure)
        assertEquals(turn, store.load(id).messages)
        assertEquals(turn, store.recent(id))
    }

    @Test fun repeatedIdsInSeparateBatchesAndChatsAreNotRepeatedReceipts() = runBlocking {
        val store = CodingSessions(app)
        val one = store.create(null).id!!
        val two = store.create(null).id!!
        val second = pending.last().copy(toolCalls = listOf(call.copy(arguments = """{"path":"b"}""")))
        store.save(turn + second + replay + result, false, one)
        store.save(pending + replay, false, two)
        assertEquals(turn + second + replay, store.select(one).messages)
        assertEquals(pending + replay, store.select(two).messages)
    }

    @Test fun parallelBatchTakesTheFirstMatchingReceiptAndRestoresCallOrder() = runBlocking {
        val store = CodingSessions(app)
        val id = store.create(null).id!!
        val other = AgentToolCall("call_1", "read_file", "{}")
        val start = listOf(prompt, AgentMessage.assistant("", listOf(call, other)))
        val read = AgentToolResult(other.id, other.name, "read")
        val mixed = AgentMessage.tools(listOf(read, first, first.copy(content = "duplicate")))
        store.save(start + mixed, true, id)
        val expected = start + AgentMessage.tools(listOf(first, read))
        assertEquals(expected, store.recent(id))
        assertTrue(AgentContext.validGroups(store.load(id).messages))
    }

    @Test fun brokenBatchesCannotCommitEvenWhenSavedWithThePrompt() = runBlocking {
        val store = CodingSessions(app)
        val id = store.create(null).id!!
        val duplicateId = AgentMessage.assistant("", listOf(call, call))
        for (bad in listOf(pending + AgentMessage.user("bury"),
            pending + AgentMessage.tools(listOf(first.copy(name = "other"))),
            listOf(prompt, duplicateId, result))) {
            assertTrue(runCatching { store.save(bad, true, id) }.isFailure)
            assertEquals(0, store.fullEventCount(id))
        }
    }

    @Test fun legacyDuplicateAfterCompactionDoesNotDiscardSummaryOrChangeArchive() = runBlocking {
        val store = CodingSessions(app)
        val id = store.create(null).id!!
        val old = listOf(AgentMessage.user("Before"), AgentMessage.assistant("Answer"))
        store.save(old + prompt, false, id)
        val compacted = store.compact(old + prompt, listOf(prompt), "Earlier work", null, id)
        val clean = compacted + turn.drop(1)
        store.save(clean, true, id)
        store.withAlarmDatabase { db ->
            for (table in listOf("events", "active_events")) {
                db.insertOrThrow(table, null, ContentValues().apply {
                    put("session_id", id)
                    put("payload", Json.encodeToString(AgentMessage.serializer(), replay))
                })
            }
        }
        val next = AgentMessage.user("After")
        val repaired = CodingSessions(app)
        assertEquals(clean, repaired.load(id).messages)
        repaired.save(clean + next, false, id)
        val again = CodingSessions(app).load(id)
        assertEquals("Earlier work", again.summary)
        assertEquals(clean + next, again.messages)
        assertEquals(old + turn + replay + next, repaired.recent(id))
    }

    @Test fun independentReopenersCanOnlyRecordOneInterruptedOutcome() = runBlocking {
        val store = CodingSessions(app)
        val id = store.create(null).id!!
        store.save(pending, true, id)
        val seen = List(5) { async(Dispatchers.IO) { CodingSessions(app).load(id).messages } }.awaitAll()
        assertEquals(1, seen.distinct().size)
        assertEquals(1, store.recent(id).flatMap { it.toolResults }.size)
        assertEquals(3, store.fullEventCount(id))
    }

    @Test fun workerResumeAndPromotionUseTheSameRule() = runBlocking {
        val workers = WorkerSessionStore.inMemory()
        workers.saveWorker(WorkerRecord("w", "r", null, null, "task", "text", "skill", "c",
            "model", "Model", emptyList(), createdAt = 1, updatedAt = 1))
        workers.saveMessages("w", pending, true)
        val resumed = workers.loadTranscript("w").messages
        workers.saveMessages("w", resumed + result, true)
        assertEquals(resumed, workers.loadTranscript("w").messages)
        assertEquals(resumed, workers.inspectTranscript("w").events)
        val store = CodingSessions(app)
        val id = store.importSession(null, "Promoted", turn + replay, turn + replay)
        assertEquals(turn, store.load(id).messages)
        assertEquals(turn, store.recent(id))
    }
}
