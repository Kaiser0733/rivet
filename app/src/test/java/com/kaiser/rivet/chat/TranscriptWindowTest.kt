package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.GoalRoundSource
import com.kaiser.rivet.storage.anchoredTail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptWindowTest {
    @Test fun goalRefiresDoNotReplaceTheHumanPromptOrGrowTheWindow() {
        val human = AgentMessage.user("Same question")
        val latest = human.copy()
        val rows = buildList {
            add(human)
            repeat(120) { add(AgentMessage.assistant("Before $it")) }
            add(latest)
            repeat(5) { round ->
                add(AgentMessage.user("Keep working").copy(goalRound = GoalRoundSource(round + 1, 5)))
                repeat(65) { add(AgentMessage.assistant("After $it")) }
            }
        }
        var state = ChatUiState()
        rows.forEachIndexed { index, message ->
            state = state.appendTranscript(message)
            assertTrue(state.messages.size <= 100)
            assertEquals(rows.subList(0, index + 1).anchoredTail(), state.messages)
        }
        assertSame(latest, state.messages.first())
        assertTrue(state.hasOlderMessages)
    }

    @Test fun droppingBesideThePinnedRowMovesReasoningButKeepsItsTurnDuration() {
        val prompt = AgentMessage.user("Check")
        val state = ChatUiState(messages = listOf(prompt) + List(99) { AgentMessage.assistant("$it") },
            messageReasoning = mapOf(1 to "gone", 2 to "moved"), turnDurationsMs = mapOf(0 to 82L))
        val next = state.appendTranscript(AgentMessage.assistant("done"))
        assertSame(prompt, next.messages.first())
        assertEquals(mapOf(1 to "moved"), next.messageReasoning)
        assertEquals(mapOf(0 to 82L), next.turnDurationsMs)
    }
}
