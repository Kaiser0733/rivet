package com.kaiser.rivet.agent

import com.kaiser.rivet.storage.AgentSessionCodec
import com.kaiser.rivet.provider.ProviderError
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.nio.file.Files
import org.junit.Test

class AgentLoopTest {
    @Test fun savedUnknownOutcomePreventsASecondNativeDispatchWithoutTheJournal() = runTest {
        val old = AgentToolCall("old", "open_file", """{"path":"note.txt"}""")
        val proposed = old.copy(id = "new")
        var calls = 0
        var sends = 0
        val initial = listOf(AgentMessage.user("Open the fixture note"),
            AgentMessage.assistant("", listOf(old)),
            AgentMessage.tools(listOf(AgentToolResult(old.id, old.name,
                AgentToolError.content("outcome_unknown"), error = true))))
        val result = AgentLoop(
            requestModel = { _, _, _ -> if (calls++ == 0) AgentResponse(toolCalls = listOf(proposed))
                else AgentResponse(text = "Check the note first") },
            prepareTool = { requested -> PreparedAgentTool(requested, null) {
                sends++
                AgentToolResult(requested.id, requested.name, "{}")
            } },
            requestApproval = { error("This fixture uses YOLO") },
        ).run(initial, emptyList(), currentAutonomyMode = { AutonomyMode.Yolo })
        assertEquals("The reopened loop must not repeat the possible native send", 0, sends)
        val receipt = result.messages.flatMap { it.toolResults }.single { it.callId == proposed.id }
        assertTrue(receipt.error && receipt.content.contains("outcome_unknown"))
    }

    @Test fun abandonedProjectAndTermuxCommandsReportTheTimeoutToTheModel() = runBlocking {
        for (name in listOf("run_command", "termux_command")) {
            assertProjectPhaseTimesOut(AgentToolCall("hung", name, """{"command":"sleep 99","timeout_ms":1000}"""),
                duringPreparation = false)
        }
    }

    @Test fun unresponsiveFileEditPreparationReportsTheTimeoutToTheModel() = runBlocking {
        assertProjectPhaseTimesOut(AgentToolCall("hung", "write_file", """{"path":"notes.txt"}"""),
            duringPreparation = true)
    }

    private suspend fun assertProjectPhaseTimesOut(call: AgentToolCall, duringPreparation: Boolean) =
        kotlinx.coroutines.coroutineScope {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            suspend fun hang() = withContext(NonCancellable) {
                entered.complete(Unit)
                release.await()
            }
            var requests = 0
            var toolResult: AgentToolResult? = null
            val loop = AgentLoop(
                requestModel = { messages, _, _ ->
                    if (requests++ == 0) AgentResponse(toolCalls = listOf(call))
                    else {
                        toolResult = messages.flatMap { it.toolResults }.single()
                        AgentResponse(text = "The operation timed out.")
                    }
                },
                prepareTool = {
                    if (duringPreparation) hang()
                    PreparedAgentTool(call, AgentApprovalRequest(call, "Run", "Fixture command")) {
                        if (!duringPreparation) hang()
                        AgentToolResult(call.id, call.name, "Late result")
                    }
                },
                requestApproval = { true },
            )
            val run = async(com.kaiser.rivet.runtime.TurnRunContext("fixture")) {
                loop.run(listOf(AgentMessage.user("Run the operation")), emptyList())
            }
            try {
                val started = kotlinx.coroutines.withTimeoutOrNull(10_000) { entered.await(); true }
                assertTrue("${call.name} never reached its blocked phase: ${toolResult?.content}", started == true)
                val result = kotlinx.coroutines.withTimeoutOrNull(8_000) { run.await() }
                assertEquals(AgentStopReason.Completed, result?.stopReason)
                val code = if (duringPreparation) "project_timeout"
                    else if (call.name == "termux_command") "termux_timeout"
                    else "command_timeout"
                assertTrue(toolResult?.content.orEmpty().contains(code))
            } finally {
                release.complete(Unit)
            }
        }

    @Test fun aHugeNonCommandResultIsStoredAndCanBeFetchedInFull() = runTest {
        val directory = Files.createTempDirectory("rivet-tool-output").toFile()
        try {
            val store = ToolOutputStore(directory)
            val full = "record-42 ".repeat(8_000)
            val fetched = StringBuilder()
            var requests = 0
            var storedId: String? = null
            val loop = AgentLoop(
                requestModel = { messages, _, _ ->
                    requests++
                    if (requests == 1) {
                        AgentResponse(toolCalls = listOf(AgentToolCall("big", "read_file", "{}")))
                    } else {
                        val results = messages.flatMap { it.toolResults }
                        val big = results.firstOrNull { it.callId == "big" }
                        if (big != null && storedId == null) {
                            val raw = big.content
                            assertFalse("the full body must not remain in the transcript", raw.contains(full))
                            assertTrue(raw.contains("\"output_id\""))
                            assertTrue(raw.contains("\"excerpt\""))
                            storedId = Regex("\"output_id\":\"([^\"]+)\"").find(raw)?.groupValues?.get(1)
                            assertTrue(storedId != null)
                        }
                        val last = results.lastOrNull()
                        val next = last?.content?.let {
                            Regex("\"next_offset\":(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull()
                        }
                        if (last?.name == "read_tool_output" && next == null) {
                            AgentResponse(text = "Done")
                        } else {
                            val offset = next ?: 0
                            AgentResponse(toolCalls = listOf(AgentToolCall("fetch-$offset", "read_tool_output",
                                """{"output_id":"${storedId}","offset":$offset,"limit":16000}""")))
                        }
                    }
                },
                prepareTool = { call ->
                    if (call.name == "read_file") {
                        PreparedAgentTool(call, null) {
                            AgentToolResult(call.id, call.name, full)
                        }
                    } else {
                        val offset = Regex("\"offset\":(\\d+)").find(call.arguments)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                        val end = minOf(full.length, offset + 16_000)
                        val content = full.substring(offset, end)
                        fetched.append(content)
                        PreparedAgentTool(call, null) {
                            AgentToolResult(call.id, call.name, buildString {
                                append("{\"content\":\"").append(content).append("\"")
                                if (end < full.length) append(",\"next_offset\":").append(end)
                                append("}")
                            })
                        }
                    }
                },
                requestApproval = { false },
                storeToolResult = { _, content -> store.save(content) },
            )

            val result = loop.run(listOf(AgentMessage.user("Inspect the file")), emptyList())

            assertEquals(AgentStopReason.Completed, result.stopReason)
            assertEquals(full, fetched.toString())
            assertTrue(store.read(requireNotNull(storedId)) == full)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun outputLimitRetriesOnceWithTheClampedCapAndNoDoubledText() = runTest {
        var requests = 0
        var clamped: Int? = null
        val loop = AgentLoop(
            requestModel = { _, _, _ ->
                requests++
                if (requests == 1) throw ProviderError.OutputLimitExceeded(4096, 16_384)
                assertEquals("the retry must use the learned cap", 4096, clamped)
                AgentResponse(text = "Done")
            },
            prepareTool = { error("no tools expected") },
            requestApproval = { false },
            applyOutputLimit = { clamped = it },
        )

        val result = loop.run(listOf(AgentMessage.user("Answer briefly")), emptyList())

        assertEquals(2, requests)
        assertEquals(4096, clamped)
        assertEquals("Done", result.messages.last().text)
        assertEquals("a retry must not duplicate the answer", 1,
            result.messages.count { it.text == "Done" })
    }

    @Test fun aPartialAnswerIsNeverRetriedAfterAnOutputLimit() = runTest {
        var requests = 0
        var clamped: Int? = null
        val loop = AgentLoop(
            requestModel = { _, _, onText ->
                requests++
                onText("Already visible")
                throw ProviderError.OutputLimitExceeded(4096, 16_384)
            },
            prepareTool = { error("no tools expected") },
            requestApproval = { false },
            applyOutputLimit = { clamped = it },
        )

        var failure: Throwable? = null
        try { loop.run(listOf(AgentMessage.user("Answer")), emptyList()) }
        catch (error: Throwable) { failure = error }

        assertTrue(failure is ProviderError.OutputLimitExceeded)
        assertEquals(1, requests)
        assertEquals(null, clamped)
    }

    @Test fun resumedWriteIsReportedAsAlreadyDoneAndNeverOverwritesTheFileAgain() = runTest {
        val file = kotlin.io.path.createTempFile().toFile()
        try {
            val write = AgentToolCall("first", "write_file",
                """{"path":"marker","content":"first write","expected_sha256":"old"}""")
            val messages = mutableListOf(AgentMessage.user("Write a marker"))
            var requests = 0
            var writes = 0
            fun loop(call: AgentToolCall, interrupt: Boolean) = AgentLoop(
                requestModel = { _, _, _ ->
                    if (requests++ == 0) AgentResponse(toolCalls = listOf(call))
                    else if (interrupt) throw kotlinx.coroutines.CancellationException("run interrupted")
                    else AgentResponse(text = "Finished")
                },
                prepareTool = { next ->
                    PreparedAgentTool(next, AgentApprovalRequest(next, "Write file", "marker")) {
                        writes++
                        file.writeText("first write")
                        AgentToolResult(next.id, next.name, "{}")
                    }
                },
                requestApproval = { true },
            )
            try {
                loop(write, interrupt = true).run(messages.toList(), emptyList(), onMessage = { messages += it })
            } catch (_: kotlinx.coroutines.CancellationException) { }
            assertEquals("first write", file.readText())
            file.writeText("independent edit")
            requests = 0
            val replay = write.copy(id = "retry",
                arguments = """{"expected_sha256":"new","content":"first write","path":"marker"}""")
            val result = loop(replay, interrupt = false).run(messages.toList(), emptyList())

            assertEquals(AgentStopReason.Completed, result.stopReason)
            assertEquals(1, writes)
            assertEquals("independent edit", file.readText())
            assertEquals("Already done · write_file",
                result.messages.flatMap { it.toolResults }.single { it.callId == "retry" }.summary)
        } finally {
            file.delete()
        }
    }

    @Test fun cancelledCommandSyncStopsBeforeTheNextModelRequest() = runTest {
        val call = AgentToolCall("command", "run_command", """{"command":"printf ok"}""")
        var requests = 0
        var syncStarted = false
        val cancellation = kotlinx.coroutines.CancellationException("Stop during mirror sync")
        val loop = AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = listOf(call)) else AgentResponse(text = "Continued")
            },
            prepareTool = {
                PreparedAgentTool(call, AgentApprovalRequest(call, "Run", "printf ok")) {
                    val sync = com.kaiser.rivet.runtime.syncAfterCommand {
                        syncStarted = true
                        throw cancellation
                    }
                    AgentToolResult(call.id, call.name, sync.state.name)
                }
            },
            requestApproval = { true },
        )
        try {
            loop.run(listOf(AgentMessage.user("Run a command")), emptyList())
            throw AssertionError("The turn returned after its mirror sync was cancelled")
        } catch (found: kotlinx.coroutines.CancellationException) {
            assertEquals(cancellation.message, found.message)
        }
        assertTrue("The command fixture must reach mirror sync", syncStarted)
        assertEquals(1, requests)
    }

