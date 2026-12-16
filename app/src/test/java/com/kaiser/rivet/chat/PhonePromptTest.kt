package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AgentToolError
import com.kaiser.rivet.local.LocalPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonePromptTest {
    @Test fun phoneSetupAdviceBelongsToTheRealCapabilityFailureNotTheSystem() {
        for (workspace in listOf(true, false)) {
            assertTrue(!ChatViewModel.systemInstruction(workspace, "test-model").contains("Settings → Phone access"))
        }
        assertTrue(AgentToolError.content("capability_addon_required").contains("Settings → Phone access → Advanced"))
    }

    @Test fun localPromptRequiresACloudModelEvenInCompactMode() {
        for (window in listOf(4096, 8192)) {
            val local = LocalPrompt.wire("Base", emptyList(), window, workspace = true)
            assertTrue(local.system.contains("Phone tools need a cloud model."))
        }
    }

    @Test fun phoneFailuresAndActivityHavePlainExplanations() {
        val error = AgentToolError.content("capability_addon_required")
        assertTrue(error.contains("Settings → Phone access → Advanced"))
        assertEquals("Opening an app…", ChatViewModel.activityFor("open_app"))
        assertEquals("Sharing…", ChatViewModel.activityFor("share_out"))
    }
}
