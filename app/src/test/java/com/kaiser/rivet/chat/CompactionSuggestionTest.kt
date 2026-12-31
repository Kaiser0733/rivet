package com.kaiser.rivet.chat

import com.kaiser.rivet.provider.ModelContextLimit
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactionSuggestionTest {
    private val endpoint = "https://example.invalid"
    private fun config(window: Int) = ProviderConfig(
        "p", ProviderType.OpenAi, "Cloud", endpoint, "x",
        modelContextLimit = ModelContextLimit("x", endpoint, window),
    )

    @Test fun suggestsCompactionBeforeTheContextWindowIsFull() {
        val reading = contextReading(config(100_000), 82_000)
        val hint = compactionSuggestion(reading, tokenLimitPerMinute = null)
        assertTrue(hint.orEmpty(), "82%" in hint.orEmpty() && "Compact" in hint.orEmpty())
        assertNull(compactionSuggestion(contextReading(config(100_000), 50_000), null))
    }

    @Test fun suggestsCompactionWhenTheNextRequestIsLargeAgainstTheProviderTpmLimit() {
        val reading = contextReading(config(1_000_000), 450_000)
        val hint = compactionSuggestion(reading, tokenLimitPerMinute = 1_000_000)
        assertTrue(hint.orEmpty(),
            "450k" in hint.orEmpty() && "1M/min" in hint.orEmpty() && "Compact" in hint.orEmpty())
        assertNull(compactionSuggestion(contextReading(config(1_000_000), 100_000), 1_000_000))
    }

    @Test fun rateLimitCountdownIsTheLiveStatusInsteadOfThinking() {
        val label = liveStatusLabel("Rate limited · resuming in 12s", toolRunning = false,
            writing = false, waitingForApproval = false)
        assertEquals("Rate limited · resuming in 12s", label)
        assertEquals("Thinking", liveStatusLabel("Working on it…", false, false, false))
    }
}
