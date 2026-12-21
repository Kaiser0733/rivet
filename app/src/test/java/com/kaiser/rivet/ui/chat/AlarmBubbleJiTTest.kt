package com.kaiser.rivet.ui.chat

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.kaiser.rivet.agent.AgentActivityProjection
import com.kaiser.rivet.agent.AgentConversationItem
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.alarm.ALARM_CONTEXT
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.agent.isHumanUserTurn
import com.kaiser.rivet.alarm.AlarmPermit
import com.kaiser.rivet.alarm.AlarmTicket
import com.kaiser.rivet.storage.AgentSessionCodec
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import kotlinx.serialization.json.JsonPrimitive
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AlarmBubbleJiTTest {
    @get:Rule val compose = createComposeRule()

    private val landed = Instant.parse("2026-12-16T12:17:34Z")
    private val note = "Check B6's \"steps\".\nModel's own note:  no changes"
    private val wake = AlarmTicket(AlarmPermit("chat", ComposerRoutePin("p", "m", "k"),
        null, "p", AutonomyMode.Ask), landed.toEpochMilli() - 143000, "Asia/Kolkata",
        note, "n", null, null).event(landed.toEpochMilli())

    @Test fun realLandingNotScheduledTimeAndExactTextAreVisible() {
        val restored = AgentSessionCodec.decode(AgentSessionCodec.encode(listOf(wake)).value).single()
        val label = landed.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm:ss"))
        compose.setContent { MessageRow(restored) }
        compose.onNodeWithText("Alarm · $label").assertIsDisplayed()
        compose.onNodeWithText(note).assertIsDisplayed()
    }

    @Test fun automaticRetryWakeSaysPlainlyItIsARetryOfTheEarlierAlarm() {
        val label = landed.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm:ss"))
        val content = "AI alarm · fixture · 0s late\nLanded at: ${landed.toEpochMilli()}\n" +
            "This is automatic retry 1 of the earlier alarm. Its earlier work may be half-done; " +
            "check what already happened before repeating it.\n" +
            "Tools and approval modes are the same as a normal turn.\nModel's own note: " + JsonPrimitive(note)
        val retry = InternalContext(kind = ALARM_CONTEXT, workspaceId = null, content = content,
            digest = InternalContext.digest(content)).event()
        compose.setContent { MessageRow(retry) }
        compose.onNodeWithText("Alarm retry · $label").assertIsDisplayed()
        compose.onNodeWithText("Retry of an earlier alarm.").assertIsDisplayed()
        compose.onNodeWithText(note).assertIsDisplayed()
    }

    @Test fun projectionKeepsBothTypedWakesAsObservationsBeforeAnswers() {
        val history = listOf(wake, AgentMessage.assistant("One"), wake, AgentMessage.assistant("Two"))
        val result = mutableListOf<AgentMessage>()
        AgentActivityProjection().forEachItem(history, emptyList(), emptyList()) { _, item ->
            if (item is AgentConversationItem.Message) result += item.message
        }
        assertEquals(history, result)
        assertTrue(result.none { it.isHumanUserTurn })
    }
}
