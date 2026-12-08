package com.kaiser.rivet.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoalVisibilityTest {
    @Test fun aProjectGoalCannotBeActedOnFromAnotherProject() {
        val projectGoal = GoalDocument.newGoal("Ship the dashboard", "original")
            .copy(workspaceId = "content://test/tree/project-a")
        assertTrue(projectGoal.editKey().matches(projectGoal, "content://test/tree/project-a"))
        assertFalse(projectGoal.editKey().matches(projectGoal, "content://test/tree/project-b"))
        assertFalse(projectGoal.editKey().matches(null, "content://test/tree/project-a"))

        val sessionGoal = GoalDocument.newGoal("Ship the dashboard", "original")
        assertTrue(sessionGoal.editKey().matches(sessionGoal, "content://test/tree/project-b"))
    }

    @Test fun aProjectGoalRowBelongsOnlyToItsOwningSession() {
        val goal = GoalDocument.newGoal("Ship the dashboard", "original")
        assertEquals(goal.calmLine(), goal.lineForSession("original"))
        assertNull(goal.lineForSession("different"))
        assertNull(goal.lineForSession(null))
        assertNull(goal.withState(GoalState.Dropped, "original").lineForSession("original"))
    }
}
