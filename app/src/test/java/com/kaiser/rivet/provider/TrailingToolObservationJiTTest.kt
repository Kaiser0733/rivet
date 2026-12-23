package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.MessageProvenance
import com.kaiser.rivet.agent.attributedMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailingToolObservationJiTTest {
    @Test fun trailingScreenshotSurvivesInjectedObservationAfterTheToolRow() {
        val call = AgentToolCall("shot", "browser_shot", "{}")
        val result = AgentToolResult("shot", "browser_shot", """{"vision_attached":true}""",
            imagePath = "fixture.png", imageMime = "image/jpeg")
        val observation = attributedMessage("Current Rivet state", MessageProvenance.Observation)
        val messages = listOf(
            AgentMessage.user("Read the page"),
            AgentMessage.assistant("", toolCalls = listOf(call)),
            AgentMessage.tools(listOf(result)),
            observation,
        )
        assertEquals(listOf(result), ProviderVisionAttachments.trailingImageResults(messages))
        val projected = BrowserShotDelivery.project(messages, emptyMap())
        val row = projected.single { it.role == AgentRole.Tool }
        assertTrue(row.toolResults.single().content.contains("No screenshot attached"))
    }
}
