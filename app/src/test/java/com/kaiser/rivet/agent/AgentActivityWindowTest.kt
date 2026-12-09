package com.kaiser.rivet.agent

import com.kaiser.rivet.subagent.WorkerRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class AgentActivityWindowTest {
    private val window = AgentActivityProjection()

    private fun items(
        messages: List<AgentMessage>,
        live: List<AgentToolLifecycle> = emptyList(),
        workers: List<WorkerRecord> = emptyList(),
    ): List<Pair<Int, AgentConversationItem>> = buildList {
        window.forEachItem(messages, live, workers) { index, item -> add(index to item) }
    }

    private fun operation(row: Pair<Int, AgentConversationItem>) =
        (row.second as AgentConversationItem.Activity).group.operations.single()

    @Test fun anUnrelatedAppendReusesTheOldActivityUntilItLeavesTheWindow() {
        var reads = 0
        val batch = (1..48).flatMap { n ->
            val call = AgentToolCall("r$n", "read_file", """{"path":"$n.kt"}""")
            val result = AgentToolResult(call.id, call.name, "{}")
            val receipts = object : AbstractList<AgentToolResult>() {
                override val size = 1
                override fun get(index: Int): AgentToolResult {
                    check(index == 0)
                    reads++
                    return result
                }
            }
            listOf(AgentMessage.assistant("", listOf(call)), AgentMessage.tools(receipts))
        }
        val first = items(batch).first().second
        assertEquals(48, reads)
        reads = 0
        val next = AgentMessage.user("Next")
        val appended = items(batch + next)
        assertEquals("Unchanged tool receipts were read again", 0, reads)
        assertSame(first, appended.first().second)
        val stray = AgentMessage.tools(listOf(AgentToolResult("other", "read_file", "{}")))
        items(batch + stray)
        assertEquals(0, reads)
        items(listOf(next))
        val pagedBack = items(batch + next).first().second
        assertEquals(48, reads)
        assertEquals(first, pagedBack)
        assertNotSame(first, pagedBack)
    }

    @Test fun aReceiptCannotCrossATurnOrFinishAnotherToolWithTheSameId() {
        val call = AgentToolCall("reused", "run_command", """{"command":"exit 7"}""")
        val assistant = AgentMessage.assistant("", listOf(call))
        val wrong = AgentMessage.tools(listOf(AgentToolResult(call.id, "read_file", "{}")))
        val notice = InternalContext.compactionNotice(null)
        val matched = AgentMessage.tools(listOf(AgentToolResult(call.id, call.name, """{"exit_code":7}""")))
        val duplicate = AgentMessage.tools(listOf(AgentToolResult(call.id, call.name, """{"exit_code":0}""")))
        val running = listOf(AgentToolLifecycle(AgentToolLifecycle.keyFor(call.id), AgentToolLifecycleStage.Started))

        assertEquals(ActivityOutcome.Unknown, operation(items(listOf(assistant, wrong)).first()).outcome)
        assertEquals(ActivityOutcome.Running, operation(items(listOf(assistant, wrong), running).first()).outcome)
        val closed = items(listOf(assistant, wrong, notice, matched, duplicate))
        assertEquals(listOf(0, 2), closed.map { it.first })
        assertEquals("Exit 7", operation(closed.first()).outcomeDetail)
        val user = AgentMessage.user("Boundary")
        val reopened = items(listOf(assistant, wrong, notice, user, matched))
        assertEquals(listOf(0, 2, 3), reopened.map { it.first })
        assertEquals(ActivityOutcome.Unknown, operation(reopened.first()).outcome)
        assertEquals("Exit 0", operation(items(listOf(assistant, duplicate)).first()).outcomeDetail)
    }

    @Test fun anAwaitUsesOnlyWorkersAndSpawnsStillInTheWindow() {
        val spawn = AgentToolCall("s", "spawn_subagent", """{"job":"Inspect"}""")
        val wait = AgentToolCall("w", "await_subagents", """{"ids":["worker"]}""")
        val launch = listOf(AgentMessage.assistant("", listOf(spawn)),
            AgentMessage.tools(listOf(AgentToolResult(spawn.id, spawn.name, """{"worker_id":"worker"}"""))))
        val await = AgentMessage.assistant("", listOf(wait))
        val worker = WorkerRecord("worker", "run", "chat", "project", "New job", "",
            configId = "cloud", model = "v1")
        fun detail(messages: List<AgentMessage>, workers: List<WorkerRecord> = emptyList()) =
            operation(items(messages, workers = workers).last()).detail

        assertEquals("Inspect", detail(launch + await))
        assertEquals("Inspect", detail(launch + await + AgentMessage.tools(emptyList())))
        assertEquals("New job\nv1", detail(launch + await, listOf(worker)))
        assertEquals("New job\nv2", detail(launch + await, listOf(worker.copy(modelLabel = "v2"))))
        assertEquals("", detail(listOf(await)))
        assertEquals("Inspect", detail(launch + await))
    }
}
