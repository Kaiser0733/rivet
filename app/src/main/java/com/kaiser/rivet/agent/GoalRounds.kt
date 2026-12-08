package com.kaiser.rivet.agent

import kotlinx.serialization.json.JsonPrimitive

internal enum class GoalTurnEnd { Completed, Error, Cancelled }

internal enum class GoalRoundDecision { Refire, UserStopped, TurnInterrupted, TurnFailed, NoGoal, Inactive, RoundLimit }

internal fun goalRoundDecision(
    goalState: GoalState?, roundsStarted: Int, maxRounds: Int, howTurnEnded: GoalTurnEnd, userStopped: Boolean,
): GoalRoundDecision = when {
    userStopped -> GoalRoundDecision.UserStopped
    howTurnEnded == GoalTurnEnd.Cancelled -> GoalRoundDecision.TurnInterrupted
    howTurnEnded == GoalTurnEnd.Error -> GoalRoundDecision.TurnFailed
    goalState == null -> GoalRoundDecision.NoGoal
    goalState != GoalState.Active -> GoalRoundDecision.Inactive
    roundsStarted >= maxRounds -> GoalRoundDecision.RoundLimit
    else -> GoalRoundDecision.Refire
}

internal fun renderGoalRoundPrompt(goal: GoalDocument, round: Int): String = """
    <goal_round>
    Objective: ${JsonPrimitive(goal.text)}
    Round: $round/${goal.maxRounds}

    Continue working toward the objective in this same session. Inspect the current workspace, tool results, and saved session state instead of relying on earlier narration. Make concrete progress and verify the result. Before marking the goal complete with update_goal, verify that the whole objective is achieved and state the evidence. If you cannot proceed, pause the goal with the concrete blocker. If useful work remains, leave the goal active for the next round.
    </goal_round>
""".trimIndent()