    @Test fun downloadOverwriteKeepsExistingPathDestructiveApproval() = runTest {
        for (created in listOf(true, false)) {
            val download = AgentToolCall("download", "download_file", "{}")
            val deletion = AgentToolCall("delete", "delete_path", """{"path":"asset.bin"}""")
            val approvals = mutableListOf<AgentApprovalRequest>()
            var requests = 0
            val result = AgentLoop(
                requestModel = { _, _, _ ->
                    if (requests++ == 0) AgentResponse(toolCalls = listOf(download, deletion))
                    else AgentResponse(text = "Finished")
                },
                prepareTool = { call ->
                    val approval = AgentApprovalRequest(call, "Change", "asset.bin",
                        destructivePath = if (call == deletion) "asset.bin" else null)
                    PreparedAgentTool(call, approval) {
                        AgentToolResult(call.id, call.name,
                            if (call == download) """{"path":"asset.bin","created":$created}"""
                            else """{"path":"asset.bin"}""")
                    }
                },
                requestApproval = { approvals += it; true },
                describeDestructive = { it.copy(dangerous = true) },
            ).run(listOf(AgentMessage.user("Download then delete")), emptyList())
            assertEquals(AgentStopReason.Completed, result.stopReason)
            assertEquals(!created, approvals.single { it.call == deletion }.dangerous)
        }
    }

    @Test fun lifecycleTelemetryTracksAskDenialAutoBlockAndCallbackFailure() = runTest {
        suspend fun run(mode: AutonomyMode, allowed: Boolean = true,
                        blocker: String? = null, telemetryFails: Boolean = false): Pair<AgentRunResult, List<AgentToolLifecycleStage>> {
            val call = AgentToolCall("edit", "write_file", "{}")
            var requests = 0
            val events = mutableListOf<AgentToolLifecycleStage>()
            val result = AgentLoop(
                requestModel = { _, _, _ ->
                    requests++
                    if (requests == 1) AgentResponse(toolCalls = listOf(call)) else AgentResponse(text = "Finished")
                },
                prepareTool = { PreparedAgentTool(call, AgentApprovalRequest(call, "Edit", "file"),
                    effect = AgentToolEffect.WorkspaceMutation,
                    basicAutonomyRisk = BasicAutonomyRisk.Routine,
                    blockedReason = blocker) { AgentToolResult(call.id, call.name, "{}") } },
                requestApproval = { allowed },
                beforeMutation = { null },
            ).run(listOf(AgentMessage.user("Edit")), emptyList(), currentAutonomyMode = { mode },
                onToolLifecycle = { event ->
                    events += event.stage
                    if (telemetryFails) error("presentation callback failed")
                })
            return result to events
        }

        val (asked, askEvents) = run(AutonomyMode.Ask)
        assertEquals(AgentStopReason.Completed, asked.stopReason)
        assertEquals(listOf(AgentToolLifecycleStage.Queued, AgentToolLifecycleStage.AwaitingApproval,
            AgentToolLifecycleStage.Started, AgentToolLifecycleStage.Completed), askEvents)

        val (_, deniedEvents) = run(AutonomyMode.Ask, allowed = false)
        assertEquals(listOf(AgentToolLifecycleStage.Queued, AgentToolLifecycleStage.AwaitingApproval,
            AgentToolLifecycleStage.Denied), deniedEvents)

        val (automatic, autoEvents) = run(AutonomyMode.BasicYolo, telemetryFails = true)
        assertEquals(AgentStopReason.Completed, automatic.stopReason)
        assertEquals(listOf(AgentToolLifecycleStage.Queued, AgentToolLifecycleStage.Started,
            AgentToolLifecycleStage.Completed), autoEvents)

        val (blocked, blockedEvents) = run(AutonomyMode.Yolo, blocker = "approval_unavailable")
        assertEquals(AgentStopReason.Completed, blocked.stopReason)
        assertEquals(AgentToolLifecycleStage.Blocked, blockedEvents[1])
    }

    @Test fun cancellationEmitsCancelledLifecycleAfterStart() = runTest {
        val call = AgentToolCall("edit", "write_file", "{}")
        val events = mutableListOf<AgentToolLifecycleStage>()
        val running = async {
            AgentLoop(
                requestModel = { _, _, _ -> AgentResponse(toolCalls = listOf(call)) },
                prepareTool = { PreparedAgentTool(call, AgentApprovalRequest(call, "Edit", "file"),
                    effect = AgentToolEffect.WorkspaceMutation) { kotlinx.coroutines.awaitCancellation() } },
                requestApproval = { true },
            ).run(listOf(AgentMessage.user("Edit")), emptyList(), onToolLifecycle = { events += it.stage })
        }
        yield()
        running.cancelAndJoin()
        assertEquals(listOf(AgentToolLifecycleStage.Queued, AgentToolLifecycleStage.AwaitingApproval,
            AgentToolLifecycleStage.Started, AgentToolLifecycleStage.Cancelled), events)
    }

    @Test fun lifecycleCancellationIsNotSwallowed() = runTest {
        val call = AgentToolCall("edit", "write_file", "{}")
        var executed = false
        val running = async {
            AgentLoop(
                requestModel = { _, _, _ -> AgentResponse(toolCalls = listOf(call)) },
                prepareTool = { PreparedAgentTool(call, AgentApprovalRequest(call, "Edit", "file")) {
                    executed = true
                    AgentToolResult(call.id, call.name, "{}")
                } },
                requestApproval = { true },
            ).run(listOf(AgentMessage.user("Edit")), emptyList(),
                onToolLifecycle = { throw kotlinx.coroutines.CancellationException("observer stopped") })
        }
        try {
            running.await()
            throw AssertionError("lifecycle cancellation was swallowed")
        } catch (_: kotlinx.coroutines.CancellationException) { }
        assertTrue(running.isCancelled)
        assertFalse(executed)
    }

    @Test fun basicYoloMutationStillUsesCheckpoint() = runTest {
        val call = AgentToolCall("edit", "write_file", "{}")
        var approvals = 0
        var checkpoints = 0
        var executions = 0
        var requests = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                requests++
                if (requests == 1) AgentResponse(toolCalls = listOf(call)) else AgentResponse(text = "Updated the file.")
            },
            prepareTool = { PreparedAgentTool(call,
                AgentApprovalRequest(call, "Edit", "A.kt"),
                effect = AgentToolEffect.WorkspaceMutation,
                basicAutonomyRisk = BasicAutonomyRisk.Routine) {
                executions++
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = { approvals++; true },
            beforeMutation = { checkpoints++; null },
        ).run(listOf(AgentMessage.user("Edit it")), emptyList(), currentAutonomyMode = { AutonomyMode.BasicYolo })

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(0, approvals)
        assertEquals(1, checkpoints)
        assertEquals(1, executions)
        assertEquals(1, result.mutationsAttempted)
        assertEquals(1, result.mutationsCompleted)
    }

