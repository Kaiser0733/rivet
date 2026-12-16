package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.RuntimeSnapshot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceLimitInstructionTest {

    private val briefing = ChatViewModel.systemInstruction(workspace = true, model = "test-model")

    @Test fun keepsWorkspaceLimitsOutOfTransportDetails() {
        assertTrue(briefing.contains("Rivet controls permissions and Undo"))
        listOf("50,000", "500 MB").forEach { assertFalse(it, briefing.contains(it)) }
        listOf("1 MiB", "16 MiB", "128 KiB", "120 seconds", "2000").forEach { assertFalse(it, briefing.contains(it)) }
    }

    @Test fun availabilityIsNotFrozenIntoTheStaticPrompt() {
        assertFalse(briefing.contains("Toolchain availability:"))
        assertFalse(briefing.contains("Python is not available"))
        assertFalse(briefing.contains("Git is not available"))
        assertFalse(briefing.contains("BusyBox applet farm is not available"))
    }

    @Test fun saysWhereUndoStopsInTheSessionSnapshot() {
        val snapshot = RuntimeSnapshot.render(RuntimeSnapshot.Facts(
            project = "bigproj", grants = emptyList(), autonomy = AutonomyMode.Ask, subagents = false),
            at = java.time.Instant.EPOCH)
        assertFalse(briefing.contains(".rivetignore"))
        assertTrue(snapshot.contains("outside the workspace and outside Undo"))
        assertFalse(briefing.contains("HOME and TMPDIR"))
    }

    @Test fun theNoWorkspaceBriefingClaimsNoProjectAccess() {
        val text = ChatViewModel.systemInstruction(workspace = false, model = "test-model")
        assertTrue(text.contains("No project is bound."))
        assertFalse(text.contains("16 MiB"))
    }
}
