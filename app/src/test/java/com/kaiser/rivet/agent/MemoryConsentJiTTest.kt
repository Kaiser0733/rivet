package com.kaiser.rivet.agent

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryConsentJiTTest {
    @Test fun basicYoloWaitsForTheNativeDecision() = batch(AutonomyMode.BasicYolo, allow = false)
    @Test fun yoloWaitsForTheNativeDecision() = batch(AutonomyMode.Yolo, allow = false)
    @Test fun askReviewsTheExactBatchOnce() = batch(AutonomyMode.Ask, allow = true)
    @Test fun yoloReviewsTheExactBatchOnce() = batch(AutonomyMode.Yolo, allow = true)
    @Test fun deniedAskWritesNothing() = batch(AutonomyMode.Ask, allow = false)
    @Test fun lossOfGrantDuringTheReceiptWriteStillBlocksTheBatch() =
        batch(AutonomyMode.Ask, allow = true, withdraw = true)

    @Test fun oneFactWithoutABatchWriterNeedsConsentToo() = runTest {
        val tool = executor().prepare(remember(0, "Two spaces"))
        for (mode in AutonomyMode.entries) {
            assertEquals("A direct memory write still needs a review in $mode", ApprovalDecision.AskUser,
                ApprovalPolicy.decide(mode, tool))
        }
    }

    @Test fun readingMemoryDoesNotAsk() = runTest {
        val tool = executor().prepare(AgentToolCall("read", "read_file", """{"path":".rivet/memory.md"}"""))
        assertFalse(tool.execute().error)
        AutonomyMode.entries.forEach {
            assertEquals(ApprovalDecision.AutoAuthorize, ApprovalPolicy.decide(it, tool))
        }
    }

    private fun executor() = AgentToolExecutor(AgentToolExecutorTest.FakeWorkspace(text = "# Project memory\n"),
        rememberMemory = { error("Deferred facts must not use the direct writer") })

    private fun remember(index: Int, fact: String) =
        AgentToolCall("memo-$index", "remember", """{"fact":"$fact"}""")

    private fun batch(mode: AutonomyMode, allow: Boolean, withdraw: Boolean = false) = runTest {
        val proposals = listOf("Two spaces", "Use blue", "Two spaces")
        val expected = proposals.distinct()
        val cards = mutableListOf<AgentApprovalRequest>()
        val writes = mutableListOf<List<String>>()
        val receipts = mutableListOf<RunToolReceipt>()
        val gate = AgentApprovalGate()
        var live = true
        var replies = 0
        val result = AgentLoop(
            actionAuthority = ActionAuthority({ true }, { live }),
            requestModel = { _, _, _ ->
                if (replies++ == 0) AgentResponse(toolCalls = proposals.mapIndexed(::remember))
                else AgentResponse(text = "Proposed.")
            },
            prepareTool = executor()::prepare,
            requestApproval = { request ->
                val waiting = async { gate.await(request) }
                val card = requireNotNull(gate.pending.first { it != null })
                cards += card
                assertTrue(writes.isEmpty() && receipts.isEmpty())
                if (allow) assertTrue(gate.grant(card.approvalToken))
                else assertTrue(gate.resolve(card.approvalToken, false))
                assertFalse("The same token cannot be reused", gate.grant(card.approvalToken))
                waiting.await()
            },
            journalTool = { _, receipt ->
                receipts += receipt
                if (withdraw && receipt.failed == null) live = false
            },
            writeMemoryBatch = { call, facts ->
                writes += facts
                AgentToolResult(call.id, call.name, "{}")
            },
        ).run(listOf(AgentMessage.user("Propose two project facts")),
            AgentToolExecutor.definitions.filter { it.name == "remember" }, currentAutonomyMode = { mode })
        val commit = allow && !withdraw
        assertEquals("Unreviewed or withdrawn memory must remain untouched", if (commit) listOf(expected) else emptyList(), writes)
        assertEquals("Each batch needs a single native card", 1, cards.size)
        assertEquals(if (commit) 1 else 0, result.mutationsCompleted)
        if (!allow) assertTrue(receipts.isEmpty())
        if (withdraw) assertTrue(receipts.last().notDispatched)
        if (commit) {
            assertEquals(listOf(null, false), receipts.map { it.failed })
            val detail = cards.single().detail
            expected.forEach {
                assertEquals("Each committed fact must be displayed exactly once", 1, detail.split(it).size - 1)
            }
            assertTrue("Name the actual durable destination", MemoryFormat.PATH in detail)
        }
    }
}