    @Test fun askToYoloMidRunStopsFurtherApprovalPrompts() = runTest {
        val calls = listOf(
            AgentToolCall("first", "write_file", "{}"),
            AgentToolCall("second", "write_file", "{}"),
        )
        var mode = AutonomyMode.Ask
        var requests = 0
        var approvals = 0
        var executions = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = calls)
                else AgentResponse(text = "Done")
            },
            prepareTool = { call -> PreparedAgentTool(call,
                AgentApprovalRequest(call, "Edit", "file"),
                effect = AgentToolEffect.WorkspaceMutation,
                basicAutonomyRisk = BasicAutonomyRisk.Routine) {
                executions++
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = {
                approvals++
                mode = AutonomyMode.Yolo
                true
            },
            beforeMutation = { null },
        ).run(listOf(AgentMessage.user("Edit")), emptyList(),
            currentAutonomyMode = { mode })

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(1, approvals)
        assertEquals(2, executions)
    }

    @Test fun yoloToAskMidRunRearmsApprovalPrompts() = runTest {
        val calls = listOf(
            AgentToolCall("first", "write_file", "{}"),
            AgentToolCall("second", "write_file", "{}"),
        )
        var mode = AutonomyMode.Yolo
        var requests = 0
        var approvals = 0
        var executions = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = calls)
                else AgentResponse(text = "Done")
            },
            prepareTool = { call -> PreparedAgentTool(call,
                AgentApprovalRequest(call, "Edit", "file"),
                effect = AgentToolEffect.WorkspaceMutation,
                basicAutonomyRisk = BasicAutonomyRisk.Routine) {
                executions++
                if (executions == 1) mode = AutonomyMode.Ask
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = { approvals++; true },
            beforeMutation = { null },
        ).run(listOf(AgentMessage.user("Edit")), emptyList(),
            currentAutonomyMode = { mode })

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(1, approvals)
        assertEquals(2, executions)
    }



    @Test fun aWorkspaceBlockerStillBlocksYoloMutation() = runTest {
        val call = AgentToolCall("edit", "write_file", "{}")
        var executions = 0
        var checkpoints = 0
        var requests = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                requests++
                if (requests == 1) AgentResponse(toolCalls = listOf(call))
                else AgentResponse(text = "Edited without undo")
            },
            prepareTool = { PreparedAgentTool(call, AgentApprovalRequest(call, "Edit", "A.kt"),
                effect = AgentToolEffect.WorkspaceMutation) {
                executions++
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = { error("YOLO does not request approval") },
            beforeMutation = { checkpoints++; "workspace_unavailable" },
        ).run(listOf(AgentMessage.user("Edit it")), emptyList(), currentAutonomyMode = { AutonomyMode.Yolo })

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(1, checkpoints)
        assertEquals(0, executions)
        assertTrue(result.messages.flatMap { it.toolResults }.single().content.contains("workspace_unavailable"))
    }

    @Test fun checkpointErrorsAndTimeoutsRunTheToolWithoutUndo() = runTest {
        for (failure in listOf(
            IllegalStateException("checkpoint failed"),
            com.kaiser.rivet.runtime.ProjectDeadlineExceeded(),
        )) {
            val call = AgentToolCall("edit", "write_file", "{}")
            var executions = 0
            var degraded = 0
            var after = 0
            var requests = 0
            val result = AgentLoop(
                requestModel = { _, _, _ ->
                    requests++
                    if (requests == 1) AgentResponse(toolCalls = listOf(call))
                    else AgentResponse(text = "Edited")
                },
                prepareTool = { PreparedAgentTool(call, AgentApprovalRequest(call, "Edit", "A.kt"),
                    effect = AgentToolEffect.WorkspaceMutation) {
                    executions++
                    AgentToolResult(call.id, call.name, """{"path":"A.kt"}""")
                } },
                requestApproval = { true },
                beforeMutation = { throw failure },
                afterMutation = { _, _ -> after++ },
                degradeCheckpoint = { degraded++ },
            ).run(listOf(AgentMessage.user("Edit it")), emptyList())

            assertEquals(AgentStopReason.Completed, result.stopReason)
            assertEquals("tool must still run", 1, executions)
            assertEquals(1, degraded)
            assertEquals(0, after)
            val tool = result.messages.flatMap { it.toolResults }.single()
            assertFalse(tool.error)
            assertFalse(tool.content.contains("checkpoint_unavailable"))
            assertFalse(tool.content.contains("project_timeout"))
        }
    }

    @Test fun unavailableCommandStopsBeforeApprovalExecutionOrFalseSuccess() = runTest {
        val call = AgentToolCall("run-1", "run_command", """{"command":"printf ok"}""")
        var modelRequests = 0
        var approvals = 0
        var executions = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                modelRequests++
                if (modelRequests == 1) AgentResponse(toolCalls = listOf(call))
                else AgentResponse(text = "The command completed successfully")
            },
            prepareTool = { PreparedAgentTool(call, AgentApprovalRequest(call, "Run", "printf ok")) {
                executions++
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = { approvals++; true },
            mutationBlocker = { "workspace_unavailable" },
        ).run(listOf(AgentMessage.user("Run command")), emptyList())

        assertEquals(2, modelRequests)
        assertEquals(0, approvals)
        assertEquals(0, executions)
        assertTrue(result.messages.any { it.text.contains("completed successfully") })
        assertTrue(result.messages.flatMap { it.toolResults }.single().content.contains("workspace_unavailable"))
    }

    @Test fun workspaceLostAfterApprovalStopsBeforeCommandExecution() = runTest {
        val call = AgentToolCall("run-1", "run_command", """{"command":"printf ok"}""")
        var requests = 0
        var approvals = 0
        var executions = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                requests++
                if (requests == 1) AgentResponse(toolCalls = listOf(call))
                else AgentResponse(text = "The command succeeded")
            },
            prepareTool = { PreparedAgentTool(call, AgentApprovalRequest(call, "Run", "printf ok")) {
                executions++
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = { approvals++; true },
            beforeMutation = { "workspace_unavailable" },
        ).run(listOf(AgentMessage.user("Run command")), emptyList())

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(1, approvals)
        assertEquals(0, executions)
        assertEquals(2, requests)
        assertTrue(result.messages.flatMap { it.toolResults }.single().content.contains("workspace_unavailable"))
    }
    @Test fun providerResourceExhaustionRetriesThenSurfaces() = runTest {
        var requests = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ -> requests++; throw ProviderError.ResourceExhausted() },
            prepareTool = { error("No tools") },
            requestApproval = { error("No approvals") },
        )
        try {
            loop.run(listOf(AgentMessage.user("Continue")), emptyList())
            error("Expected provider failure")
        } catch (_: ProviderError.ResourceExhausted) {
            assertEquals("five retries, then the provider error reaches the turn", 6, requests)
        }
    }

    @Test fun unsafeRuntimeEntryStopsBeforeAnotherModelTurn() = runTest {
        val call = AgentToolCall("read-1", "read_file", """{"path":"unsafe"}""")
        var requests = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                requests++
                if (requests == 1) AgentResponse(toolCalls = listOf(call))
                else AgentResponse(text = "I read the file successfully")
            },
            prepareTool = { requested -> PreparedAgentTool(requested, null) {
                AgentToolResult(requested.id, requested.name, AgentToolError.content("unsafe_entry"), error = true)
            } },
            requestApproval = { error("Read-only operation has no approval") },
        ).run(listOf(AgentMessage.user("Read it")), emptyList())

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(2, requests)
        assertTrue(result.messages.any { it.text.contains("read the file successfully") })
        assertTrue(result.messages.flatMap { it.toolResults }.single().error)
    }

    @Test fun repeatedSyncBlockReturnsToolResultsAndContinues() = runTest {
        val first = AgentToolCall("one", "run_command", """{"command":"pwd"}""")
        val second = first.copy(id = "two")
        var modelRequests = 0
        var approvals = 0
        var checkpoints = 0
        var executions = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                modelRequests++
                when (modelRequests) {
                    1 -> AgentResponse(toolCalls = listOf(first))
                    2 -> AgentResponse(toolCalls = listOf(second))
                    else -> AgentResponse(text = "Both commands were refused")
                }
            },
            prepareTool = { call -> PreparedAgentTool(call, AgentApprovalRequest(call, "Run", "pwd")) {
                executions++
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = { approvals++; true },
            mutationBlocker = { "sync_required" },
            beforeMutation = { checkpoints++; null },
        ).run(listOf(AgentMessage.user("Run pwd")), emptyList())
        val results = result.messages.flatMap { it.toolResults }
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(3, modelRequests)
        assertEquals(0, approvals)
        assertEquals(0, checkpoints)
        assertEquals(0, executions)
        assertEquals(listOf("one", "two"), results.map { it.callId })
        assertTrue(results[0].content.contains("safely reconcile"))
    }

    @Test fun changedBlockerStateAllowsCommandInLaterTurnAndRepeatedSuccessfulReads() = runTest {
        val calls = listOf(
            AgentToolCall("blocked", "run_command", """{"command":"pwd"}"""),
            AgentToolCall("resumed", "run_command", """{"command":"pwd"}"""),
            AgentToolCall("read1", "read_file", """{"path":"Main.kt"}"""),
            AgentToolCall("read2", "read_file", """{"path":"Main.kt"}"""),
        )
        var state = "sync_required"
        var executions = 0
        fun loop(responses: ArrayDeque<AgentResponse>) = AgentLoop(
            requestModel = { _, _, _ -> responses.removeFirst() },
            prepareTool = { call -> PreparedAgentTool(call,
                if (call.name == "run_command") AgentApprovalRequest(call, "Run", "pwd") else null) {
                executions++
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = { true },
            mutationBlocker = { if (state == "sync_required") "sync_required" else null },
        )
        val blocked = loop(ArrayDeque(listOf(
            AgentResponse(toolCalls = listOf(calls[0])),
            AgentResponse(text = "blocked"),
        ))).run(listOf(AgentMessage.user("Continue")), emptyList())
        assertEquals(AgentStopReason.Completed, blocked.stopReason)
        assertTrue(blocked.messages.flatMap { it.toolResults }.single().error)
        state = "ready"
        val result = loop(ArrayDeque(calls.drop(1).map { AgentResponse(toolCalls = listOf(it)) } +
            AgentResponse(text = "done"))).run(listOf(AgentMessage.user("Continue")), emptyList())
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(3, executions)
        assertEquals(0, result.messages.flatMap { it.toolResults }.count { it.error })
    }

    @Test fun alternatingIdenticalFailuresAllReturnToolResults() = runTest {
        val calls = listOf(
            AgentToolCall("a1", "read_file", """{"path":"A.kt"}"""),
            AgentToolCall("b1", "read_file", """{"path":"B.kt"}"""),
            AgentToolCall("a2", "read_file", """{"path":"A.kt"}"""),
        )
        var requested = 0
        var executed = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                if (requested < calls.size) AgentResponse(toolCalls = listOf(calls[requested++]))
                else AgentResponse(text = "Tried another file")
            },
            prepareTool = { call -> PreparedAgentTool(call, null) {
                executed++
                AgentToolResult(call.id, call.name, AgentToolError.content("invalid_path"), error = true)
            } },
            requestApproval = { error("No approval") },
        ).run(listOf(AgentMessage.user("Read the project")), emptyList())

        assertEquals(3, requested)
        assertEquals(3, executed)
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(3, result.messages.flatMap { it.toolResults }.size)
    }

    @Test fun repeatedDeterministicFailureKeepsDependentBatchSuffix() = runTest {
        val first = AgentToolCall("first", "read_file", """{"path":"A.kt"}""")
        val repeated = first.copy(id = "again")
        val later = AgentToolCall("later", "write_file", """{"path":"A.kt"}""")
        val responses = ArrayDeque(listOf(AgentResponse(toolCalls = listOf(first)),
            AgentResponse(toolCalls = listOf(repeated, later)),
            AgentResponse(text = "Both reads failed")))
        val executed = mutableListOf<String>()
        val result = AgentLoop(
            requestModel = { _, _, _ -> responses.removeFirst() },
            prepareTool = { call -> PreparedAgentTool(call, AgentApprovalRequest(call, "Use", "A.kt")) {
                executed += call.id
                AgentToolResult(call.id, call.name, AgentToolError.content("invalid_path"), true)
            } },
            requestApproval = { true },
        ).run(listOf(AgentMessage.user("Inspect, then edit")), emptyList())

        assertEquals(listOf("first", "again", "later"), executed)
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(listOf("first", "again", "later"),
            result.messages.flatMap { it.toolResults }.map { it.callId })
        assertTrue(result.messages.flatMap { it.toolResults }.all { it.error })
    }

    @Test fun unchangedSuccessfulRereadsKeepGoingWithAdvice() = runTest {
        var requested = 0
        var executed = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                requested++
                if (requested <= 16) AgentResponse(toolCalls = listOf(AgentToolCall("read-$requested",
                    "read_file", """{"path":"A.kt"}""")))
                else AgentResponse(text = "Read the same file 16 times")
            },
            prepareTool = { call -> PreparedAgentTool(call, null) {
                executed++
                AgentToolResult(call.id, call.name, """{"content":"same","sha256":"same"}""")
            } },
            requestApproval = { error("No approval") },
        ).run(listOf(AgentMessage.user("Inspect A.kt")), emptyList())

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(17, requested)
        assertEquals(16, executed)
        assertTrue(result.messages.any {
            it.internalContext?.content?.contains("repeating the exact same tool call") == true
        })
    }

    @Test fun relevantStateChangePermitsPreviouslyFailedCall() = runTest {
        val read = AgentToolCall("read-1", "read_file", """{"path":"A.kt"}""")
        val create = AgentToolCall("create", "create_file", """{"path":"A.kt"}""")
        val responses = ArrayDeque(listOf(AgentResponse(toolCalls = listOf(read)),
            AgentResponse(toolCalls = listOf(create)),
            AgentResponse(toolCalls = listOf(read.copy(id = "read-2"))),
            AgentResponse(text = "Done")))
        var state = "missing"
        var reads = 0
        val result = AgentLoop(
            requestModel = { _, _, _ -> responses.removeFirst() },
            prepareTool = { call -> PreparedAgentTool(call,
                if (call.name == "create_file") AgentApprovalRequest(call, "Create", "A.kt") else null) {
                if (call.name == "create_file") {
                    state = "created"
                    AgentToolResult(call.id, call.name, """{"path":"A.kt"}""")
                } else {
                    reads++
                    if (state == "missing") AgentToolResult(call.id, call.name,
                        AgentToolError.content("invalid_path"), error = true)
                    else AgentToolResult(call.id, call.name, """{"path":"A.kt","sha256":"abc"}""")
                }
            } },
            requestApproval = { true },
        ).run(listOf(AgentMessage.user("Create and inspect A.kt")), emptyList())

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(2, reads)
        assertEquals("Done", result.messages.last().text)
    }

    @Test fun overflowNeedsSmallerFullRequestBeforeRetry() = runTest {
        var requests = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ -> requests++; throw ProviderError.ContextOverflow() },
            prepareTool = { error("No tools") },
            requestApproval = { error("No approval") },
            compactContext = { messages, force -> if (force) messages.takeLast(1) else messages },
            contextFootprint = { 100_000L },
        )
        try {
            loop.run(listOf(AgentMessage.user("Old"), AgentMessage.user("Current")), emptyList())
            error("Expected context overflow")
        } catch (_: ProviderError.ContextOverflow) {
            assertEquals(1, requests)
        }
    }

    @Test fun summaryProviderFailureStillSendsTheMainRequest() = runTest {
        var requests = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ -> requests++; AgentResponse(text = "Done") },
            prepareTool = { error("No tools") },
            requestApproval = { error("No approval") },
            compactContext = { _, _ -> throw ProviderError.ResourceExhausted() },
        )
        val result = loop.run(listOf(AgentMessage.user("Continue")), emptyList())
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(1, requests)
    }

    @Test fun deniedMutationGetsItsOwnDecisionAfterOverflowCompaction() = runTest {
        val first = AgentToolCall("delete-1", "delete_path", """{"path":"A.kt"}""")
        val repeated = first.copy(id = "delete-2")
        var requests = 0
        var approvals = 0
        var executions = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ ->
                requests++
                when (requests) {
                    1 -> AgentResponse(toolCalls = listOf(first))
                    2 -> throw ProviderError.ContextOverflow()
                    3 -> AgentResponse(toolCalls = listOf(repeated))
                    else -> AgentResponse(text = "Left A.kt alone")
                }
            },
            prepareTool = { call -> PreparedAgentTool(call,
                AgentApprovalRequest(call, "Delete", "A.kt")) {
                executions++
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = { approvals++; false },
            compactContext = { messages, force -> if (force) messages.drop(1) else messages },
        )
        val result = loop.run(listOf(AgentMessage.user("Old " + "x".repeat(20_000)),
            AgentMessage.user("Delete A.kt")), emptyList())

        assertEquals(4, requests)
        assertEquals(2, approvals)
        assertEquals(0, executions)
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals("delete-2", result.messages.flatMap { it.toolResults }.last().callId)
    }

    @Test fun malformedCallsGetCorrelatedErrorsWhileTheValidSiblingRuns() = runTest {
        val calls = listOf(
            AgentToolCall("same", "delete_path", """{"path":"A.kt"}"""),
            AgentToolCall("same", "delete_path", """{"path":"B.kt"}"""),
            AgentToolCall("", "delete_path", "{}"),
            AgentToolCall("deep", "delete_path", "[".repeat(10_000) + "0" + "]".repeat(10_000)),
            AgentToolCall("valid", "read_file", "{}"),
        )
        val executed = mutableListOf<String>()
        var requests = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = calls) else AgentResponse(text = "Done")
            },
            prepareTool = { call -> PreparedAgentTool(call, null) {
                executed += call.id
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = { error("Invalid calls cannot reach approval") },
        )
        val result = loop.run(listOf(AgentMessage.user("Use tools")), emptyList())
        val assistant = result.messages.first { it.role == AgentRole.Assistant }
        val results = result.messages.flatMap { it.toolResults }
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(listOf("valid"), executed)
        assertEquals(assistant.toolCalls.map { it.id }, results.map { it.callId })
        assertEquals(5, results.map { it.callId }.toSet().size)
        assertTrue(results.take(3).all { it.error && it.content.contains("invalid_tool_call_id") })
        assertTrue(results[3].content.contains("invalid_arguments"))
    }

    @Test fun policyRefusalDoesNotConsumeTheNextToolResult() = runTest {
        val refused = AgentToolCall("write", "write_file", "{}")
        val allowed = AgentToolCall("read", "read_file", "{}")
        var requests = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = listOf(refused, allowed))
                else AgentResponse(text = "Done")
            },
            prepareTool = { call -> PreparedAgentTool(call, null) {
                check(call == allowed)
                AgentToolResult(call.id, call.name, """{"read":true}""")
            } },
            requestApproval = { error("No approval prompt was available") },
        ).run(listOf(AgentMessage.user("Read and write")), emptyList())

        val results = result.messages.flatMap { it.toolResults }
        assertEquals(listOf("write", "read"), results.map { it.callId })
        assertTrue(results[0].content.contains("approval_unavailable"))
        assertFalse(results[1].error)
    }

    @Test fun oversizedToolResultKeepsBothEndsWithoutChangingTheOutcome() = runTest {
        val call = AgentToolCall("read", "read_file", "{}")
        var requests = 0
        val output = "start" + "😀".repeat(10_000) + "end"
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = listOf(call))
                else AgentResponse(text = "Done")
            },
            prepareTool = { PreparedAgentTool(call, null) {
                AgentToolResult(call.id, call.name, output, summary = "Read file")
            } },
            requestApproval = { error("Read is automatic") },
        ).run(listOf(AgentMessage.user("Read a file")), emptyList())

        val retained = result.messages.flatMap { it.toolResults }.single()
        assertFalse(retained.error)
        assertTrue(retained.content.contains("truncated"))
        assertTrue(retained.content.contains("start"))
        assertTrue(retained.content.contains("end"))
        assertTrue(retained.content.toByteArray().size <= AgentLoop.MAX_TOOL_RESULT_BYTES)
        assertEquals("Read file", retained.summary)
    }

    @Test fun bracketCharactersInsideJsonStringDoNotCountAsNesting() = runTest {
        val path = "{".repeat(100) + "A.kt"
        val call = AgentToolCall("read", "read_file", """{"path":"$path"}""")
        val responses = ArrayDeque(listOf(AgentResponse(toolCalls = listOf(call)),
            AgentResponse(text = "Done")))
        val result = AgentLoop(
            requestModel = { _, _, _ -> responses.removeFirst() },
            prepareTool = { PreparedAgentTool(call, null) { AgentToolResult(call.id, call.name, "{}") } },
            requestApproval = { error("No approval") },
        ).run(listOf(AgentMessage.user("Inspect")), emptyList())

        assertEquals(AgentStopReason.Completed, result.stopReason)
    }

    @Test fun repeatedReadDoesNotSkipLaterMutationInSameToolBatch() = runTest {
        var requests = 0
        var writes = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                requests++
                when {
                    requests <= 15 -> AgentResponse(toolCalls = listOf(AgentToolCall(
                        "read-$requests", "read_file", """{"path":"A.kt"}""")))
                    requests == 16 -> AgentResponse(toolCalls = listOf(
                        AgentToolCall("read-16", "read_file", """{"path":"A.kt"}"""),
                        AgentToolCall("edit", "write_file", """{"path":"A.kt"}""")))
                    else -> AgentResponse(text = "Done")
                }
            },
            prepareTool = { call -> PreparedAgentTool(call,
                if (call.name == "write_file") AgentApprovalRequest(call, "Edit", "A.kt") else null) {
                if (call.name == "write_file") {
                    writes++
                    AgentToolResult(call.id, call.name, """{"path":"A.kt"}""")
                } else AgentToolResult(call.id, call.name,
                    """{"path":"A.kt","content":"same","sha256":"same"}""")
            } },
            requestApproval = { true },
        ).run(listOf(AgentMessage.user("Inspect then edit")), emptyList())

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(1, writes)
        assertEquals(17, requests)
    }

    @Test fun contextOverflowCompactsAndRetriesOnlyTheModelRequest() = runTest {
        val call = AgentToolCall("edit", "write_file", "{}")
        var requests = 0
        var mutations = 0
        val seen = mutableListOf<List<AgentMessage>>()
        val result = AgentLoop(
            requestModel = { messages, _, _ ->
                requests++
                seen += messages
                when (requests) {
                    1 -> AgentResponse(toolCalls = listOf(call))
                    2 -> throw ProviderError.ContextOverflow()
                    else -> AgentResponse(text = "done")
                }
            },
            prepareTool = { PreparedAgentTool(call, AgentApprovalRequest(call, "Edit", "file")) {
                mutations++
                AgentToolResult(call.id, call.name, "x".repeat(3_000))
            } },
            requestApproval = { true },
            compactContext = { messages, force -> if (force) messages.take(1) else messages },
        ).run(listOf(AgentMessage.user("edit")), emptyList())

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(3, requests)
        assertEquals(1, mutations)
        assertEquals(listOf(AgentMessage.user("edit")), seen.last())
    }

    @Test fun compactionReplacesOnlyActiveContextBeforeNextModelRequest() = runTest {
        val old = listOf(AgentMessage.user("older"), AgentMessage.assistant("done"), AgentMessage.user("current"))
        val seen = mutableListOf<List<AgentMessage>>()
        val persisted = mutableListOf<AgentMessage>()
        val result = AgentLoop(
            requestModel = { messages, _, _ -> seen += messages; AgentResponse(text = "next") },
            prepareTool = { error("No tools") },
            requestApproval = { error("No approvals") },
            compactContext = { messages, _ -> messages.takeLast(1) },
        ).run(old, emptyList(), onMessage = { persisted += it })

        assertEquals(listOf(AgentMessage.user("current")), seen.single())
        assertEquals(listOf(AgentMessage.assistant("next")), persisted)
        assertEquals(listOf(AgentMessage.user("current"), AgentMessage.assistant("next")), result.messages)
    }

    @Test fun automaticCompactionFailureLeavesTheRequestUsable() = runTest {
        var requests = 0
        val result = AgentLoop(
            requestModel = { _, _, _ -> requests++; AgentResponse(text = "Done") },
            prepareTool = { error("No tools") },
            requestApproval = { error("No approvals") },
            compactContext = { _, _ -> throw IllegalStateException("summary failed") },
        ).run(listOf(AgentMessage.user("continue")), emptyList())
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(1, requests)
    }

    @Test
    fun workspaceBlockerStopsApprovedMutationWithCorrelatedResult() = runTest {
        val call = AgentToolCall("edit", "write_file", "{}")
        var executions = 0
        var requests = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ ->
                requests++
                if (requests == 1) AgentResponse(toolCalls = listOf(call))
                else AgentResponse(text = "Edited")
            },
            prepareTool = { PreparedAgentTool(call, AgentApprovalRequest(call, "Edit", "file")) {
                executions++
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = { true },
            beforeMutation = { "workspace_unavailable" },
        )

        val result = loop.run(listOf(AgentMessage.user("edit")), emptyList())
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(0, executions)
        val correlated = result.messages.flatMap { it.toolResults }.single()
        assertEquals("edit", correlated.callId)
        assertTrue(correlated.error)
        assertTrue(correlated.content.contains("workspace_unavailable"))
    }

    @Test
    fun deniedCommandNeverStartsCheckpointOrExecution() = runTest {
        val call = AgentToolCall("command", "run_command", "{}")
        var checkpoints = 0
        var executions = 0
        val responses = ArrayDeque(listOf(AgentResponse(toolCalls = listOf(call)), AgentResponse(text = "Stopped")))
        val result = AgentLoop(
            requestModel = { _, _, _ -> responses.removeFirst() },
            prepareTool = { PreparedAgentTool(call, AgentApprovalRequest(call, "Run", "command")) {
                executions++
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = { false },
            beforeMutation = { checkpoints++; null },
        ).run(listOf(AgentMessage.user("run")), emptyList())

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(0, checkpoints)
        assertEquals(0, executions)
    }
    @Test
    fun createdPathStaysOrdinaryThroughRenameAndMoveButExistingDeleteIsDangerous() = runTest {
        val workspace = AgentToolExecutorTest.FakeWorkspace()
        val executor = AgentToolExecutor(workspace)
        val calls = listOf(
            AgentToolCall("create", "create_file", """{"path":"scratch.ts"}"""),
            AgentToolCall("rename", "rename_path", """{"path":"scratch.ts","new_name":"renamed.ts"}"""),
            AgentToolCall("move", "move_path", """{"path":"renamed.ts","destination":"tmp"}"""),
            AgentToolCall("delete-created", "delete_path", """{"path":"tmp/renamed.ts"}"""),
            AgentToolCall("delete-existing", "delete_path", """{"path":"Max.txt"}"""),
        )
        val responses = ArrayDeque(listOf(AgentResponse(toolCalls = calls), AgentResponse(text = "Done")))
        val approvals = mutableListOf<AgentApprovalRequest>()
        val result = AgentLoop(
            requestModel = { _, _, _ -> responses.removeFirst() },
            prepareTool = executor::prepare,
            requestApproval = { approvals += it; it.call.id != "delete-existing" },
            describeDestructive = executor::describeDestructive,
        ).run(listOf(AgentMessage.user("Test")), AgentToolExecutor.definitions)

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertFalse(approvals.first { it.call.id == "delete-created" }.dangerous)
        val existing = approvals.first { it.call.id == "delete-existing" }
        assertTrue(existing.dangerous)
        assertTrue(existing.title.contains("existing file"))
        assertTrue(existing.detail.contains("80,106 bytes"))
        assertTrue(existing.detail.contains("most recent 3"))
        assertEquals(1, workspace.deletes)
        assertTrue(result.messages.flatMap { it.toolResults }.last().error)
    }

    @Test
    fun deleteApprovalStatesRecentUndoInsteadOfPermanentForProjectFiles() = runBlocking {
        val workspace = AgentToolExecutorTest.FakeWorkspace()
        val executor = AgentToolExecutor(workspace)
        val call = AgentToolCall("delete-existing", "delete_path", """{"path":"Max.txt"}""")
        val prepared = executor.prepare(call)
        val approval = requireNotNull(prepared?.approval)
        val described = executor.describeDestructive(approval)

        assertTrue(described.detail, described.detail.contains("most recent 3"))
        assertFalse(described.detail, described.detail.contains("Deletion is permanent"))
    }

    // Rivet never mirrors repository metadata into the project folder, so Undo has
    // nothing to put back. The approval has to say that instead of promising Undo.
    @Test
    fun deleteApprovalSaysRepositoryMetadataCannotBeUndone() = runBlocking {
        val executor = AgentToolExecutor(AgentToolExecutorTest.FakeWorkspace())
        val call = AgentToolCall("delete-git", "delete_path", """{"path":".git/index"}""")
        val approval = requireNotNull(executor.prepare(call)?.approval)
        val described = executor.describeDestructive(approval)

        assertTrue(described.detail, described.detail.contains("cannot be undone"))
        assertFalse(described.detail, described.detail.contains("most recent 3"))
    }

    // Ignored build folders are left out of the snapshot to stay inside the entry
    // cap, so the Undo promise has to carry that limit.
    @Test
    fun deleteApprovalNamesIgnoredFoldersAndSymlinksAsUncovered() = runBlocking {
        val executor = AgentToolExecutor(AgentToolExecutorTest.FakeWorkspace())
        val call = AgentToolCall("delete-ignored", "delete_path",
            """{"path":"node_modules/pkg/index.js"}""")
        val approval = requireNotNull(executor.prepare(call)?.approval)
        val described = executor.describeDestructive(approval)

        assertTrue(described.detail, described.detail.contains("ignored build folders"))
        assertTrue(described.detail, described.detail.contains("symlinks"))
        assertTrue(described.detail, described.detail.contains("most recent 3"))
    }

    @Test
    fun deletingAgentCreatedDirectoryUsesStrongerApproval() = runTest {
        val workspace = AgentToolExecutorTest.FakeWorkspace()
        val executor = AgentToolExecutor(workspace)
        val calls = listOf(
            AgentToolCall("mkdir", "create_directory", """{"path":".rivet-test"}"""),
            AgentToolCall("rmdir", "delete_path", """{"path":".rivet-test"}"""),
        )
        val responses = ArrayDeque(listOf(AgentResponse(toolCalls = calls), AgentResponse(text = "Stopped")))
        val approvals = mutableListOf<AgentApprovalRequest>()

        val result = AgentLoop(
            requestModel = { _, _, _ -> responses.removeFirst() },
            prepareTool = executor::prepare,
            requestApproval = { approvals += it; it.call.id != "rmdir" },
            describeDestructive = executor::describeDestructive,
        ).run(listOf(AgentMessage.user("Clean up test files")), AgentToolExecutor.definitions)

        assertEquals(AgentStopReason.Completed, result.stopReason)
        val removal = approvals.single { it.call.id == "rmdir" }
        assertTrue(removal.dangerous)
        assertTrue(removal.title.contains("folder"))
        assertTrue(removal.detail.contains("files added outside Rivet"))
        assertEquals(0, workspace.deletes)
    }

    @Test
    fun movedExistingPathRemainsDangerousAndGateBlocksExecutionUntilResolved() = runTest {
        val workspace = AgentToolExecutorTest.FakeWorkspace()
        val executor = AgentToolExecutor(workspace)
        val gate = AgentApprovalGate()
        val move = AgentToolCall("move-existing", "move_path", """{"path":"Max.txt","destination":"tmp"}""")
        val delete = AgentToolCall("delete-existing", "delete_path", """{"path":"tmp/Max.txt"}""")
        val responses = ArrayDeque(listOf(AgentResponse(toolCalls = listOf(move, delete)), AgentResponse(text = "Done")))
        val approvals = mutableListOf<AgentApprovalRequest>()
        val running = async {
            AgentLoop(
                requestModel = { _, _, _ -> responses.removeFirst() },
                prepareTool = executor::prepare,
                requestApproval = { approvals += it; gate.await(it) },
                describeDestructive = executor::describeDestructive,
            ).run(listOf(AgentMessage.user("Move")), AgentToolExecutor.definitions)
        }
        yield()
        assertEquals("move-existing", gate.pending.value?.call?.id)
        assertEquals(0, workspace.deletes)
        assertTrue(gate.grant(gate.pending.value!!.approvalToken))
        yield()
        assertEquals("delete-existing", gate.pending.value?.call?.id)
        assertTrue(approvals.last().dangerous)
        assertEquals(0, workspace.deletes)
        val deleteToken = gate.pending.value!!.approvalToken
        assertTrue(gate.resolve(deleteToken, false))
        assertFalse(gate.resolve(deleteToken, true))
        assertEquals(0, workspace.deletes)
        assertEquals(AgentStopReason.Completed, running.await().stopReason)
    }
    @Test
    fun textResponseCompletesTurn() = runTest {
        val requests = mutableListOf<List<AgentMessage>>()
        val loop = AgentLoop(
            requestModel = { messages, _, onText ->
                requests += messages
                onText("Finished")
                AgentResponse(text = "Finished")
            },
            prepareTool = { error("No tool should be prepared") },
            requestApproval = { error("No approval should be requested") },
        )
        val initial = listOf(AgentMessage.user("Inspect the project"))

        val result = loop.run(initial, emptyList())

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(1, result.modelIterations)
        assertEquals(initial, requests.single())
        assertEquals(
            initial + AgentMessage.assistant("Finished"),
            result.messages,
        )
    }

    @Test
    fun readResultReturnsToSameModelBeforeFinalResponse() = runTest {
        val call = AgentToolCall("call-1", "read_file", """{"path":"src/Main.kt"}""")
        val responses = ArrayDeque(
            listOf(
                AgentResponse(toolCalls = listOf(call)),
                AgentResponse(text = "The entry point is small."),
            ),
        )
        val requests = mutableListOf<List<AgentMessage>>()
        var executions = 0
        val loop = AgentLoop(
            requestModel = { messages, _, _ ->
                requests += messages
                responses.removeFirst()
            },
            prepareTool = { requested ->
                assertEquals(call, requested)
                PreparedAgentTool(requested, approval = null) {
                    executions++
                    AgentToolResult(
                        callId = requested.id,
                        name = requested.name,
                        content = """{"path":"src/Main.kt","text":"fun main() = Unit"}""",
                        summary = "Read  src/Main.kt",
                    )
                }
            },
            requestApproval = { error("Read-only tools do not need approval") },
        )

        val result = loop.run(
            listOf(AgentMessage.user("Inspect the entry point")),
            emptyList(),
        )

        assertEquals(1, executions)
        assertEquals(2, requests.size)
        assertEquals(call, requests[1][1].toolCalls.single())
        assertEquals("call-1", requests[1][2].toolResults.single().callId)
        assertEquals("The entry point is small.", result.messages.last().text)
        assertEquals(2, result.modelIterations)
        assertEquals(1, result.toolCalls)
        assertEquals(AgentStopReason.Completed, result.stopReason)
    }

    @Test
    fun eachDeniedMutationIsDecidedOnItsOwn() = runTest {
        val call = AgentToolCall(
            "first",
            "delete_path",
            """{"path":"src/Old.kt"}""",
        )
        val repeated = call.copy(id = "second", arguments = """{ "path" : "src/Old.kt" }""")
        val responses = ArrayDeque(
            listOf(
                AgentResponse(toolCalls = listOf(call)),
                AgentResponse(toolCalls = listOf(repeated)),
                AgentResponse(text = "I left the file unchanged."),
            ),
        )
        var approvals = 0
        var executions = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ -> responses.removeFirst() },
            prepareTool = { requested ->
                PreparedAgentTool(
                    requested,
                    AgentApprovalRequest(requested, "Delete", "src/Old.kt"),
                ) {
                    executions++
                    AgentToolResult(requested.id, requested.name, "{}")
                }
            },
            requestApproval = {
                approvals++
                false
            },
        )

        val result = loop.run(listOf(AgentMessage.user("Remove the old file")), emptyList())

        assertEquals("each call gets its own decision", 2, approvals)
        assertEquals(0, executions)
        assertEquals(2, result.messages.flatMap { it.toolResults }.count { it.error })
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertTrue(result.messages.flatMap { it.toolResults }.last().content.contains("denied"))
    }

    @Test fun reorderedMutationArgumentsAreDecidedAgain() = runTest {
        val first = AgentToolCall("one", "move_path", """{"path":"A.kt","destination":"B.kt"}""")
        val second = AgentToolCall("two", "move_path", """{"destination":"B.kt","path":"A.kt"}""")
        val responses = ArrayDeque(listOf(AgentResponse(toolCalls = listOf(first)),
            AgentResponse(toolCalls = listOf(second)), AgentResponse(text = "Left A.kt alone")))
        var approvals = 0
        var executions = 0
        val result = AgentLoop(
            requestModel = { _, _, _ -> responses.removeFirst() },
            prepareTool = { call -> PreparedAgentTool(call, AgentApprovalRequest(call, "Move", "A.kt")) {
                executions++
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = { approvals++; false },
        ).run(listOf(AgentMessage.user("Move A.kt")), emptyList())

        assertEquals("reordered arguments still need their own decision", 2, approvals)
        assertEquals(0, executions)
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals("two", result.messages.flatMap { it.toolResults }.last().callId)
    }

    @Test fun denialRemainsDurableWhenStopArrivesImmediatelyAfterDecision() = runTest {
        val call = AgentToolCall("delete", "delete_path", """{"path":"A.kt"}""")
        val completed = mutableListOf<AgentMessage>()
        var executions = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ -> AgentResponse(toolCalls = listOf(call)) },
            prepareTool = { PreparedAgentTool(call, AgentApprovalRequest(call, "Delete", "A.kt")) {
                executions++
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = {
                currentCoroutineContext().cancel()
                false
            },
        )
        val running = async {
            loop.run(listOf(AgentMessage.user("Delete A.kt")), emptyList(), onMessage = { completed += it })
        }
        running.join()

        assertEquals(0, executions)
        assertEquals("delete", completed.last().toolResults.single().callId)
        assertTrue(completed.last().toolResults.single().content.contains("denied"))
    }

    @Test
    fun cancellationKeepsCompletedTextButNoIncompleteToolCall() = runTest {
        val completed = mutableListOf<AgentMessage>()
        val loop = AgentLoop(
            requestModel = { _, _, onText ->
                onText("Partial answer")
                awaitCancellation()
            },
            prepareTool = { error("No complete tool call exists") },
            requestApproval = { error("No approval should be requested") },
        )
        val running = async {
            loop.run(
                listOf(AgentMessage.user("Inspect")),
                emptyList(),
                onMessage = { completed += it },
            )
        }
        yield()

        running.cancelAndJoin()

        assertEquals(listOf(AgentMessage.assistant("Partial answer", interrupted = true)), completed)
    }

    @Test
    fun cancellationBeforeAnswerKeepsTheReasoningPrefixAndMarksItInterrupted() = runTest {
        val completed = mutableListOf<AgentMessage>()
        val loop = AgentLoop(
            requestModel = { _, _, _ -> awaitCancellation() },
            prepareTool = { error("No complete tool call exists") },
            requestApproval = { error("No approval should be requested") },
        )
        val running = async {
            loop.run(
                listOf(AgentMessage.user("Inspect")),
                emptyList(),
                onMessage = { completed += it },
                reasoningNow = {
                    AgentReasoning("deepseek", "deepseek-chat",
                        listOf(AgentReasoningBlock("Read the parser first.")))
                },
            )
        }
        yield()

        running.cancelAndJoin()

        assertEquals(1, completed.size)
        assertTrue(completed.single().interrupted)
        assertEquals("Read the parser first.", requireNotNull(completed.single().reasoning).text)
        assertEquals("", completed.single().text)
    }

    @Test
    fun interruptedReasoningIsAddedAfterCompletedToolMessages() = runBlocking {
        val persisted = mutableListOf<AgentMessage>()
        var requests = 0
        val call = AgentToolCall("read-1", "read_file", """{"path":"A.kt"}""")
        val loop = AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = listOf(call))
                else awaitCancellation()
            },
            prepareTool = { prepared -> PreparedAgentTool(prepared, null) {
                AgentToolResult(prepared.id, prepared.name, "class A")
            } },
            requestApproval = { true },
        )
        val running = async {
            loop.run(
                listOf(AgentMessage.user("Inspect")),
                emptyList(),
                onMessage = { persisted += it },
                reasoningNow = {
                    AgentReasoning("deepseek", "deepseek-chat",
                        listOf(AgentReasoningBlock("Second step.")))
                },
            )
        }
        while (requests < 2) yield()
        running.cancelAndJoin()

        assertEquals(AgentRole.Tool, persisted[persisted.size - 2].role)
        val interrupted = persisted.last()
        assertEquals(AgentRole.Assistant, interrupted.role)
        assertTrue(interrupted.interrupted)
        assertEquals("Second step.", requireNotNull(interrupted.reasoning).text)
    }

    @Test
    fun providerErrorMidStreamPersistsPartialTextBeforeRethrowing() = runTest {
        val completed = mutableListOf<AgentMessage>()
        val loop = AgentLoop(
            requestModel = { _, _, onText ->
                onText("Half-written ")
                onText("answer")
                throw ProviderError.Network("reset")
            },
            prepareTool = { error("No complete tool call exists") },
            requestApproval = { error("No approval should be requested") },
        )

        try {
            loop.run(
                listOf(AgentMessage.user("Explain")),
                emptyList(),
                onMessage = { completed += it },
            )
            error("Expected network error to propagate")
        } catch (_: ProviderError.Network) {
            // expected
        }

        assertEquals(1, completed.size)
        assertTrue(completed.single().text.startsWith("Half-written answer"))
        assertTrue(completed.single().text, completed.single().text.contains("incomplete", ignoreCase = true))
    }

    @Test
    fun incompleteGenerationMarksThePartialAssistantReplyAsIncomplete() = runTest {
        val completed = mutableListOf<AgentMessage>()
        val loop = AgentLoop(
            requestModel = { _, _, onText ->
                onText("Half-written ")
                onText("answer")
                throw ProviderError.IncompleteGeneration(reason = "network")
            },
            prepareTool = { error("No complete tool call exists") },
            requestApproval = { error("No approval should be requested") },
        )

        try {
            loop.run(
                listOf(AgentMessage.user("Explain")),
                emptyList(),
                onMessage = { completed += it },
            )
            error("Expected incomplete generation to propagate")
        } catch (_: ProviderError.IncompleteGeneration) {
            // expected
        }

        assertEquals(1, completed.size)
        assertTrue(completed.single().text, completed.single().text.contains("incomplete", ignoreCase = true))
    }

    @Test
    fun lengthCutToolCallKeepsTextAndContinuesWithSmallerPiecesResult() = runTest {
        var requests = 0
        var executions = 0
        val seenMessages = mutableListOf<List<AgentMessage>>()
        val persisted = mutableListOf<AgentMessage>()
        val loop = AgentLoop(
            requestModel = { messages, _, onText ->
                requests++
                seenMessages += messages
                if (requests == 1) {
                    onText("Writing the file in parts.")
                    throw ProviderError.IncompleteGeneration(
                        reason = "length",
                        partialText = "Writing the file in parts.",
                        truncatedToolCalls = listOf(AgentToolCall("call-big", "write_file", "{}")),
                    )
                } else {
                    val smallCall = AgentToolCall("call-small", "write_file", """{"path":"A.kt","content":"part 1"}""")
                    if (requests == 2) AgentResponse(toolCalls = listOf(smallCall))
                    else AgentResponse(text = "Done in smaller pieces.")
                }
            },
            prepareTool = { call ->
                PreparedAgentTool(call, AgentApprovalRequest(call, "Write", "A.kt")) {
                    executions++
                    AgentToolResult(call.id, call.name, """{"path":"A.kt"}""")
                }
            },
            requestApproval = { true },
        )

        val result = loop.run(
            listOf(AgentMessage.user("Write A.kt")),
            emptyList(),
            onMessage = { persisted += it },
        )

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(3, requests)
        assertEquals(1, executions)
        assertEquals("Writing the file in parts.", seenMessages[1][1].text)
        assertEquals(listOf(AgentToolCall("call-big", "write_file", "{}")), seenMessages[1][1].toolCalls)
        val recoveryResult = seenMessages[1][2].toolResults.single()
        assertEquals("call-big", recoveryResult.callId)
        assertTrue(recoveryResult.error)
        assertTrue(recoveryResult.content.contains("output_token_limit"))
        assertTrue(recoveryResult.content.contains("smaller pieces"))
        assertEquals("Done in smaller pieces.", result.messages.last().text)
    }

    @Test
    fun workspaceReplacementRejectsEveryUnstartedCall() = runTest {
        val calls = listOf(
            AgentToolCall("one", "read_file", """{"path":"A.kt"}"""),
            AgentToolCall("two", "delete_path", """{"path":"B.kt"}"""),
        )
        var preparations = 0
        var workspaceCurrent = true
        val loop = AgentLoop(
            requestModel = { _, _, _ -> workspaceCurrent = false; AgentResponse(toolCalls = calls) },
            prepareTool = {
                preparations++
                error("A changed workspace must not prepare a tool")
            },
            requestApproval = { error("No approval should survive replacement") },
            workspaceIsCurrent = { workspaceCurrent },
        )

        val result = loop.run(listOf(AgentMessage.user("Inspect")), emptyList())

        assertEquals(0, preparations)
        assertEquals(AgentStopReason.WorkspaceChanged, result.stopReason)
        val rejected = result.messages.last().toolResults
        assertEquals(listOf("one", "two"), rejected.map { it.callId })
        assertTrue(rejected.all { it.error && "workspace_changed" in it.content })
    }

    @Test
    fun approvedMutationExecutesOnceThenContinues() = runTest {
        val call = AgentToolCall("edit-1", "write_file", "{}")
        val responses = ArrayDeque(listOf(AgentResponse(toolCalls = listOf(call)), AgentResponse(text = "Done.")))
        var executions = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ -> responses.removeFirst() },
            prepareTool = { requested -> PreparedAgentTool(
                requested,
                AgentApprovalRequest(requested, "Edit", "src/Main.kt"),
            ) {
                executions++
                AgentToolResult(requested.id, requested.name, "{\"ok\":true}")
            } },
            requestApproval = { true },
        )

        val result = loop.run(listOf(AgentMessage.user("Edit it")), emptyList())

        assertEquals(1, executions)
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals("edit-1", result.messages[2].toolResults.single().callId)
    }

    @Test
    fun multipleCallsKeepProviderOrderAndCorrelation() = runTest {
        val calls = listOf(
            AgentToolCall("a", "read_file", "{}"),
            AgentToolCall("b", "search_files", "{}"),
        )
        val responses = ArrayDeque(listOf(AgentResponse(toolCalls = calls), AgentResponse(text = "Done")))
        val executed = mutableListOf<String>()
        val loop = AgentLoop(
            requestModel = { _, _, _ -> responses.removeFirst() },
            prepareTool = { call -> PreparedAgentTool(call, null) {
                executed += call.id
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = { error("No approval") },
        )

        val result = loop.run(listOf(AgentMessage.user("Inspect")), emptyList())

        assertEquals(listOf("a", "b"), executed)
        assertEquals(listOf("a", "b"), result.messages[2].toolResults.map { it.callId })
    }

    @Test
    fun largeReadsDoNotStarveLaterSmallToolsOrApprovedMutation() = runTest {
        val calls = (1..10).map { AgentToolCall("read-$it", "read_file", """{"path":"A.kt"}""") } + listOf(
            AgentToolCall("list", "list_directory", "{}"),
            AgentToolCall("search", "search_files", """{"query":"content"}"""),
            AgentToolCall("edit", "write_file", """{"path":"A.kt","content":"new","expected_sha256":"${"a".repeat(64)}"}"""),
        )
        val responses = ArrayDeque(listOf(AgentResponse(toolCalls = calls), AgentResponse(text = "Finished")))
        val executed = mutableListOf<String>()
        val workspace = AgentToolExecutorTest.FakeWorkspace(text = "文".repeat(30_000))
        val executor = AgentToolExecutor(workspace)
        var approvals = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ -> responses.removeFirst() },
            prepareTool = { call ->
                val prepared = executor.prepare(call)
                PreparedAgentTool(call, prepared.approval, prepared.resultContentLimitBytes) {
                    executed += call.id
                    prepared.execute()
                }
            },
            requestApproval = { approvals++; true },
        )

        val result = loop.run(listOf(AgentMessage.user("Inspect and edit")), emptyList())
        val toolResults = result.messages.flatMap { it.toolResults }
        assertTrue(toolResults.sumOf { it.content.toByteArray(Charsets.UTF_8).size } > 64 * 1024)
        assertEquals(calls.map { it.id }, executed)
        assertEquals(executed, toolResults.map { it.callId })
        assertTrue(toolResults.none { it.error })
        assertEquals(1, approvals)
        assertEquals(1, workspace.writes)
        assertEquals(AgentStopReason.Completed, result.stopReason)
        AgentSessionCodec.encode(result.messages)
    }

    @Test
    fun sixtyCallsAcrossThirtyIterationsCompleteNormally() = runTest {
        var requests = 0
        var executions = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ < 30) AgentResponse(toolCalls = (1..2).map {
                    AgentToolCall("$requests-$it", "list_directory", "{}")
                }) else AgentResponse(text = "Finished")
            },
            prepareTool = { call -> PreparedAgentTool(call, null) {
                executions++
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = { error("No approval") },
        )
        val result = loop.run(listOf(AgentMessage.user("Inspect")), emptyList())
        assertEquals(60, executions)
        assertEquals(31, result.modelIterations)
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertTrue(result.messages.flatMap { it.toolResults }.none { it.error })
    }

    @Test
    fun oversizedIndividualResultBecomesCorrelatedStructuredError() = runTest {
        val call = AgentToolCall("giant", "search_files", "{}")
        val responses = ArrayDeque(listOf(
            AgentResponse(toolCalls = listOf(call)),
            AgentResponse(toolCalls = listOf(AgentToolCall("small", "list_directory", "{}"))),
            AgentResponse(text = "Recovered"),
        ))
        val loop = AgentLoop(
            requestModel = { _, _, _ -> responses.removeFirst() },
            prepareTool = { requested -> PreparedAgentTool(requested, null) {
                AgentToolResult(requested.id, requested.name, if (requested.id == "giant") "x".repeat(100_000) else "{}")
            } },
            requestApproval = { error("No approval") },
        )

        val result = loop.run(listOf(AgentMessage.user("Search")), emptyList())
        val limited = result.messages.flatMap { it.toolResults }.first()

        assertEquals("giant", limited.callId)
        assertFalse("the tool's successful status survives the size truncation", limited.error)
        assertTrue(limited.content.contains("\"truncated\":true"))
        assertTrue(limited.content.contains("\"head\""))
        assertTrue(limited.content.contains("\"tail\""))
        assertTrue(limited.content.toByteArray(Charsets.UTF_8).size <= 24 * 1024)
        assertEquals("Recovered", result.messages.last().text)
        assertEquals("{}", result.messages.flatMap { it.toolResults }.last().content)
    }



    @Test
    fun smallMutationFitsNearSessionCapWithoutMaximumReadReserve() = runTest {
        val call = AgentToolCall("create", "create_file", """{"path":"A.kt"}""")
        val initial = listOf(AgentMessage.user("x".repeat(600_000)))
        val executor = AgentToolExecutor(AgentToolExecutorTest.FakeWorkspace())
        val responses = ArrayDeque(listOf(AgentResponse(toolCalls = listOf(call)), AgentResponse(text = "Finished")))
        var durable = initial
        var approvals = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ -> responses.removeFirst() },
            prepareTool = executor::prepare,
            requestApproval = { approvals++; true },
        )
        val result = loop.run(initial, emptyList(), onMessage = { message ->
            val candidate = durable + message
            AgentSessionCodec.encode(candidate)
            durable = candidate
        })
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(1, approvals)
        assertTrue(durable.flatMap { it.toolResults }.none { it.error })
        assertEquals(result.messages, durable)
    }





    @Test
    fun executionFailureBecomesCorrelatedToolError() = runTest {
        val call = AgentToolCall("bad", "read_file", "{}")
        val responses = ArrayDeque(listOf(AgentResponse(toolCalls = listOf(call)), AgentResponse(text = "Recovered")))
        val loop = AgentLoop(
            requestModel = { _, _, _ -> responses.removeFirst() },
            prepareTool = { requested -> PreparedAgentTool(requested, null) { error("boom") } },
            requestApproval = { error("No approval") },
        )

        val result = loop.run(listOf(AgentMessage.user("Inspect")), emptyList())

        val failure = result.messages[2].toolResults.single()
        assertEquals("bad", failure.callId)
        assertTrue(failure.error)
        assertTrue("tool_failed" in failure.content)
        assertEquals(AgentStopReason.Completed, result.stopReason)
    }

    @Test
    fun workspaceChangeWhileAwaitingApprovalPreventsMutation() = runTest {
        val call = AgentToolCall("edit", "write_file", "{}")
        var current = true
        var executions = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ -> AgentResponse(toolCalls = listOf(call)) },
            prepareTool = { requested -> PreparedAgentTool(
                requested,
                AgentApprovalRequest(requested, "Edit", "A.kt"),
            ) {
                executions++
                AgentToolResult(requested.id, requested.name, "{}")
            } },
            requestApproval = { current = false; true },
            workspaceIsCurrent = { current },
        )

        val result = loop.run(listOf(AgentMessage.user("Edit")), emptyList())

        assertEquals(0, executions)
        assertEquals(AgentStopReason.WorkspaceChanged, result.stopReason)
        assertTrue("workspace_changed" in result.messages.last().toolResults.single().content)
    }

    @Test
    fun cancellationWhileWaitingForApprovalStartsNoMutation() = runTest {
        val entered = CompletableDeferred<Unit>()
        val completed = mutableListOf<AgentMessage>()
        var executions = 0
        val calls = listOf(
            AgentToolCall("edit", "delete_path", "{}"),
            AgentToolCall("next", "write_file", "{}"),
        )
        val loop = AgentLoop(
            requestModel = { _, _, _ -> AgentResponse(toolCalls = calls) },
            prepareTool = { requested -> PreparedAgentTool(
                requested,
                AgentApprovalRequest(requested, "Delete", "A.kt"),
            ) {
                executions++
                AgentToolResult(requested.id, requested.name, "{}")
            } },
            requestApproval = { entered.complete(Unit); awaitCancellation() },
        )
        val running = async {
            loop.run(
                listOf(AgentMessage.user("Delete")),
                emptyList(),
                onMessage = { completed += it },
            )
        }
        entered.await()

        running.cancelAndJoin()

        assertEquals(0, executions)
        val results = completed.flatMap { it.toolResults }
        assertEquals(listOf("edit", "next"), results.map { it.callId })
        assertTrue(results.all { it.error && "cancelled" in it.content })
    }

    @Test
    fun cancellationInsideApprovedExecutionKeepsUnknownOutcomeAndCorrelatesBatch() = runTest {
        val entered = CompletableDeferred<Unit>()
        val completed = mutableListOf<AgentMessage>()
        val calls = listOf(
            AgentToolCall("read", "read_file", "{}"),
            AgentToolCall("edit", "write_file", "{}"),
            AgentToolCall("later", "list_directory", "{}"),
        )
        var possibleEffect = false
        var laterExecutions = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ -> AgentResponse(toolCalls = calls) },
            prepareTool = { call -> PreparedAgentTool(
                call,
                if (call.name == "write_file") AgentApprovalRequest(call, "Edit", "A.kt") else null,
            ) {
                when (call.name) {
                    "write_file" -> {
                        possibleEffect = true
                        entered.complete(Unit)
                        awaitCancellation()
                    }
                    "list_directory" -> {
                        laterExecutions++
                        AgentToolResult(call.id, call.name, "{}")
                    }
                    else -> AgentToolResult(call.id, call.name, "{}")
                }
            } },
            requestApproval = { true },
        )
        val running = async {
            loop.run(listOf(AgentMessage.user("Edit")), emptyList(), onMessage = { completed += it })
        }
        entered.await()

        running.cancelAndJoin()

        val results = completed.flatMap { it.toolResults }
        assertTrue(possibleEffect)
        assertEquals(0, laterExecutions)
        assertEquals(calls.map { it.id }, results.map { it.callId })
        assertFalse(results[0].error)
        assertTrue(results[1].content.contains("interrupted"))
        assertTrue(results[1].content.contains("outcome is unknown"))
        assertTrue(results[2].content.contains("cancelled"))
    }

    @Test
    fun stopStillCancelsAfterMoreThanFiftyOperations() = runTest {
        val entered = CompletableDeferred<Unit>()
        val completed = mutableListOf<AgentMessage>()
        var executions = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ -> AgentResponse(toolCalls = listOf(
                AgentToolCall("read-${executions + 1}", "read_file", "{}"),
            )) },
            prepareTool = { call -> PreparedAgentTool(call, null) {
                if (++executions == 60) {
                    entered.complete(Unit)
                    awaitCancellation()
                }
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = { error("No approval") },
        )
        val running = async {
            loop.run(listOf(AgentMessage.user("Inspect")), emptyList(), onMessage = { completed += it })
        }
        entered.await()
        running.cancelAndJoin()
        assertEquals(60, executions)
        assertEquals(59, completed.flatMap { it.toolResults }.count { !it.error })
        assertEquals("read-60", completed.last().toolResults.single().callId)
        assertTrue("cancelled" in completed.last().toolResults.single().content)
    }

    @Test
    fun noIterationWatchdogAfterTwoHundredTurns() = runTest {
        var requests = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ ->
                requests++
                if (requests <= 205) AgentResponse(toolCalls = listOf(
                    AgentToolCall("c-$requests", "read_file", "{}")))
                else AgentResponse(text = "Finished after $requests requests")
            },
            prepareTool = { call -> PreparedAgentTool(call, null) {
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = { error("No approval") },
        )

        val result = loop.run(listOf(AgentMessage.user("Loop")), emptyList())

        assertEquals(206, requests)
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(205, result.toolCalls)
    }

    @Test
    fun oversizedToolBatchExecutesWithStableCorrelation() = runTest {
        val calls = (1..1001).map { AgentToolCall("c-$it", "read_file", "{}") }
        var executions = 0
        var requests = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ ->
                requests++
                if (requests == 1) AgentResponse(toolCalls = calls)
                else AgentResponse(text = "Done")
            },
            prepareTool = { call -> PreparedAgentTool(call, null) {
                executions++
                AgentToolResult(call.id, call.name, "{}")
            } },
            requestApproval = { error("No approval") },
        )

        val result = loop.run(listOf(AgentMessage.user("Loop")), emptyList())

        assertEquals(1001, executions)
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(calls.map { it.id }, result.messages.flatMap { it.toolResults }.map { it.callId })
    }

    @Test
    fun conflictResultCanBeFollowedByReadAndFinalResponse() = runTest {
        val patch = AgentToolCall("patch", "apply_patch", "{}")
        val read = AgentToolCall("read", "read_file", "{}")
        val responses = ArrayDeque(listOf(
            AgentResponse(toolCalls = listOf(patch)),
            AgentResponse(toolCalls = listOf(read)),
            AgentResponse(text = "Recovered"),
        ))
        val loop = AgentLoop(
            requestModel = { _, _, _ -> responses.removeFirst() },
            prepareTool = { call -> PreparedAgentTool(
                call,
                if (call.name == "apply_patch") AgentApprovalRequest(call, "Edit", "A.kt") else null,
            ) {
                if (call.name == "apply_patch") AgentToolResult(
                    call.id, call.name, "{\"error\":\"conflict\"}", error = true,
                ) else AgentToolResult(call.id, call.name, "{\"text\":\"new\"}")
            } },
            requestApproval = { true },
        )

        val result = loop.run(listOf(AgentMessage.user("Patch")), emptyList())

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertTrue(result.messages.flatMap { it.toolResults }.first().error)
        assertEquals("Recovered", result.messages.last().text)
    }

    @Test
    fun cancellationAfterMutationCommitPersistsItsResult() = runTest {
        val committed = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val completed = mutableListOf<AgentMessage>()
        val call = AgentToolCall("edit", "write_file", "{}")
        val loop = AgentLoop(
            requestModel = { _, _, _ -> AgentResponse(toolCalls = listOf(call)) },
            prepareTool = { requested -> PreparedAgentTool(
                requested,
                AgentApprovalRequest(requested, "Edit", "A.kt"),
            ) {
                withContext(NonCancellable) {
                    committed.complete(Unit)
                    release.await()
                    AgentToolResult(requested.id, requested.name, "{\"ok\":true}")
                }
            } },
            requestApproval = { true },
        )
        val running = async {
            loop.run(
                listOf(AgentMessage.user("Edit")),
                emptyList(),
                onMessage = { completed += it },
            )
        }
        committed.await()

        running.cancel()
        release.complete(Unit)
        running.cancelAndJoin()

        val result = completed.flatMap { it.toolResults }.single()
        assertEquals("edit", result.callId)
        assertTrue(!result.error && "ok" in result.content)
    }

    @Test
    fun duplicateTruncatedToolCallIdsAreDeduplicatedAndRenameCreatedFolderIsNotDeleteFolder() = runTest {
        var turns = 0
        val approvalTitles = mutableListOf<String>()
        val loop = AgentLoop(
            requestModel = { _, _, _ ->
                turns++
                when (turns) {
                    1 -> throw ProviderError.IncompleteGeneration(
                        reason = "length",
                        partialText = "Calling",
                        truncatedToolCalls = listOf(
                            AgentToolCall("dup", "write_file", "{}"),
                            AgentToolCall("dup", "write_file", "{}"),
                        ),
                    )
                    2 -> AgentResponse(toolCalls = listOf(
                        AgentToolCall("c1", "create_directory", """{"path":"tmp"}"""),
                    ))
                    3 -> AgentResponse(toolCalls = listOf(
                        AgentToolCall("c2", "rename_path", """{"path":"tmp","new_name":"renamed"}"""),
                    ))
                    else -> AgentResponse(text = "Done")
                }
            },
            prepareTool = { call ->
                val destructive = if (call.name == "rename_path") "tmp" else null
                PreparedAgentTool(
                    call,
                    AgentApprovalRequest(call, "Action ${call.name}", "detail", destructivePath = destructive),
                    effect = if (destructive != null) AgentToolEffect.DestructiveWorkspaceMutation
                    else AgentToolEffect.WorkspaceMutation,
                ) { AgentToolResult(call.id, call.name, """{"ok":true}""") }
            },
            requestApproval = { req ->
                approvalTitles += req.title
                true
            },
        )

        val result = loop.run(listOf(AgentMessage.user("Go")), emptyList())

        assertEquals(AgentStopReason.Completed, result.stopReason)
        val truncatedCallIds = result.messages[1].toolCalls.map { it.id }
        assertEquals(listOf("dup", "dup_2"), truncatedCallIds)
        assertEquals(truncatedCallIds, result.messages[2].toolResults.map { it.callId })
        assertTrue(approvalTitles.none { it == "Delete folder?" })
    }

    @Test
    fun afterMutationRunsOnSuccessFailureAndCancellationOnlyAfterNullBeforeMutation() = runTest {
        val recorded = mutableListOf<Pair<String, AgentToolResult?>>()
        var turn = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ ->
                when (++turn) {
                    1 -> AgentResponse(toolCalls = listOf(
                        AgentToolCall("r1", "read_file", "{}"),
                        AgentToolCall("w1", "write_file", "{}"),
                        AgentToolCall("w2", "write_file", "{}"),
                        AgentToolCall("w3", "write_file", "{}"),
                        AgentToolCall("w4", "write_file", "{}"),
                    ))
                    else -> AgentResponse(text = "Done")
                }
            },
            prepareTool = { call ->
                PreparedAgentTool(
                    call,
                    AgentApprovalRequest(call, "Act", call.id),
                    effect = if (call.id == "r1") AgentToolEffect.ReadOnly else AgentToolEffect.WorkspaceMutation,
                ) {
                    when (call.id) {
                        "w1" -> AgentToolResult(call.id, call.name, """{"ok":true}""")
                        "w2" -> AgentToolResult(call.id, call.name, """{"error":"write_failed"}""", error = true)
                        "w3" -> throw IllegalStateException("disk error")
                        else -> AgentToolResult(call.id, call.name, """{"ok":true}""")
                    }
                }
            },
            requestApproval = { true },
            beforeMutation = { call -> if (call.id == "w4") "outside_file_scope" else null },
            afterMutation = { call, result -> recorded += call.id to result },
        )

        val completed = loop.run(listOf(AgentMessage.user("Run")), emptyList())
        assertEquals(AgentStopReason.Completed, completed.stopReason)
        assertEquals(listOf("w1", "w2", "w3"), recorded.map { it.first })
        assertEquals(false, recorded[0].second?.error)
        assertEquals(true, recorded[1].second?.error)
        assertEquals(null, recorded[2].second)

        val cancelRecorded = mutableListOf<Pair<String, AgentToolResult?>>()
        var cleanupCancellable = false
        val started = CompletableDeferred<Unit>()
        val cancelling = async {
            AgentLoop(
                requestModel = { _, _, _ ->
                    AgentResponse(toolCalls = listOf(AgentToolCall("wc", "write_file", "{}")))
                },
                prepareTool = { call ->
                    PreparedAgentTool(
                        call,
                        AgentApprovalRequest(call, "Edit", "A.kt"),
                        effect = AgentToolEffect.WorkspaceMutation,
                    ) {
                        started.complete(Unit)
                        awaitCancellation()
                    }
                },
                requestApproval = { true },
                beforeMutation = { null },
                afterMutation = { call, result ->
                    cleanupCancellable = !currentCoroutineContext().isActive
                    cancelRecorded += call.id to result
                },
            ).run(listOf(AgentMessage.user("Cancel me")), emptyList())
        }
        started.await()
        cancelling.cancelAndJoin()
        assertEquals(listOf("wc" to null), cancelRecorded)
        assertTrue(cleanupCancellable)
    }

    @Test fun repeatedIdenticalFailureGetsAdviceAndTurnContinues() = runTest {
        val call = AgentToolCall("edit", "write_file", """{"path":"Main.kt"}""")
        var requests = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                requests++
                if (requests <= 3) AgentResponse(toolCalls = listOf(call))
                else AgentResponse(text = "Tried a different edit")
            },
            prepareTool = {
                PreparedAgentTool(call, AgentApprovalRequest(call, "Edit", "Main.kt"),
                    effect = AgentToolEffect.WorkspaceMutation) {
                    AgentToolResult(call.id, call.name,
                        """{"error":"invalid_arguments","required_action":"Fix the arguments."}""",
                        error = true, summary = "Failed  write_file")
                }
            },
            requestApproval = { true },
        ).run(listOf(AgentMessage.user("Edit")), emptyList(), currentAutonomyMode = { AutonomyMode.Yolo })

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(4, requests)
        assertTrue(result.messages.any {
            it.internalContext?.content?.contains("repeating the exact same tool call") == true
        })
        assertEquals(3, result.messages.flatMap { it.toolResults }.size)
    }

    @Test fun runtimeFailureResultNoLongerEndsTheTurn() = runTest {
        val call = AgentToolCall("run", "run_command", """{"command":"echo hello"}""")
        var requests = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                requests++
                if (requests == 1) AgentResponse(toolCalls = listOf(call))
                else AgentResponse(text = "I will try another command")
            },
            prepareTool = {
                PreparedAgentTool(call, AgentApprovalRequest(call, "Run", "echo hello"),
                    effect = AgentToolEffect.ForegroundCommand) {
                    AgentToolResult(call.id, call.name,
                        """{"error":"sync_required","sync":"pending","required_action":"Resolve the pending file."}""",
                        error = true, summary = "Failed  run_command")
                }
            },
            requestApproval = { true },
        ).run(listOf(AgentMessage.user("Run")), emptyList(), currentAutonomyMode = { AutonomyMode.Yolo })

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(2, requests)
        assertTrue(result.messages.flatMap { it.toolResults }.single().error)
    }
}
