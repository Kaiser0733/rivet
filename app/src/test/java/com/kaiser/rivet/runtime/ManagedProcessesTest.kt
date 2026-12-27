package com.kaiser.rivet.runtime

import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import com.kaiser.rivet.agent.AgentApprovalRequest
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolEffect
import com.kaiser.rivet.agent.AgentToolResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagedProcessesTest {
    @Test fun directStopCancelsOnlyTheSelectedForegroundCommand() {
        val processes = ManagedProcesses()
        val first = Job()
        val second = Job()
        val one = processes.registerCommand("pwd", "", "tree-one", "Project One", first)!!
        val two = processes.registerCommand("ls", "src", "tree-two", "Project Two", second)!!

        assertTrue(processes.ownsWorkspace(one, "tree-one"))
        assertFalse(processes.ownsWorkspace(one, "tree-two"))
        assertNull(processes.stopDescription(one, "tree-two"))
        assertEquals(listOf(two), processes.activeForWorkspace("tree-two").map { it.id })
        assertTrue(processes.stop(one))
        assertTrue(first.isCancelled)
        assertFalse(second.isCancelled)
        assertFalse(processes.stop("stale-id"))
        assertTrue("a repeated stop agrees with the Stopping row", processes.stop(one))
        processes.failCommand(one)
        assertEquals(ManagedProcessStatus.Stopped, processes.processes.value.single { it.id == one }.status)
        assertEquals(ManagedProcessStatus.Running, processes.processes.value.single { it.id == two }.status)
        assertTrue(ManagedProcesses().processes.value.isEmpty())
    }

    @Test fun processCapAndCompletedHistoryAreBounded() {
        val processes = ManagedProcesses()
        val previews = (1..ManagedProcesses.MAX_PERSISTENT_PROCESSES).map { index ->
            processes.registerPreview("tree", "Project", "index.html", "http://127.0.0.1:$index") {}
        }
        assertTrue(previews.all { it != null })
        assertNull(processes.registerPreview("tree", "Project", "index.html", "http://127.0.0.1:99") {})
        assertFalse(processes.canStartPersistent())
        val stopped = previews.first()!!
        assertTrue(processes.stop(stopped))
        processes.finishPreview(stopped)
        assertTrue(processes.canStartPersistent())
        assertEquals(ManagedProcessStatus.Stopped,
            processes.processes.value.single { it.id == stopped }.status)

        repeat(20) { index ->
            val job = Job()
            val id = processes.registerCommand("pwd", "", "tree", "Project", job)!!
            processes.finishCommand(id, RuntimeCommandResult(0, cwd = "", sync = "no_changes"))
        }
        assertTrue(processes.processes.value.size <= 8 + ManagedProcesses.MAX_PERSISTENT_PROCESSES)
    }

    @Test fun thermalThrottleLowersTheActiveLimitWithoutStoppingRunningWork() {
        val processes = ManagedProcesses()
        val first = Job()
        val second = Job()
        assertNotNull(processes.registerCommand("one", "", "tree", "Project", first))

        processes.setActiveLimit(1)
        assertNull(processes.registerCommand("two", "", "tree", "Project", second))
        assertFalse(first.isCancelled)

        processes.setActiveLimit(ManagedProcesses.MAX_ACTIVE_PROCESSES)
        assertNotNull(processes.registerCommand("three", "", "tree", "Project", second))
    }

    @Test fun backgroundProcessesSharePersistentSlotsAndAreStoppableByWorkspace() {
        val processes = ManagedProcesses()
        var stopped = 0
        val first = processes.registerBackground("npm run dev", "tree-a", "Project A") { stopped++ }!!
        assertEquals(ManagedProcessKind.Background, processes.info(first, "tree-a")!!.kind)
        assertEquals("Background command for Project A", processes.stopDescription(first, "tree-a"))
        assertEquals(1, processes.foregroundState.value.activeBackgrounds)
        assertTrue(processes.foregroundState.value.hasActiveWork)
        processes.updateBackgroundOutput(first, "ready", "warning")
        assertTrue(processes.info(first, "tree-a")!!.output.contains("ready"))

        processes.stopForWorkspace("tree-a")
        assertEquals(1, stopped)
        assertEquals(ManagedProcessStatus.Stopped, processes.info(first, "tree-a")!!.status)
        assertEquals(0, processes.foregroundState.value.activeBackgrounds)
    }

    @Test fun previewsAreReusablePerWorkspaceAndRootAndOthersAreStopped() {
        val processes = ManagedProcesses()
        val first = processes.registerPreview(
            "tree-a", "Project A", "index.html", "http://127.0.0.1:54001/",
            rootPath = "site",
        ) {}!!
        processes.markPreviewRunning(first)
        assertEquals(first, processes.previewFor("tree-a", "site")!!.id)
        assertNull(processes.previewFor("tree-a", "other"))
        assertNull(processes.previewFor("tree-b", "site"))

        var stoppedA = false
        var stoppedB = false
        val second = processes.registerPreview(
            "tree-b", "Project B", "index.html", "http://127.0.0.1:54002/",
            rootPath = "", stop = { stoppedB = true },
        )!!
        processes.stopForOtherWorkspaces("tree-a")
        assertTrue(stoppedB)
        assertFalse(stoppedA)
        assertEquals(first, processes.previewFor("tree-a", "site")!!.id)
        assertEquals(second, processes.processes.value.first { it.id == second }.id)
    }

    @Test fun commandDetailKeepsTheCompleteRedactedCommandButTheLabelStaysBounded() {
        val processes = ManagedProcesses()
        val longLine = "print " + "x".repeat(ManagedProcesses.MAX_LABEL_CHARS + 10)
        val id = processes.registerCommand("$longLine\necho token=hide-me", "", "tree", "Project", Job())!!
        val item = processes.processes.value.single { it.id == id }
        assertTrue(item.label.length <= ManagedProcesses.MAX_LABEL_CHARS)
        assertEquals("$longLine\necho token=[redacted]", item.commandForDisplay)
    }

    @Test fun outputAndDisplayMetadataAreBounded() {
        val processes = ManagedProcesses()
        val id = processes.registerCommand(
            "curl -u alice:secret https://user:pass@example.test/file token=secret",
            "", "tree", "Project", Job())!!
        val output = "x".repeat(20_000)
        processes.updateCommandOutput(id, output, "live error")
        val live = processes.processes.value.single()
        assertEquals(ManagedProcessStatus.Running, live.status)
        assertTrue(live.output.length <= ManagedProcesses.MAX_OUTPUT_CHARS)
        assertTrue(live.output.endsWith("live error"))
        processes.finishCommand(id, RuntimeCommandResult(0, output, cwd = "", sync = "no_changes"))
        val item = processes.processes.value.single()
        assertTrue(item.label.contains("[redacted]"))
        assertFalse(item.label.contains("alice:secret"))
        assertFalse(item.label.contains("user:pass"))
        assertTrue(item.output.length <= ManagedProcesses.MAX_OUTPUT_CHARS)
        assertEquals(ManagedProcessStatus.Completed, item.status)
        assertTrue(item.finishedAtMillis != null)
        processes.updateCommandOutput(id, "late display update", "")
        assertEquals(item, processes.processes.value.single())
    }

    @Test fun stopAllStopsOnlyRegisteredOperations() {
        val processes = ManagedProcesses()
        val command = Job()
        val commandId = processes.registerCommand("pwd", "", "tree", "Project", command)!!
        var previewStops = 0
        val previewId = processes.registerPreview("tree", "Project", "index.html",
            "http://127.0.0.1:42000/") { previewStops++ }!!
        processes.stopAll()
        assertTrue(command.isCancelled)
        assertEquals(1, previewStops)
        assertEquals(ManagedProcessStatus.Stopping,
            processes.processes.value.single { it.id == commandId }.status)
        assertEquals(ManagedProcessStatus.Stopped,
            processes.processes.value.single { it.id == previewId }.status)
        assertTrue(processes.processes.value.single { it.id == previewId }.finishedAtMillis != null)
    }

    @Test fun turnLifecycleTracksForegroundWorkAndStopAllCancelsActiveTurn() {
        val processes = ManagedProcesses()
        assertFalse(processes.hasForegroundWork())
        assertEquals(0, processes.activeTurnCount())
        var turnStops = 0
        val turnId = processes.startTurn { turnStops++ }
        assertTrue(processes.hasForegroundWork())
        assertEquals(1, processes.activeTurnCount())
        assertEquals(1, processes.foregroundState.value.activeTurns)
        assertTrue(processes.foregroundState.value.runStartedAt > 0L)
        assertTrue(processes.processes.value.isEmpty())
        assertFalse(processes.stopForegroundServiceIfIdle())

        processes.finishTurn(turnId)
        assertFalse(processes.hasForegroundWork())
        assertEquals(0, processes.activeTurnCount())
        assertTrue(processes.stopForegroundServiceIfIdle())
        assertEquals(0, turnStops)

        val secondTurn = processes.startTurn { turnStops++ }
        assertTrue(processes.hasForegroundWork())
        processes.stopAll()
        assertEquals(1, turnStops)
        assertFalse(processes.hasForegroundWork())
        processes.finishTurn(secondTurn)
        assertEquals(0, processes.activeTurnCount())
    }

    @Test fun stoppingActiveCommandCancelsItsAgentTurnWithoutSuccessResult() = runTest {
        val processes = ManagedProcesses()
        val call = AgentToolCall("cmd", "run_command", """{"command":"sleep 60"}""")
        val idReady = kotlinx.coroutines.CompletableDeferred<String>()
        val results = mutableListOf<AgentToolResult>()
        var modelRequests = 0
        val running = async {
            AgentLoop(
                requestModel = { _, _, _ -> modelRequests++; AgentResponse(toolCalls = listOf(call)) },
                prepareTool = { requested -> preparedCommand(requested) {
                    val id = processes.registerCommand("sleep 60", "", "tree", "Project",
                        currentCoroutineContext()[Job]!!)!!
                    idReady.complete(id)
                    try { awaitCancellation() }
                    finally { processes.failCommand(id) }
                } },
                requestApproval = { true },
                beforeMutation = { null },
            ).run(listOf(AgentMessage.user("Run command")), emptyList(), onMessage = { message ->
                results += message.toolResults
            })
        }
        yield()
        val processId = idReady.await()
        assertTrue(processes.stop(processId))
        try { running.await(); throw AssertionError("stopped agent turn returned normally") }
        catch (_: CancellationException) { }
        assertEquals(1, modelRequests)
        assertEquals(1, results.size)
        assertTrue(results.single().content.contains("interrupted"))
        assertTrue(results.none { !it.error })
    }

    private fun preparedCommand(call: AgentToolCall, action: suspend () -> Unit) =
        com.kaiser.rivet.agent.PreparedAgentTool(call,
            AgentApprovalRequest(call, "Run", "sleep 60"),
            effect = AgentToolEffect.ForegroundCommand) {
            action()
            AgentToolResult(call.id, call.name, "{}")
        }

    @Test fun aStoppingCommandStaysStoppableUntilItsCleanupFinishes() {
        val processes = ManagedProcesses()
        val id = processes.registerCommand("rm -rf build", "", "tree", "Project", Job())!!
        assertTrue(processes.stop(id))
        assertEquals(ManagedProcessStatus.Stopping, processes.info(id, "tree")!!.status)
        assertTrue(processes.activeForWorkspace("tree").any { it.id == id })
        assertNotNull(processes.stopDescription(id, "tree"))
        assertTrue("stop_process must not report no-longer-active for a listed row", processes.stop(id))
        processes.failCommand(id, stoppedBeforeStart = true)
        assertEquals(ManagedProcessStatus.Stopped, processes.info(id, "tree")!!.status)
        assertFalse(processes.activeForWorkspace("tree").any { it.id == id })
        assertFalse(processes.stop(id))
    }

    @Test fun failedPersistentPreviewStopStillReleasesPersistentSlot() {
        val processes = ManagedProcesses()
        val id = processes.registerPreview("ws", "Project", "index.html", "http://127.0.0.1:8080") {
            throw IllegalStateException("stop failed")
        }!!
        processes.markPreviewRunning(id)

        assertFalse(processes.stop(id))
        assertEquals(0, processes.activePersistentCount())
        assertTrue(processes.canStartPersistent())
        assertEquals(ManagedProcessStatus.Failed, processes.processes.value.single().status)
    }
}
