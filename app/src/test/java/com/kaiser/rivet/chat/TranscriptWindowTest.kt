package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.GoalRoundSource
import com.kaiser.rivet.storage.TranscriptPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class TranscriptWindowTest {
    @Test fun goalRefiresKeepBothOccurrencesOfTheHumanPrompt() {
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
        val state = rows.fold(ChatUiState()) { view, event -> view.appendTranscript(event) }
        assertEquals(rows, state.messages)
        assertSame(human, state.messages.first())
        assertSame(latest, state.messages[121])
    }

    @Test fun lateNoticeKeepsIdenticalBubblesAndTheirKeysOnEitherSideOfIt() {
        val first = AgentMessage.user("Check")
        val same = first.copy()
        val answer = AgentMessage.assistant("Seen")
        val start = ChatUiState(messages = listOf(first, same, answer), messageReasoning = mapOf(2 to "why"))
        val notice = com.kaiser.rivet.agent.CompactionNotice.imageNotice("Image unavailable.")
        val inserted = start.insertTranscriptBefore(notice, same)
        assertEquals(listOf(first, notice, same, answer), inserted.messages)
        assertEquals(listOf(0L, 3L, 1L, 2L), inserted.messages.indices.map(inserted::transcriptKey))
        assertEquals(mapOf(3 to "why"), inserted.messageReasoning)
        val extended = inserted.prependTranscript(TranscriptPage(listOf(first.copy()), null, 9L))
            .appendTranscript(first.copy())
        assertEquals(listOf(-1L, 0L, 3L, 1L, 2L, 4L), extended.messages.indices.map(extended::transcriptKey))
    }

    @Test fun prependKeepsExistingRowsReasoningAndTurnDurationTogether() {
        val question = AgentMessage.user("Check")
        val answer = AgentMessage.assistant("Same")
        val state = ChatUiState(messages = listOf(question, answer),
            messageReasoning = mapOf(1 to "why"), turnDurationsMs = mapOf(0 to 82L))
        val earlier = listOf(question.copy(), answer.copy())
        val next = state.prependTranscript(TranscriptPage(earlier, null, 9L))
        assertSame(question, next.messages[2])
        assertEquals(1L, next.transcriptStart + 3)
        assertEquals(mapOf(3 to "why"), next.messageReasoning)
        assertEquals(mapOf(1 to 82L), next.turnDurationsMs)
    }
}
