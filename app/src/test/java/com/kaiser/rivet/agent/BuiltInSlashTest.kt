package com.kaiser.rivet.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BuiltInSlashTest {
    @Test fun typedCommandsUseTheSameTokensAsTheMenu() {
        for (command in BuiltInSlash.entries) {
            assertEquals(command, SlashCommands.builtIn("/${command.token.uppercase()}"))
        }
        assertEquals(BuiltInSlash.BasicYolo, SlashCommands.builtIn("/basic yolo"))
        assertEquals("My goal", (parseGoalCommand(SlashCommands.normalize("/Goal My goal")) as GoalCommand.Set).text)
        assertNull(SlashCommands.builtIn("/goal-list"))
    }
    @Test fun slashSyntaxRequiresOneSlashAndATokenBoundary() {
        for (text in listOf("//goal", "/ goal", "／goal", "/goal/status", "/goal-list", "/compact/file")) {
            assertNull(text, SlashCommands.builtIn(text))
        }
        assertEquals(BuiltInSlash.Goal, SlashCommands.builtIn("/Goal\tstatus"))
        assertEquals(BuiltInSlash.Compact, SlashCommands.builtIn("/compact\n"))
    }

    @Test fun goalStatusDoesNotCopyAndClipThePreviousAssistantAnswer() {
        val date = "2026-11-18"
        val goal = GoalDocument("ship the snake game", GoalState.Active, date)
            .withProgress("I don't have a live session's transcript. ".repeat(12), "session")
        assertEquals("Goal: ship the snake game · active · set $date", goal.statusLine())
    }
}
