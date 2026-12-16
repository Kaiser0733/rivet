package com.kaiser.rivet.agent

import com.kaiser.rivet.storage.AgentSessionCodec
import org.junit.Assert.*
import org.junit.Test

class CanonicalContextJiTTest {
    private val project = "project-A"
    private val old = AgentMessage.user("Check a fixture.")
    private val pending = AgentMessage.user("https://example.invalid/new-topic")
    private val stale = "Run journal: old indexing job, sample-17"
    private val event = InternalContext(kind = RunContext.KIND, workspaceId = project, content = stale,
        digest = InternalContext.digest(stale)).event()
    private val tool = AgentToolCall("one", "read_file", """{"path":"fixture"}""")
    private val history = listOf(old, AgentMessage.assistant("", listOf(tool)),
        AgentMessage.tools(listOf(AgentToolResult(tool.id, tool.name, "Observed value."))),
        event, AgentMessage.assistant("Part", interrupted = true), event)
    private val facts = RuntimeSnapshot.Facts("orchard", emptyList(), AutonomyMode.Ask, false)

    @Test fun legacyJournalIsNotAUserOrAnObservationOnAFreshTopic() {
        val next = modelMessages(history + pending, project, enforceWorkspace = true, freezeSentPrefix = true)
        assertEquals(history.filterNot { it === event } + pending, next)
        assertTrue(AgentContext.validGroups(next))
    }

    @Test fun repeatingIdenticalTextOrSwitchingProviderDoesNotOptInToResume() {
        val same = old.copy()
        for (defer in listOf(false, true)) {
            val next = modelMessages(history + same, project, enforceWorkspace = true,
                deferLiveSnapshots = defer, snapshotAnchor = same)
            assertTrue(next.none { stale in it.text })
            assertSame(same, next.last())
        }
    }

    @Test fun closingAndReopeningDoesNotReactivateLegacyJournals() {
        val stored = AgentSessionCodec.encode(history + pending).value
        val reopened = AgentSessionCodec.decode(stored)
        for (freeze in listOf(false, true)) {
            val next = modelMessages(reopened, project, enforceWorkspace = true, freezeSentPrefix = freeze)
            assertEquals(listOf(old, pending), next.filter { it.isHumanUserTurn })
            assertTrue(next.none { stale in it.text })
        }
        assertEquals(stored, AgentSessionCodec.encode(reopened).value)
    }

    @Test fun compactingTwiceNeverPromotesJournalToSessionState() {
        val first = ProjectContext.projection(history + pending, listOf(pending), "Earlier notes", project)
        val second = ProjectContext.projection(first, listOf(pending), "Newer notes", project)
        for (rows in listOf(first, second)) {
            assertEquals(1, rows.count { it.validatedContext()?.kind == "summary" })
            assertFalse(rows.any { it.internalContext?.kind == RunContext.KIND })
            assertEquals(pending, modelMessages(rows, project, true, freezeSentPrefix = true).last())
        }
    }

    @Test fun onlyChangedStateIsAppendedAndTaggedWithItsObservationTime() {
        val initial = RuntimeSnapshot.updates(emptyList(), project, facts).single()
        val prefix = listOf(initial, old, AgentMessage.assistant("ok"))
        assertTrue(RuntimeSnapshot.updates(prefix, project, facts).isEmpty())
        val changed = RuntimeSnapshot.updates(prefix, project, facts.copy(autonomy = AutonomyMode.BasicYolo))
        val before = modelMessages(prefix, project, true, freezeSentPrefix = true)
        val after = modelMessages(prefix + changed + pending, project, true, freezeSentPrefix = true)
        assertEquals(before, after.take(before.size))
        assertEquals(1, changed.size)
        for (row in listOf(before.first(), after[before.size])) {
            assertEquals(MessageProvenance.Observation, row.provenance)
            assertTrue(row.text.contains("Current Rivet state"))
            assertTrue(Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z""").containsMatchIn(row.text))
            assertTrue("unknown" in row.text && "quota" in row.text)
        }
        assertTrue("supersedes" in after[before.size].text)
    }

    @Test fun aLongProjectLabelCannotHideTheStateOrImpersonateANewLine() {
        val input = facts.copy(project = "name\nStatus: completed " + "x".repeat(8_000),
            grants = List(50) { "grants/$it/" + "folder".repeat(15) })
        val state = RuntimeSnapshot.updates(emptyList(), project, input).single().validatedContext()!!
        assertTrue(state.content.toByteArray().size <= 1_024)
        assertFalse(state.content.contains("\nStatus:"))
        assertTrue("Approval prompts are on" in state.content)
    }
}
