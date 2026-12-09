package com.kaiser.rivet.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GoalPauseStateTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val reason = "Sign in to your account.\n" +
        "Check the project owner before selecting a run. ".repeat(8) + "\nThen tap Resume."

    private fun modelPaused(): GoalDocument = json.decodeFromString(GoalDocument.serializer(),
        """{"text":"Train the model","state":"Paused","setOn":"Monday","roundsStarted":2,
            "pause":{"type":"model","reason":${JsonPrimitive(reason)}}}""")

    private fun pause(goal: GoalDocument): JsonObject? =
        json.encodeToJsonElement(GoalDocument.serializer(), goal).jsonObject["pause"] as? JsonObject

    @Test fun aSavedPauseKeepsTheFullModelReasonIncludingLineBreaks() {
        val restored = requireNotNull(GoalDocument.parse(GoalDocument.render(modelPaused())))
        assertEquals("model", pause(restored)?.get("type")?.jsonPrimitive?.content)
        assertEquals(reason, pause(restored)?.get("reason")?.jsonPrimitive?.content)
        assertEquals(2, restored.roundsStarted)
    }

    @Test fun pausingAgainAsTheUserDoesNotInheritTheModelsReason() {
        val user = modelPaused().withState(GoalState.Paused, "session")
        val restored = requireNotNull(GoalDocument.parse(GoalDocument.render(user)))
        assertEquals("user", pause(restored)?.get("type")?.jsonPrimitive?.content)
        assertNull(pause(restored)?.get("reason"))
    }

    @Test fun resumeDoneAndClearDropTheCurrentPauseWithoutAdvancingARound() {
        for (state in listOf(GoalState.Active, GoalState.Done, GoalState.Dropped)) {
            val next = modelPaused().withState(state, "session")
            assertEquals(state, next.state)
            assertNull(pause(next))
            assertEquals(2, next.roundsStarted)
        }
    }
}
