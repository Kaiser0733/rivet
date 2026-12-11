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

    @Test fun leanAndGuidedDifferInOptionalGuidanceOnly() {
        val lean = PromptComposition.build(strong, true, tools, UserPromptChoice.Defaults)
        val guided = PromptComposition.build(cheap, true, tools, UserPromptChoice.Defaults)
        assertEquals(PromptProfile.Lean, PromptComposition.profile(strong))
        assertEquals(PromptProfile.Guided, PromptComposition.profile(strong.copy(baseUrl = "https://example.invalid/v1")))
        assertEquals(PromptProfile.Guided, PromptComposition.profile(local))
        assertEquals(PromptProfile.Guided, PromptComposition.profile(strong.copy(reasoning = ReasoningLevel.Low)))
        assertEquals(lean.system + "\n\n" + PromptSpine.GUIDED, guided.system)
        assertEquals(lean.tools, guided.tools)
        assertEquals(tools.map { it.name to it.parameters }, lean.tools.map { it.name to it.parameters })
        assertTrue(PromptSpine.GUIDED.toByteArray(Charsets.UTF_8).size < 128)
        listOf("Current project:", "Granted folders:", "Full YOLO", "HOME and TMPDIR", "Today is", "gpt-6.2-astra")
            .forEach { assertFalse(it, lean.system.contains(it)) }
    }

    @Test fun blankAndCustomKeepTheSameCoreAndDoNotAddDefaultGuidance() {
        val written = "Keep  double spaces.\nExample: an apricot. "
        val custom = UserPromptChoice(UserPromptMode.Custom, written)
        for (route in listOf(strong, cheap, local, local.copy(manualContextWindowTokens = 8192))) {
            val blank = PromptComposition.build(route, true, tools, UserPromptChoice.Blank)
            val chosen = PromptComposition.build(route, true, tools, custom)
            assertFalse(blank.system.contains(PromptSpine.GUIDED))
            assertFalse(chosen.system.contains(PromptSpine.GUIDED))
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
