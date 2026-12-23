package com.kaiser.rivet.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoalMemoryTest {
    @Test fun goalMarkdownRoundTripsAndKeepsProgress() {
        val goal = GoalDocument.newGoal("Ship the login flow", "s1")
            .withProgress("auth screens rebuilt; build green", "s1")
            .withProgress("blocked: needs Play Console key", "s2")

        val parsed = GoalDocument.parse(GoalDocument.render(goal))

        assertEquals(goal, parsed)
        assertTrue(parsed!!.calmLine().contains("last progress: blocked: needs Play Console key"))
    }

    @Test fun replacingAGoalKeepsTheOldTextInTheLog() {
        val old = GoalDocument.newGoal("Old goal", "s1")
        val replacement = GoalDocument.replaceGoal(old, "New goal", "s2")

        assertEquals(GoalState.Active, replacement.state)
        assertTrue(replacement.progress.any { it.text.contains("Old goal") })
        assertEquals("New goal", GoalDocument.parse(GoalDocument.render(replacement))!!.text)
    }

    @Test fun userCommandsAreRecognisedOnlyAtTheGoalWord() {
        assertEquals(GoalCommand.Status, parseGoalCommand("/goal"))
        assertEquals(GoalCommand.Status, parseGoalCommand("/goal status"))
        assertEquals(GoalCommand.Pause, parseGoalCommand("/goal pause"))
        assertEquals(GoalCommand.Done, parseGoalCommand("/goal done"))
        assertEquals(GoalCommand.Clear, parseGoalCommand("/goal clear"))
        assertEquals(GoalCommand.Set("fix tests"), parseGoalCommand("/goal fix tests"))
        assertNull(parseGoalCommand("/goalkeeper is a position"))
        assertNull(parseGoalCommand("please /goal this"))
    }

    @Test fun contextIsResentOnlyWhenTheSnapshotChanges() {
        val goal = GoalDocument.newGoal("ship it", "s1")
        val messages = mutableListOf<AgentMessage>()
        val first = GoalContext.updates(messages, "tree://p", goal)
        assertEquals(1, first.size)
        messages += first
        assertTrue(GoalContext.updates(messages, "tree://p", goal).isEmpty())
        val changed = GoalContext.updates(messages, "tree://p", goal.withState(GoalState.Paused, "s1"))
        assertEquals(1, changed.size)
        assertTrue(changed.single().internalContext!!.content.contains("paused"))
    }

    @Test fun anEmptyScopedSnapshotSupersedesAnOldGoalInTheRequest() {
        val old = GoalDocument.newGoal("finish the tea essay", "chat-a")
        val previous = GoalContext.updates(emptyList(), "tree://p", old)
        val cleared = GoalContext.updates(previous, "tree://p", null)
        assertEquals(1, cleared.size)
        val wire = modelMessages(previous + cleared, "tree://p", enforceWorkspace = true)
        assertTrue(wire.last().text.contains("There is no current goal"))
        assertTrue(wire.last().text.contains("This replaces earlier goal data."))
        assertNull(old.lineForSession("chat-b"))
        assertNotNull(old.lineForSession("chat-a"))
    }

    @Test fun goalContextStaysValidAtMaximumTextAndWithoutWorkspace() {
        val goal = GoalDocument.newGoal("G".repeat(1200), "s1")
        val bounded = GoalContext.content(goal)
        assertTrue(bounded.toByteArray(Charsets.UTF_8).size <= InternalContext.MAX_CONTENT_BYTES)
        assertTrue("goal truncated" in bounded)

        val boundMsg = GoalContext.updates(emptyList(), "tree://p", goal).single()
        assertNotNull(boundMsg.validatedContext())

        val sessionOnly = GoalContext.updates(emptyList(), null, goal).single()
        assertNotNull(sessionOnly.validatedContext())
    }

    @Test fun parseExtractsEmbeddedDateWhenStateLineLacksExpectedSeparatorFormat() {
        val parsed = GoalDocument.parse(
            """
            # Goal
            Ship cleanly

            ## State
            Active since 2026-10-15 · note
            """.trimIndent(),
        )
        assertNotNull(parsed)
        assertEquals("2026-10-15", parsed!!.setOn)
    }

}
