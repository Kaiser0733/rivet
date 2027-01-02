package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.ProviderError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopRecoveryTest {
    @Test fun repeatedConsecutiveLengthCutToolCallsStopAfterBoundedRecoveries() = runTest {
        var requests = 0
        var executions = 0
        val initial = listOf(AgentMessage.user("Write A.kt"))
        val persisted = initial.toMutableList()
        val loop = AgentLoop(
            requestModel = { _, _, onText ->
                requests++
                if (requests > 10) {
                    AgentResponse(text = "Looped past safety cap")
                } else {
                    onText("Attempt $requests partial.")
                    val reason = if (requests % 2 == 1) "length" else "max_tokens"
                    throw ProviderError.IncompleteGeneration(
                        reason = reason,
                        partialText = "Attempt $requests partial.",
                        truncatedToolCalls = listOf(AgentToolCall("cut-$requests", "write_file", "{}")),
                    )
                }
            },
            prepareTool = { call ->
                PreparedAgentTool(call, AgentApprovalRequest(call, "Write", "A.kt")) {
                    executions++
                    AgentToolResult(call.id, call.name, """{"ok":true}""")
                }
            },
            requestApproval = { true },
        )

        val failure = runCatching {
            loop.run(initial, emptyList(), onMessage = { persisted += it })
        }.exceptionOrNull()

        val error = failure as? ProviderError
        assertNotNull(
            "Repeated length-cut tool calls must stop with a ProviderError instead of looping ($requests requests)",
            error,
        )
        assertTrue("Expected a small bounded number of consecutive length-cut attempts, got $requests",
            requests in 2..5)
        assertEquals("Truncated tool calls must never execute", 0, executions)
        assertTrue("Failure must provide a visible explanation", error!!.text().isNotBlank())
        assertTrue("Persisted transcript must keep valid assistant/tool groups", AgentContext.validGroups(persisted))
    }

    @Test fun substantiveProgressResetsConsecutiveLengthCutRecoveryLimit() = runTest {
        var requests = 0
        var executions = 0
        val loop = AgentLoop(
            requestModel = { _, _, onText ->
                requests++
                when {
                    requests <= 8 && requests % 2 == 1 -> {
                        val round = (requests + 1) / 2
                        onText("Part $round cut.")
                        throw ProviderError.IncompleteGeneration(
                            reason = "length",
                            partialText = "Part $round cut.",
                            truncatedToolCalls = listOf(AgentToolCall("cut-$round", "write_file", "{}")),
                        )
                    }
                    requests <= 8 -> {
                        val round = requests / 2
                        AgentResponse(
                            toolCalls = listOf(
                                AgentToolCall("ok-$round", "write_file", """{"path":"A.kt","content":"part $round"}"""),
                            ),
                        )
                    }
                    else -> AgentResponse(text = "Finished in four parts.")
                }
            },
            prepareTool = { call ->
                PreparedAgentTool(call, AgentApprovalRequest(call, "Write", "A.kt")) {
                    executions++
                    AgentToolResult(call.id, call.name, """{"ok":true}""")
                }
            },
            requestApproval = { true },
        )

        val result = loop.run(listOf(AgentMessage.user("Write A.kt in parts")), emptyList())

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(9, requests)
        assertEquals(4, executions)
        assertEquals("Finished in four parts.", result.messages.last().text)
        assertTrue(AgentContext.validGroups(result.messages))
    }

    @Test fun consecutiveLengthCutLimitStillAppliesAfterEarlierProgress() = runTest {
        var requests = 0
        var executions = 0
        val initial = listOf(AgentMessage.user("Inspect and write A.kt"))
        val persisted = initial.toMutableList()
        val loop = AgentLoop(
            requestModel = { _, _, _ ->
                requests++
                when {
                    requests == 1 -> AgentResponse(
                        toolCalls = listOf(AgentToolCall("read-1", "read_file", """{"path":"A.kt"}""")),
                    )
                    requests <= 12 -> throw ProviderError.IncompleteGeneration(
                        reason = "length",
                        partialText = "Stuck on write.",
                        truncatedToolCalls = listOf(AgentToolCall("stuck-$requests", "write_file", "{}")),
                    )
                    else -> AgentResponse(text = "Looped past safety cap")
                }
            },
            prepareTool = { call ->
                PreparedAgentTool(call, null) {
                    executions++
                    AgentToolResult(call.id, call.name, """{"content":"hello"}""")
                }
            },
            requestApproval = { true },
        )

        val failure = runCatching {
            loop.run(initial, emptyList(), onMessage = { persisted += it })
        }.exceptionOrNull()

        assertTrue("Expected ProviderError stopping consecutive length cuts after progress, got $failure",
            failure is ProviderError)
        assertTrue("Expected 1 successful step plus bounded length-cut attempts, got $requests", requests in 3..6)
        assertEquals(1, executions)
        assertTrue(AgentContext.validGroups(persisted))
    }

    @Test fun outputLimitOnContextOverflowRetryStillClampsOnce() = runTest {
        var requests = 0
        var clamped: Int? = null
        val loop = AgentLoop(
            requestModel = { _, _, _ ->
                requests++
                when (requests) {
                    1 -> throw ProviderError.ContextOverflow()
                    2 -> throw ProviderError.OutputLimitExceeded(4096, 16_384)
                    else -> AgentResponse(text = "Recovered after compact and clamp.")
                }
            },
            prepareTool = { error("no tools expected") },
            requestApproval = { false },
            compactContext = { messages, force -> if (force) emptyList() else messages },
            applyOutputLimit = { clamped = it },
        )

        val result = loop.run(
            listOf(AgentMessage.user("Old"), AgentMessage.user("Current")),
            emptyList(),
        )

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(3, requests)
        assertEquals(4096, clamped)
        assertEquals("Recovered after compact and clamp.", result.messages.last().text)
    }

    @Test fun networkFailureAfterPartialTextOnOutputLimitRetryPersistsPartialOnce() = runTest {
        var requests = 0
        var clamped: Int? = null
        val persisted = mutableListOf<AgentMessage>()
        val loop = AgentLoop(
            requestModel = { _, _, onText ->
                requests++
                when (requests) {
                    1 -> throw ProviderError.OutputLimitExceeded(4096, 16_384)
                    2 -> {
                        assertEquals("the retry must use the clamped cap", 4096, clamped)
                        onText("Half-written ")
                        onText("clamped answer")
                        throw ProviderError.Network("reset")
                    }
                    else -> error("Must not resend after visible text on the clamped retry")
                }
            },
            prepareTool = { error("no tools expected") },
            requestApproval = { false },
            applyOutputLimit = { clamped = it },
        )

        val failure = runCatching {
            loop.run(listOf(AgentMessage.user("Explain")), emptyList(), onMessage = { persisted += it })
        }.exceptionOrNull()

        assertTrue("Expected network failure to propagate, got $failure", failure is ProviderError.Network)
        assertEquals(2, requests)
        assertEquals(4096, clamped)
        assertEquals("Partial text from clamped retry must be stored exactly once", 1, persisted.size)
        val saved = persisted.single()
        assertEquals(AgentRole.Assistant, saved.role)
        assertTrue(saved.interrupted)
        assertTrue(saved.text, saved.text.startsWith("Half-written clamped answer"))
        assertTrue(saved.text, saved.text.endsWith(INCOMPLETE_REPLY_SUFFIX))
    }

    @Test fun stopAfterPartialTextOnOutputLimitRetryPersistsPartialOnceWithoutIncompleteSuffix() = runTest {
        var requests = 0
        var clamped: Int? = null
        var reasoning: AgentReasoning? = null
        val persisted = mutableListOf<AgentMessage>()
        val loop = AgentLoop(
            requestModel = { _, _, onText ->
                requests++
                when (requests) {
                    1 -> throw ProviderError.OutputLimitExceeded(4096, 16_384)
                    2 -> {
                        reasoning = AgentReasoning("openai", "fixture", listOf(AgentReasoningBlock("Thinking...")))
                        onText("Stopped clamped answer")
                        throw CancellationException("Stop")
                    }
                    else -> error("Must not resend after Stop")
                }
            },
            prepareTool = { error("no tools expected") },
            requestApproval = { false },
            applyOutputLimit = { clamped = it },
        )

        val failure = runCatching {
            loop.run(
                listOf(AgentMessage.user("Explain")),
                emptyList(),
                onMessage = { persisted += it },
                reasoningNow = { reasoning },
            )
        }.exceptionOrNull()

        assertTrue("Expected cancellation to propagate, got $failure", failure is CancellationException)
        assertEquals("Stop", failure!!.message)
        assertEquals(2, requests)
        assertEquals(4096, clamped)
        assertEquals("Partial text on Stop during clamped retry must be stored exactly once", 1, persisted.size)
        val saved = persisted.single()
        assertEquals(AgentRole.Assistant, saved.role)
        assertTrue(saved.interrupted)
        assertEquals("Stopped clamped answer", saved.text)
        assertEquals(reasoning, saved.reasoning)
    }

    @Test fun incompleteGenerationOnOutputLimitRetryPreservesPartialAndRecoversLengthCutToolCall() = runTest {
        var plainRequests = 0
        val plainPersisted = mutableListOf<AgentMessage>()
        val plainLoop = AgentLoop(
            requestModel = { _, _, onText ->
                plainRequests++
                when (plainRequests) {
                    1 -> throw ProviderError.OutputLimitExceeded(4096, 16_384)
                    2 -> {
                        onText("Cut off after clamp")
                        throw ProviderError.IncompleteGeneration(
                            reason = "network",
                            partialText = "Cut off after clamp",
                        )
                    }
                    else -> error("Must not resend after incomplete clamped reply")
                }
            },
            prepareTool = { error("no tools expected") },
            requestApproval = { false },
        )

        val plainFailure = runCatching {
            plainLoop.run(listOf(AgentMessage.user("Explain")), emptyList(), onMessage = { plainPersisted += it })
        }.exceptionOrNull()

        assertTrue("Expected IncompleteGeneration, got $plainFailure", plainFailure is ProviderError.IncompleteGeneration)
        assertEquals(2, plainRequests)
        assertEquals(1, plainPersisted.size)
        assertTrue(plainPersisted.single().interrupted)
        assertTrue(plainPersisted.single().text.startsWith("Cut off after clamp"))
        assertTrue(plainPersisted.single().text.endsWith(INCOMPLETE_REPLY_SUFFIX))

        var cutRequests = 0
        var clamped: Int? = null
        val cutLoop = AgentLoop(
            requestModel = { _, _, onText ->
                cutRequests++
                when (cutRequests) {
                    1 -> throw ProviderError.OutputLimitExceeded(4096, 16_384)
                    2 -> {
                        onText("Splitting write.")
                        throw ProviderError.IncompleteGeneration(
                            reason = "length",
                            partialText = "Splitting write.",
                            truncatedToolCalls = listOf(AgentToolCall("cut-1", "write_file", "{}")),
                        )
                    }
                    else -> AgentResponse(text = "Recovered after clamp and length cut.")
                }
            },
            prepareTool = { error("no tools expected") },
            requestApproval = { false },
            applyOutputLimit = { clamped = it },
        )

        val result = cutLoop.run(listOf(AgentMessage.user("Write A.kt")), emptyList())

        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(3, cutRequests)
        assertEquals(4096, clamped)
        assertEquals("Recovered after clamp and length cut.", result.messages.last().text)
    }

    @Test fun secondOutputLimitAfterPartialTextDoesNotClampTwiceAndPersistsPartialOnce() = runTest {
        var requests = 0
        val clamps = mutableListOf<Int>()
        val persisted = mutableListOf<AgentMessage>()
        val loop = AgentLoop(
            requestModel = { _, _, onText ->
                requests++
                when (requests) {
                    1 -> throw ProviderError.OutputLimitExceeded(4096, 16_384)
                    2 -> {
                        onText("Partial before second limit")
                        throw ProviderError.OutputLimitExceeded(2048, 4096)
                    }
                    else -> error("Must clamp at most once per step")
                }
            },
            prepareTool = { error("no tools expected") },
            requestApproval = { false },
            applyOutputLimit = { clamps += it },
        )

        val failure = runCatching {
            loop.run(listOf(AgentMessage.user("Explain")), emptyList(), onMessage = { persisted += it })
        }.exceptionOrNull()

        assertTrue("Expected OutputLimitExceeded, got $failure", failure is ProviderError.OutputLimitExceeded)
        assertEquals(2, requests)
        assertEquals(listOf(4096), clamps)
        assertEquals(1, persisted.size)
        val saved = persisted.single()
        assertTrue(saved.interrupted)
        assertTrue(saved.text.startsWith("Partial before second limit"))
        assertTrue(saved.text.endsWith(INCOMPLETE_REPLY_SUFFIX))
    }
}
