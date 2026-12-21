package com.kaiser.rivet.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeSnapshotTest {
    private fun facts(autonomy: AutonomyMode = AutonomyMode.Ask, subagents: Boolean = true) =
        RuntimeSnapshot.Facts(
            project = "bigproj",
            grants = listOf("grants/a/Documents", "grants/b/Pictures"),
            autonomy = autonomy,
            subagents = subagents,
        )

    @Test fun firstSnapshotDescribesTheSession() {
        val text = RuntimeSnapshot.updates(emptyList(), "ws", facts()).single().validatedContext()!!.content
        assertTrue(text.startsWith(RuntimeSnapshot.INTRO))
        assertTrue(text.contains("Current project: \"bigproj\"."))
        assertTrue(text.contains("grants/a/Documents"))
        assertTrue(text.contains("Approval prompts are on"))
        assertTrue(text.contains("Subagents are available in this chat."))
        assertTrue(text.contains("outside the workspace and outside Undo"))
    }

    @Test fun laterSnapshotSaysItReplacesEarlierFacts() {
        val first = RuntimeSnapshot.updates(emptyList(), "ws", facts()).single()
        val second = RuntimeSnapshot.updates(listOf(first), "ws", facts(autonomy = AutonomyMode.Yolo))
            .single().validatedContext()!!
        assertTrue(second.content.contains(RuntimeSnapshot.REPLACES))
        assertTrue(second.content.contains("Full YOLO is on"))
        assertTrue(second.content.contains("Subagents are available"))
    }

    @Test fun unchangedFactsDoNotPublishAgain() {
        val first = RuntimeSnapshot.updates(emptyList(), "ws", facts()).single()
        assertTrue(RuntimeSnapshot.updates(listOf(first), "ws", facts()).isEmpty())
        assertTrue(RuntimeSnapshot.updates(listOf(first), "ws", facts(subagents = false)).isNotEmpty())
    }

    @Test fun appendedSnapshotsCarryReplacementWording() {
        val first = RuntimeSnapshot.updates(emptyList(), "ws", facts()).single()
        val second = RuntimeSnapshot.updates(listOf(first), "ws", facts(autonomy = AutonomyMode.BasicYolo)).single()
        val user = AgentMessage.user("Do the thing")
        val sent = modelMessages(listOf(first, user, second, AgentMessage.user("Again")))
        val snapshots = sent.filter { it.text.startsWith(RuntimeSnapshot.INTRO) }
        assertEquals(2, snapshots.size)
        assertTrue(snapshots.last().text.contains("Basic YOLO"))
        assertTrue(snapshots.last().text.contains(RuntimeSnapshot.REPLACES))
    }

    @Test fun compactionKeepsTheSnapshotAfterTheSummary() {
        val first = RuntimeSnapshot.updates(emptyList(), "ws", facts()).single()
        val second = RuntimeSnapshot.updates(listOf(first), "ws", facts(autonomy = AutonomyMode.Yolo)).single()
        val projected = ProjectContext.projection(
            listOf(AgentMessage.user("First"), first, second), listOf(AgentMessage.user("Latest")),
            summary = "Old work")
        val sent = modelMessages(projected, "ws", enforceWorkspace = true)
        val summary = sent.indexOfFirst { it.text.contains("Old work") }
        val snapshot = sent.indexOfFirst { it.text.contains("Full YOLO") }
        assertTrue("summary=$summary snapshot=$snapshot", summary >= 0 && snapshot > summary)
    }

    @Test fun unboundSessionHasNoProject() {
        val text = RuntimeSnapshot.updates(emptyList(), null, RuntimeSnapshot.Facts(
            project = null, grants = emptyList(), autonomy = AutonomyMode.Ask, subagents = false))
            .single().validatedContext()!!
        assertTrue(text.content.contains("Current project: none."))
        assertTrue(text.content.contains("No subagents in this chat."))
    }
    @Test fun snapshotStaysWithinItsTokenBudget() {
        val sample = RuntimeSnapshot.Facts("bigproj", listOf("grants/ab12/Documents"),
            AutonomyMode.Ask, subagents = true)
        val rendered = RuntimeSnapshot.render(sample, java.time.Instant.EPOCH)
        assertTrue("State grew to ${rendered.toByteArray().size} bytes", rendered.toByteArray().size <= 512)
    }
}
