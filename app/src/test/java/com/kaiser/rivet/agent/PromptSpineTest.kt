package com.kaiser.rivet.agent

import com.kaiser.rivet.browser.BrowserTools
import com.kaiser.rivet.subagent.SubagentTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptSpineTest {
    private val tools = BrowserTools.definitions + AgentToolExecutor.definitions +
        SubagentTools.definitions + ArchiveRecall.definition

    @Test fun spineNamesTheModelAndKeepsVolatileFactsOut() {
        val text = PromptSpine.render(workspace = true, model = "deepseek-ai/DeepSeek-V4.1-Flash",
            phoneAccess = false)
        assertTrue(text.contains("You are Rivet's coding agent, running on deepseek-ai/DeepSeek-V4.1-Flash."))
        listOf("Current project:", "Granted folders:", "Approval prompts are on", "Full YOLO",
            "HOME and TMPDIR", "Today is").forEach { assertFalse(it, text.contains(it)) }
    }

    @Test fun theSpineSaysHowTheModelFinishesAGoal() {
        val text = PromptSpine.render(workspace = true, model = "test-model", phoneAccess = false)
        assertTrue(text.contains("update_goal"))
        assertTrue(text.contains("complete or pause it"))
    }

    @Test fun toolParagraphsRiseAndFallWithTheirTools() {
        val withTools = PromptSpine.render(workspace = true, model = "test-model", tools = tools)
        val readRule = "Read a file before overwriting or patching it"
        assertEquals(1, Regex(Regex.escape(ToolGuidance.EXIT_CODE)).findAll(withTools).count())
        assertTrue(withTools.contains(readRule))
        assertTrue(withTools.contains(PRESENT_DELIVERABLES_RULE))
        assertTrue(withTools.contains(ToolGuidance.BACKGROUND))
        assertTrue(withTools.contains(ToolGuidance.UNTRUSTED_WEB))

        val without = PromptSpine.render(workspace = true, model = "test-model", phoneAccess = false)
        assertFalse(without.contains(readRule))
        assertFalse(without.contains(PRESENT_DELIVERABLES_RULE))
        assertFalse(without.contains(ToolGuidance.EXIT_CODE))
    }

    @Test fun spineAndToolParagraphsStayInsideTheOwnersBudget() {
        val text = PromptSpine.render(workspace = true, model = "deepseek-ai/DeepSeek-V4.1-Flash",
            phoneAccess = true, tools = tools)
        println("assembled spine chars=${text.length} tools=${tools.size}")
        assertTrue("assembled spine is ${text.length} chars", text.length in 2_700..3_500)
    }
}
