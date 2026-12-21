package com.kaiser.rivet.agent

import com.kaiser.rivet.browser.BrowserTools
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.storage.UserPromptChoice
import com.kaiser.rivet.storage.UserPromptMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptSpineTest {
    private val tools = BrowserTools.definitions + AgentToolExecutor.definitions + GoalTool.definition
    private val strong = ProviderConfig(id = "fixture-astra", type = ProviderType.ChatGptPlan, name = "Display only",
        baseUrl = "https://api.openai.com/v1", model = "gpt-6.2-astra", reasoning = ReasoningLevel.Max)
    private val cheap = ProviderConfig(id = "fixture-river", type = ProviderType.OpenAiCompatible, name = "Display only",
        baseUrl = "https://api.river.ai/v1", model = "deepseek-ai/DeepSeek-V4.1-Flash-1017")
    private val local = ProviderConfig(id = "fixture-local", type = ProviderType.Local, name = "Display only",
        baseUrl = "local://", model = "Llama-3.2-1B-Instruct.gguf", manualContextWindowTokens = 4096)

    @Test fun cloudRoutesShareTheSameCoreWithoutOptionalGuidance() {
        val strongPrompt = PromptComposition.build(strong, true, tools, UserPromptChoice.Defaults)
        val cheapPrompt = PromptComposition.build(cheap, true, tools, UserPromptChoice.Defaults)
        val alternatePrompt = PromptComposition.build(
            strong.copy(baseUrl = "https://example.invalid/v1", reasoning = ReasoningLevel.Low),
            true, tools, UserPromptChoice.Defaults)
        assertEquals(strongPrompt.system, cheapPrompt.system)
        assertEquals(strongPrompt.system, alternatePrompt.system)
        assertEquals(strongPrompt.tools, cheapPrompt.tools)
        assertEquals(tools.map { it.name to it.parameters }, strongPrompt.tools.map { it.name to it.parameters })
        assertFalse(strongPrompt.system.contains("Check the actual exit status."))
        assertTrue(strongPrompt.system.contains("Check results for errors or truncation."))
        listOf("Current project:", "Granted folders:", "Full YOLO", "HOME and TMPDIR", "Today is", "gpt-6.2-astra")
            .forEach { assertFalse(it, strongPrompt.system.contains(it)) }
    }

    @Test fun blankAndCustomKeepTheSameCoreAndDoNotAddDefaultGuidance() {
        val written = "Keep  double spaces.\nExample: an apricot. "
        val custom = UserPromptChoice(UserPromptMode.Custom, written)
        for (route in listOf(strong, cheap, local, local.copy(manualContextWindowTokens = 8192))) {
            val blank = PromptComposition.build(route, true, tools, UserPromptChoice.Blank)
            val chosen = PromptComposition.build(route, true, tools, custom)
            assertFalse(blank.system.contains("Check the actual exit status."))
            assertFalse(chosen.system.contains("Check the actual exit status."))
            assertTrue(blank.system.contains("not permission") || blank.system.contains("not authority"))
            assertEquals(1, Regex(Regex.escape(written)).findAll(chosen.system).count())
            assertEquals(blank.tools, chosen.tools)
            assertEquals(route.type == ProviderType.Local, chosen.localWirePrepared)
            assertEquals(route.type == ProviderType.Local, chosen.localExactPrompt)
        }
    }

    @Test fun toolContractsDoNotBecomeGlobalWorkflow() {
        val request = PromptComposition.build(strong, true, tools, UserPromptChoice.Defaults)
        val goal = request.tools.single { it.name == GoalTool.NAME }
        assertTrue(goal.description.contains("with evidence"))
        assertTrue(goal.description.contains("with a blocker"))
        assertFalse(request.system.contains(GoalTool.NAME))
        assertTrue(request.tools.single { it.name == "present" }.description.contains(PRESENT_DELIVERABLES_RULE))
        assertTrue(request.tools.single { it.name == "open_url" }.description.contains("Handoff only."))
        assertFalse(request.system.contains("no headings"))
        assertTrue(request.system.contains("inspect the target") && request.system.contains("verify changes"))
    }
}
