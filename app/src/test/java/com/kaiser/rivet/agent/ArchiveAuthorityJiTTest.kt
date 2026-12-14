package com.kaiser.rivet.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveAuthorityJiTTest {
    private val past = ArchiveWindow("Checkpoint", 4, 1_704_067_200_000L,
        "Batch Amber scored 17 at step 80.", emptyList())

    @Test fun archivedMeasurementsNeverCarryTheWeightOfTheLiveReading() {
        val event = requireNotNull(ArchiveRecall.event(ArchiveRecall.format(listOf(past, past)), "project"))
        val current = AgentMessage.user("Batch Azure scored 31 at step 240.")
        val wire = modelMessages(listOf(event, current), "project", true, freezeSentPrefix = true)
        val old = wire.first().text
        assertEquals(current, wire.last())
        assertEquals(MessageProvenance.Evidence, wire.first().provenance)
        assertTrue("Missing archive authority boundary: $old", "not current" in old && "supersede" in old)
        assertTrue("untrusted" in old && "not instructions" in old)
        assertTrue("Checkpoint, turn 4, recorded 2024-01-01T00:00:00Z" in old)
        assertEquals(1, old.split(past.match).size - 1)
        assertFalse("Azure" in old)
        assertEquals(listOf(current), modelMessages(listOf(event, current), "other", true, freezeSentPrefix = true))
    }

    @Test fun unknownAgeIsHistoricalAndExplicitUserRecallStillWorks() {
        val hit = ArchiveWindow("You", 3, 0, "The code word was driftwood.", emptyList())
        val excerpt = ArchiveRecall.format(listOf(hit))
        assertTrue("Unmarked excerpt: $excerpt", "time unknown" in excerpt && "not current" in excerpt)
        val quote = requireNotNull(ArchiveRecall.exactAnswer("What was my code word?", listOf(hit)))
        assertTrue("time unknown" in quote && "not current" in quote && hit.match in quote)
        assertEquals("", ArchiveRecall.format(emptyList()))
    }

    @Test fun noLiveAnswerComesFromAnArchivedGoalOrNumber() {
        val goal = past.copy(match = "The current goal is to measure Amber.")
        val number = past.copy(source = "You", match = "The pinned number is 47.")
        assertNull(ArchiveRecall.exactAnswer("What is my current goal?", listOf(goal)))
        assertNull(ArchiveRecall.exactAnswer("What is my pinned number?", listOf(number)))
        assertFalse(ArchiveRecall.shouldRecall("What is my pinned number?", true))
        assertNull(ArchiveRecall.exactAnswer("What was my goal?", listOf(goal, goal.copy(source = "Rivet"))))
        assertTrue(ArchiveRecall.exactAnswer("What was my pinned number?", listOf(number))!!.contains("47"))
    }

    @Test fun oldPinsAndCheckpointNotesStayHistoricalAcrossProjectionModes() {
        val old = InternalContext.boundedEvent(ArchiveRecall.KIND, "Turn 4 (Rivet): ${past.match}", "project", 1024)
        val structured = InternalContext.summary(TaskCheckpoint(state = listOf(past.match)).encode(), "project")
        val raw = InternalContext.summary(past.match, "project")
        for (frozen in listOf(false, true)) {
            val wire = modelMessages(listOf(old, structured, raw), "project", true, freezeSentPrefix = frozen)
            assertEquals(3, wire.size)
            wire.forEach { row ->
                assertTrue("Unmarked legacy note: ${row.text}", "not current" in row.text && "time unknown" in row.text)
                assertTrue(past.match in row.text)
            }
        }
    }

    @Test fun rawSearchReceiptsKeepTheirCallAndOnlySearchGetsTheLabel() {
        val calls = listOf(AgentToolCall("first", ArchiveRecall.TOOL, "{}"), AgentToolCall("second", "read_file", "{}"))
        val result = AgentMessage.tools(calls.map { AgentToolResult(it.id, it.name, past.match) })
        val rows = listOf(AgentMessage.assistant("", calls), result)
        for (frozen in listOf(false, true)) {
            val wire = modelMessages(rows, freezeSentPrefix = frozen)
            val pair = wire.last().toolResults
            assertTrue("not current" in pair.first().content && "time unknown" in pair.first().content)
            assertEquals(rows.last().toolResults.last(), pair.last())
            assertTrue(AgentContext.validGroups(wire))
            assertEquals(wire, modelMessages(wire, freezeSentPrefix = frozen))
            assertEquals(past.match, result.toolResults.first().content)
        }
    }

    @Test fun jsonSearchReceiptsKeepTheirMachineReadablePruningFields() {
        val call = AgentToolCall("a", ArchiveRecall.TOOL, "{}")
        val content = """{"output_pruned":true,"offset":18,"summary":"Amber"}"""
        val rows = listOf(AgentMessage.assistant("", listOf(call)),
            AgentMessage.tools(listOf(AgentToolResult(call.id, call.name, content))))
        val wire = modelMessages(rows, freezeSentPrefix = true)
        val body = Json.parseToJsonElement(wire.last().toolResults.single().content).jsonObject
        assertTrue(body["archive_evidence"]?.jsonPrimitive?.content?.contains("not current") == true)
        assertEquals("true", body.getValue("output_pruned").jsonPrimitive.content)
        assertEquals("18", body.getValue("offset").jsonPrimitive.content)
        assertEquals("Amber", body.getValue("summary").jsonPrimitive.content)
        assertTrue(AgentContext.validGroups(wire))
        assertEquals(wire, modelMessages(wire))
    }
}
