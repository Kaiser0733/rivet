package com.kaiser.rivet.ui.processes

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.kaiser.rivet.runtime.InteractiveTerminalSession
import com.kaiser.rivet.runtime.ManagedProcessStatus
import com.kaiser.rivet.runtime.ManagedProcesses
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w320dp-h560dp")
class RunningToolsJiTTest {
    @get:Rule val compose = createComposeRule()

    private fun openTools(processes: ManagedProcesses) {
        compose.setContent {
            val terminal = InteractiveTerminalSession(rememberCoroutineScope(), { error("Unexpected terminal") })
            ToolsScreen(processes, terminal, {}, {}, null, emptyList(), { _, _ -> }, null)
        }
    }

    @Test fun stopIsVisibleWithoutExpandingAndTargetsOnlyTheDisplayedCommand() {
        val processes = ManagedProcesses()
        val first = Job()
        val second = Job()
        val one = requireNotNull(processes.registerCommand("sleep 90", "", "a", "Project A", first))
        val two = requireNotNull(processes.registerCommand("sleep 60", "", "b", "Project B", second))
        try {
            openTools(processes)
            compose.onNodeWithText("Running").assertIsDisplayed()
            compose.onNodeWithText("sleep 90").assertIsDisplayed()
            val index = processes.processes.value.indexOfFirst { it.id == one }
            compose.onAllNodesWithText("Stop")[index].assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertTrue(first.isCancelled)
            assertTrue(second.isActive)
            assertEquals(ManagedProcessStatus.Stopping, processes.info(one, "a")?.status)
            assertTrue("a repeated stop agrees with the Stopping row", processes.stop(one))
            processes.failCommand(one)
            compose.onNodeWithText("Stop").assertIsDisplayed()
            assertEquals(ManagedProcessStatus.Stopped, processes.info(one, "a")?.status)
            assertEquals(ManagedProcessStatus.Running, processes.info(two, "b")?.status)
            assertEquals(2, processes.processes.value.size)
        } finally {
            first.cancel()
            second.cancel()
        }
    }

    @Test fun terminalExplainsHowToOptInAndClearShellState() {
        openTools(ManagedProcesses())
        compose.onNodeWithText("rivet-session", substring = true).assertIsDisplayed()
        compose.onNodeWithText("rivet-reset", substring = true).assertIsDisplayed()
    }
}
