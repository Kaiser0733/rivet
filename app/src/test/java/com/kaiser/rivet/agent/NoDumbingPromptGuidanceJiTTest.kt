package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.storage.UserPromptChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoDumbingPromptGuidanceJiTTest {
    private val river = ProviderConfig("river", ProviderType.OpenAiCompatible, "River",
        "https://api.river.ai/v1", "deepseek-ai/DeepSeek-V4.1-Flash-1017")
    private val leanRoute = ProviderConfig("astra", ProviderType.ChatGptPlan, "Plan",
        "https://api.openai.com/v1", "gpt-6.2-astra", reasoning = ReasoningLevel.Max)

    @Test fun everyCloudRouteGetsOnlyTheCorePrompt() {
        val defaults = listOf(river, leanRoute).map {
            PromptComposition.build(it, workspace = true, emptyList(), UserPromptChoice.Defaults).system
        }
        assertEquals(defaults.first(), defaults.last())
        assertFalse(defaults.first().contains("Check the actual exit status."))
        assertFalse(defaults.first().contains("fetch the part you need"))
        assertTrue(defaults.first().contains("Check results for errors or truncation."))
        val blank = PromptComposition.build(river, true, emptyList(), UserPromptChoice.Blank).system
        assertEquals(defaults.first(), blank)
    }
}
