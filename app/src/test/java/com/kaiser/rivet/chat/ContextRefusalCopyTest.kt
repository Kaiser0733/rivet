package com.kaiser.rivet.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

// Kaiser's ruling on the device, 2026-11-02: the refusal banner has to read as plain human words.
// No numbers, no "budget", no "token", no "context window", and no sending a user who has worked
// for hours off to a new conversation. These pins are the wording, and the words that must never
// come back into it.
class ContextRefusalCopyTest {
    private val family = listOf(contextUnavailableMessage())

    @Test fun aRefusalSaysWhatHappenedThatNothingWasLostAndOneThingToTry() {
        assertEquals(
            "This chat is too long for the model to read all at once, even after Rivet shortened it. " +
                "Your messages are safe. Try again, and if it keeps stopping here, remove the longest message.",
            contextUnavailableMessage())
    }

    @Test fun noRefusalQuotesANumberOrSpeaksJargon() {
        for (message in family) {
            assertFalse("a refusal must not quote a number: $message", message.any { it.isDigit() })
            for (word in listOf("token", "budget", "context window", "window", "capacity", "model context")) {
                assertFalse("a refusal must not say \"$word\": $message",
                    message.contains(word, ignoreCase = true))
            }
        }
    }

    @Test fun noRefusalTellsTheUserToAbandonTheConversation() {
        assertFalse(contextUnavailableMessage().contains("new conversation"))
    }
}
