package com.kaiser.rivet.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckpointHygieneJiTTest {
    @Test fun completeUpdateReplacesClosedWorkButKeepsPinnedRules() {
        val prior = TaskCheckpoint(
            decisions = listOf("Use the old model"),
            constraints = listOf("Never publish"),
            state = listOf("21M job cancelled", "62M job cancelled"),
            openThreads = listOf("Relaunch teacher", "Check yesterday at 10pm"),
            exactValues = listOf("step 103"),
        )
        val update = requireNotNull(TaskCheckpoint.parse("""{
            "CURRENT SNAPSHOT":true,
            "DECISIONS + WHY":["118M only because validation improved","118M only because validation improved."],
            "STATE":["step 27000"],"OPEN THREADS":["Measure quality"],"EXACT VALUES":[]
        }"""))
        val latest = prior.merge(update, "Measure")
        assertEquals(1, latest.decisions.size)
        assertEquals(prior.constraints, latest.constraints)
        assertEquals(listOf("Measure quality"), latest.openThreads)
        assertEquals(listOf("step 27000"), latest.state)
        assertFalse(latest.modelText().contains("EXACT VALUES"))
        assertFalse(latest.modelText().contains("old model"))
    }

    @Test fun partialSnapshotCannotErasePriorWork() {
        val prior = TaskCheckpoint(decisions = listOf("Use XML"), openThreads = listOf("Check devices"))
        val partial = requireNotNull(TaskCheckpoint.parse("""{"CURRENT SNAPSHOT":true,"STATE":["new"]}"""))
        val next = prior.merge(partial, "Check")
        assertEquals(prior.openThreads, next.openThreads)
        assertEquals(prior.decisions, next.decisions)
    }

    @Test fun obsoleteMarkersAndEmptyHeadingsDoNotBecomeLiveTextOnReopen() {
        val old = TaskCheckpoint(decisions = listOf("SUPERSEDED: ship v1"),
            openThreads = listOf("RESOLVED: schedule polling"), state = emptyList())
        val text = TaskCheckpoint.historical(old.encode())
        assertFalse("ship v1" in text || "schedule polling" in text)
        assertFalse("\nSTATE\n" in text || "\nEXACT VALUES\n" in text)
    }

    @Test fun runlogKeepsItsWirePrefixUntilACutAndCannotPolluteASummary() {
        val runlog = "retired task " + "z".repeat(58_332)
        val pair = listOf(AgentMessage.assistant("", listOf(
            AgentToolCall("read", "read_file", """{"path":"logs/RUNLOG.md","offset":12}"""))),
            AgentMessage.tools(listOf(AgentToolResult("read", "read_file", runlog))))
        val fresh = listOf(AgentMessage.user("Read the log")) + pair
        val later = fresh + AgentMessage.assistant("Read") + AgentMessage.user("New task")
        assertEquals(runlog, modelMessages(fresh).last().toolResults.single().content)
        val historical = modelMessages(later, freezeSentPrefix = true)[2].toolResults.single()
        assertEquals("read", historical.callId)
        assertEquals(runlog, historical.content)
        assertFalse("retired task" in AgentContext.summaryChunks(pair, 8192).chunks.joinToString())
        assertEquals(runlog, later[2].toolResults.single().content)
    }
}
