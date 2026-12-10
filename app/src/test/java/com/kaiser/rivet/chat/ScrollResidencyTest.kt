package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentReasoning
import com.kaiser.rivet.agent.AgentReasoningBlock
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import org.junit.Assert.assertEquals
import org.junit.Test

class ScrollResidencyTest {
    @Test fun aToolBurstDoesNotEvictTheRowUnderTheReader() {
        val events = buildList {
            repeat(96) { turn ->
                add(AgentMessage.user("Question $turn"))
                val call = AgentToolCall("c$turn", "read_file", "{}")
                add(AgentMessage.assistant("", listOf(call)))
                add(AgentMessage.tools(listOf(AgentToolResult(call.id, call.name, "Same result"))))
                add(AgentMessage.assistant("Same answer", reasoning = AgentReasoning("test", "model",
                    listOf(AgentReasoningBlock("Thinking $turn")))))
                add(AgentMessage.assistant("Answer $turn\n" + "a long answer ".repeat(1024)))
            }
        }
        var view = ChatUiState(messages = events.take(100))
        val reader = view.messages[3]
        for (event in events.drop(100)) view = view.appendTranscript(event)
        assertEquals("480 events while reading; no viewed row may be evicted",
            480, view.messages.size)
        assertEquals(reader, view.messages[3])
        assertEquals(events, view.messages)
    }
}
