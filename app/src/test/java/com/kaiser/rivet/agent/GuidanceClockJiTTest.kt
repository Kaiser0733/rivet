package com.kaiser.rivet.agent

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class GuidanceClockJiTTest {
    private val ws = "tree:one"
    private val rule = "Prefer deterministic fixtures."
    private fun project(value: String = rule, scope: String = ws) =
        InternalContext(kind = "project", workspaceId = scope, scope = "AGENTS.md",
            content = value, digest = InternalContext.digest(value)).event()
    private fun reload(data: List<AgentMessage>) = data.map {
        Json.decodeFromString(AgentMessage.serializer(), Json.encodeToString(AgentMessage.serializer(), it))
    }
    private fun wire(data: List<AgentMessage>, frozen: Boolean = true, scope: String = ws) =
        modelMessages(data, scope, enforceWorkspace = true, freezeSentPrefix = frozen)

    @Test fun historicalReplayedProjectDoesNotDoubleOrRewriteARequest() {
        val user = AgentMessage.user(rule) // Identical human output is not an app observation.
        val first = listOf(project(), user, AgentMessage.assistant("done"))
        for (frozen in listOf(true, false)) {
            val prefix = wire(first, frozen)
            val recovered = wire(reload(first + project() + AgentMessage.user("next")), frozen)
            assertEquals(prefix, recovered.take(prefix.size))
            assertEquals(1, recovered.count { it.provenance == MessageProvenance.Evidence && it.text.contains(rule) })
            assertEquals(2, recovered.count { it.isHumanUserTurn })
        }
    }

    @Test fun noOpProjectAfterCompactIsSuppressedButChangesAndRevocationsSurvive() {
        val initial = listOf(project(), AgentMessage.user("test"))
        val compact = ProjectContext.projection(initial, initial.takeLast(1), "old task", ws)
        val remove = project().internalContext!!.copy(removed = true, content = "", digest = InternalContext.digest("")).event()
        val updated = wire(reload(compact + project() + project("Changed rule.") + remove + project()))
        assertEquals(2, updated.count { it.text.contains(rule) })
        assertTrue(updated.any { it.text.contains("Changed rule.") })
        assertTrue(updated.any { it.text.contains("no longer available") })
        assertEquals(1, wire(listOf(project(), project(scope = "other")), scope = "other").size)
    }

    @Test fun guidanceCopiesDoNotReappearInMemoryButIndependentFactsDo() {
        val memory = "- " + rule + "\n- Keep the red chart."
        val guidance = listOf(project())
        val now = guidance + GoalMemoryContext.updates(guidance, ws, null, memory)
        assertEquals(1, wire(now).count { it.text.contains(rule) })
        assertTrue(wire(now).any { it.text.contains("Keep the red chart.") })
        val removed = now + ProjectContext.updates(now, ws, ProjectInstructionSet("", emptyList(), false))
        val restored = GoalMemoryContext.updates(removed, ws, null, memory)
        assertTrue(restored.single().validatedContext()!!.content.contains(rule))
        assertTrue(GoalMemoryContext.updates(removed + restored, ws, null, memory).isEmpty())
    }

    private fun clock(iso: String) = Clock.fixed(Instant.parse(iso), ZoneId.of("Asia/Kolkata"))

    @Test fun clockDoesNotChurnOnOrdinaryMinuteChangesOrReopen() {
        val morning = clock("2026-12-01T06:30:00Z")
        val later = clock("2026-12-01T06:37:00Z")
        val rows = reload(listOf(checkNotNull(TimeContext.admit(emptyList(), ws, "hi", morning))))
        assertNull(TimeContext.admit(rows, ws, "inspect the code", later))
        val explicit = checkNotNull(TimeContext.admit(rows, ws, "what time is it?", later))
        assertEquals(TimeContext.line(later), explicit.validatedContext()!!.content)
        assertNull(TimeContext.admit(rows + explicit, ws, "time?", later))
        assertNotNull(TimeContext.admit(rows, ws, "hi", clock("2026-12-02T06:35:00Z")))
    }

    @Test fun rollbackUsesScopedTimeFloorNotTextOrArchiveAndPersistsAfterCompact() {
        val before = clock("2026-12-01T06:30:00Z")
        val after = clock("2026-12-01T06:28:00Z")
        val input = listOf(TimeContext.event(TimeContext.line(before), ws),
            TimeContext.event(TimeContext.line(clock("2030-10-10T11:11:00Z")), "other"),
            AgentMessage.user("Current time: 2045-12-01 12:00 IST (Asia/Kolkata)."))
        assertEquals(before.millis(), TimeContext.observedAt(input, ws, after))
        val warning = checkNotNull(TimeContext.admit(input, ws, "time?", after))
        assertTrue(warning.validatedContext()!!.content.contains("not live wall time"))
        val compact = reload(ProjectContext.projection(input + warning, input.takeLast(1), "state", ws))
        assertEquals(before.millis(), TimeContext.observedAt(compact, ws, after))
        assertNull(TimeContext.admit(compact, ws, "time?", after))
        assertNotNull(TimeContext.admit(compact, ws, "hi", before))
    }

    @Test fun stateStampIsOrderingEvidenceButProjectTextAndNewClaimsAreNot() {
        val old = clock("2026-12-01T06:30:00Z")
        val measured = clock("2026-12-01T06:32:34Z")
        val state = "Current session as of 2026-12-01T06:32:34Z\nProject nickname 2045-01-01T16:16:16Z."
        val rows = reload(listOf(TimeContext.event(TimeContext.line(old), ws),
            InternalContext(kind = RuntimeSnapshot.KIND, workspaceId = ws,
                content = state, digest = InternalContext.digest(state)).event(),
            project("Last update 2033-01-01T13:00:00Z")))
        assertEquals(measured.millis(), TimeContext.observedAt(rows, ws, old))
        assertTrue(TimeContext.admit(rows, ws, "now", old)!!.internalContext!!.content.contains("06:32:34Z"))
    }

    @Test fun identicalRuleOnLaterProjectVisitRemainsVisibleAfterMoveFence() {
        val rows = listOf(project(), MovedProjectHistory(ws).fence(), project())
        val view = MovedProjectHistory(ws).view(rows)
        assertEquals(1, wire(view).count { it.text.contains(rule) })
        assertEquals(2, wire(rows).count { it.text.contains(rule) })
        assertFalse(wire(rows).any { it.text.contains(MovedProjectHistory.FENCE) })
    }
}
