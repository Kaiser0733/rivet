package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AgentToolExecutor
import com.kaiser.rivet.agent.ArchiveRecall
import com.kaiser.rivet.agent.ContextBudget
import com.kaiser.rivet.browser.BrowserTools
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.subagent.SubagentTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoordinatorBudgetTest {
    @Test fun emptyCloudProjectLeavesAtLeastHalfOfASixteenThousandTokenWindowFree() {
        val tools = BrowserTools.definitions + AgentToolExecutor.definitions +
            SubagentTools.definitions + ArchiveRecall.definition
        val system = ChatViewModel.systemInstruction(workspace = true, model = "test-model",
            phoneAccess = true, tools = tools)
        val request = AgentRequest("test-model", emptyList(), system, ReasoningLevel.Default, tools)
        val estimate = ContextBudget.estimateRequestTokens(request)
        assertTrue("empty coordinator request costs $estimate tokens", estimate < 8_000)
        assertTrue(tools.size >= 45)
    }

    // The browser_read offset adds 31 tokens to the coordinator request.
    @Test fun emptyCloudProjectPinsTheDeviceBaseline() {
        assertEmptyCloudProjectBaseline("deepseek-ai/DeepSeek-V4.1-Flash", 7_935, expectedPercent = 50)
    }

    @Test fun emptyCloudProjectPinsTheSyntheticBaseline() {
        assertEmptyCloudProjectBaseline("test-model", 7_921, expectedPercent = 50)
    }

    private fun assertEmptyCloudProjectBaseline(model: String, expectedTokens: Long, expectedPercent: Int) {
        val config = ProviderConfig(id = "baseline", name = "Baseline", type = ProviderType.OpenAiCompatible,
            baseUrl = "https://example.invalid/v1", model = model, manualContextWindowTokens = 16_000)
        val tools = BrowserTools.definitions + AgentToolExecutor.definitions +
            SubagentTools.definitions + ArchiveRecall.definition
        val system = ChatViewModel.systemInstruction(workspace = true, model = config.model,
            phoneAccess = true, tools = tools)
        val request = AgentRequest(config.model, emptyList(), system, config.reasoning, tools)
        val systemBytes = system.toByteArray(Charsets.UTF_8).size
        val toolBytes = tools.sumOf {
            it.name.toByteArray(Charsets.UTF_8).size + it.description.toByteArray(Charsets.UTF_8).size +
                it.parameters.toString().toByteArray(Charsets.UTF_8).size
        }
        val framingBytes = 128 + 96 * tools.size
        val modelBytes = config.model.toByteArray(Charsets.UTF_8).size
        val historyBytes = "[]".length
        val baseline = (systemBytes + toolBytes + framingBytes + modelBytes + historyBytes + 2L) / 3L
        val reading = contextReadingForRequest(config, request)

        assertEquals(0, ContextBudget.attachedImageCount(request.messages))
        assertEquals(baseline, ContextBudget.estimateRequestTokens(request))
        assertEquals(baseline, reading.usedTokens)
        assertEquals(expectedTokens, reading.usedTokens)
        assertEquals(16_000, reading.contextWindow)
        assertEquals(expectedPercent, reading.percent)
        println("Empty cloud project: ${tools.size} tools, system=$systemBytes B, tools=$toolBytes B, " +
            "estimated framing=$framingBytes B, model=$modelBytes B, history=$historyBytes B, estimate=$baseline")
    }
}
