package com.kaiser.rivet.agent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoalRoundsTest {
    @Test fun onlyANaturalEndUnderAnActiveGoalCapRefires() {
        for (state in listOf(null) + GoalState.entries) {
            for (end in GoalTurnEnd.entries) {
                for (stopped in listOf(false, true)) {
                    for (started in listOf(0, 2, 3)) {
                        val expected = when {
                            stopped -> GoalRoundDecision.UserStopped
                            end == GoalTurnEnd.Cancelled -> GoalRoundDecision.TurnInterrupted
                            end == GoalTurnEnd.Error -> GoalRoundDecision.TurnFailed
                            state == null -> GoalRoundDecision.NoGoal
                            state != GoalState.Active -> GoalRoundDecision.Inactive
                            started >= 2 -> GoalRoundDecision.RoundLimit
                            else -> GoalRoundDecision.Refire
                        }
                        assertEquals("$state, $end, stopped=$stopped, started=$started",
                            expected, goalRoundDecision(state, started, 2, end, stopped))
                    }
                }
            }
        }
    }

    @Test fun roundPromptCarriesTheObjectiveAndNumber() {
        val goal = GoalDocument.newGoal("Verify the docs", "session", maxRounds = 7)
        val prompt = renderGoalRoundPrompt(goal, 3)
        assertTrue(prompt.contains("Objective: \"Verify the docs\""))
        assertTrue(prompt.contains("Round: 3/7"))
    }

    @Test fun goalToolRequiresEvidenceOrABlocker() = runBlocking {
        for (action in listOf("complete", "pause")) {
            var updated = false
            val call = AgentToolCall("goal", GoalTool.NAME, """{"action":"$action","reason":" "}""")
            val result = GoalTool.prepare(call) { _, _ ->
                updated = true
                true
            }.execute()
            assertTrue(result.error)
            assertFalse(updated)
        }
    }

    @Test fun goalToolAsksForApprovalAndKeepsTheReason() = runBlocking {
        val call = AgentToolCall("goal", GoalTool.NAME,
            """{"action":"complete","reason":"Tests passed and the docs build."}""")
        val prepared = GoalTool.prepare(call) { _, _ -> true }
        assertTrue("update_goal changes saved goal state", prepared.effect != AgentToolEffect.ReadOnly)
        assertTrue("Ask mode must prompt instead of auto-running the state change", prepared.approval != null)
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.Ask, prepared))
        assertEquals(ApprovalDecision.AutoAuthorize, ApprovalPolicy.decide(AutonomyMode.Yolo, prepared))
        assertEquals("Tests passed and the docs build.", prepared.approval?.detail)
    }

    @Test fun goalCapCanBeSetWithOrWithoutAnObjective() {
        assertEquals(GoalCommand.Set("Verify the docs", 7), parseGoalCommand("/goal --rounds 7 Verify the docs"))
        assertEquals(GoalCommand.SetRoundLimit(4), parseGoalCommand("/goal --rounds 4"))
        assertEquals(GoalCommand.InvalidRoundLimit, parseGoalCommand("/goal --rounds 0"))
    }

    @Test fun goalMarkdownRoundTripsTheCountAndCap() {
        val goal = GoalDocument.newGoal("Verify the docs", "session", maxRounds = 7)
            .copy(roundsStarted = 3)
        val restored = requireNotNull(GoalDocument.parse(GoalDocument.render(goal)))
        assertEquals(goal, restored)
    }

    @Test fun legacyGoalMarkdownDefaultsToAnUnusedCapOfFifty() {
        val goal = requireNotNull(GoalDocument.parse("# Goal\nVerify the docs\n\n## State\nActive"))
        assertEquals(0, goal.roundsStarted)
        assertEquals(50, goal.maxRounds)
    }
}
