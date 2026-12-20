package com.kaiser.rivet.agent

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class BrowserDispatchJiTTest {
    private val click = AgentToolCall("control", "browser_click", """{"selector":"button"}""")

    private class Run {
        val receipts = mutableMapOf<String, RunToolReceipt>()
        val prepared = mutableListOf<String>()

        suspend fun execute(
            vararg calls: AgentToolCall,
            prior: Map<String, RunToolReceipt> = emptyMap(),
            initial: List<AgentMessage> = listOf(AgentMessage.user("Check the fixture")),
            action: suspend (AgentToolCall) -> AgentToolResult,
        ): List<AgentMessage> {
            val requests = calls.iterator()
            return AgentLoop(
                requestModel = { _, _, _ ->
                    if (requests.hasNext()) AgentResponse(toolCalls = listOf(requests.next()))
                    else AgentResponse(text = "Done")
                },
                prepareTool = { call ->
                    prepared += call.name
                    val replay = if (call.name == "browser_read") ActionReplay.ReadOnly else ActionReplay.SingleAttempt
                    PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly, replay = replay) {
                        action(call)
                    }
                },
                requestApproval = { error("No prompt in this fixture") },
                resumeReceipts = prior,
                journalTool = { id, receipt -> receipts[id] = receipt },
            ).run(initial, emptyList()).messages
        }
    }

    private fun refusal(call: AgentToolCall, code: String) =
        AgentToolResult(call.id, call.name, AgentToolError.content(code), error = true)

    private fun ok(call: AgentToolCall) = AgentToolResult(call.id, call.name, "{}")

    @Test fun missingCallbackKeepsTheUnknownReceiptAndWithholdsNewCallIds() = runTest {
        val run = Run()
        val messages = run.execute(click, click.copy(id = "again")) {
            markActionDispatched()
            refusal(it, "browser_eval_timeout")
        }
        assertEquals("No second click after a lost callback", listOf(click.name), run.prepared)
        assertEquals(RunToolReceipt(click.name), run.receipts.values.single())
        assertEquals(2, messages.flatMap { it.toolResults }.count { it.error && "outcome_unknown" in it.content })
    }

    @Test fun uncertainPageActionBlocksOtherWaysToRepeatItButAllowsInspection() = runTest {
        val run = Run()
        val messages = run.execute(click,
            click.copy(id = "other", arguments = """{"text":"Next"}"""),
            AgentToolCall("tap", "browser_tap", "{}"),
            AgentToolCall("key", "browser_key", "{}"),
            AgentToolCall("script", "browser_eval", "{}"),
            AgentToolCall("read", "browser_read", "{}")) {
            if (it.name == "browser_read") AgentToolResult(it.id, it.name, """{"text":"Fixture page"}""") else {
                markActionDispatched()
                refusal(it, "outcome_unknown")
            }
        }
        assertEquals("Only the original action and safe read may run", listOf(click.name, "browser_read"), run.prepared)
        assertFalse(messages.flatMap { it.toolResults }.last().error)
    }

    @Test fun missingResponseStaysUnknownAcrossJournalOrTranscriptRecovery() = runTest {
        val original = Run()
        val initial = original.execute(click) {
            markActionDispatched()
            refusal(it, "browser_renderer_lost")
        }
        val replacement = AgentToolCall("new", "browser_tap", "{}")
        val recovered = Run()
        recovered.execute(replacement, prior = original.receipts) { ok(it) }
        val transcript = Run()
        transcript.execute(replacement, initial = initial) { ok(it) }
        assertTrue("Recovery cannot turn an unanswered click into another action",
            recovered.prepared.isEmpty() && transcript.prepared.isEmpty())
    }

    @Test fun deadlineAfterDispatchIsUnknownNotARetryHint() = runTest {
        val run = Run()
        val result = run.execute(click) {
            markActionDispatched()
            delay(60_000)
            ok(it)
        }.flatMap { it.toolResults }.single()
        assertTrue("A sent action is not a retryable timeout", result.error && "outcome_unknown" in result.content)
        assertEquals(RunToolReceipt(click.name), run.receipts.values.single())
    }

    @Test fun deadlineBeforeHandoffDoesNotFenceAFreshAttempt() = runTest {
        val run = Run()
        val results = run.execute(click, click.copy(id = "second")) {
            if (it.id == click.id) delay(60_000)
            markActionDispatched()
            ok(it)
        }.flatMap { it.toolResults }
        assertEquals("The first call never reached the page", 2, run.prepared.size)
        assertTrue(results.first().error && "browser_tool_timeout" in results.first().content)
        assertFalse(results.last().error)
        assertEquals(RunToolReceipt(click.name, failed = false, result = "{}"), run.receipts.values.single())
    }

    @Test fun targetRefusalIsRecordedAsNotSent() = runTest {
        val run = Run()
        val result = run.execute(click) { refusal(it, "approval_changed") }.flatMap { it.toolResults }.single()
        assertTrue("A pre-dispatch refusal isn't an attempted submission", run.receipts.values.single().notDispatched)
        assertTrue(result.error && "approval_changed" in result.content)
    }

    @Test fun confirmedControlStillCompletes() = runTest {
        val run = Run()
        val result = run.execute(click) {
            markActionDispatched()
            ok(it)
        }.flatMap { it.toolResults }.single()
        assertFalse(result.error)
        assertEquals(RunToolReceipt(click.name, failed = false, result = "{}"), run.receipts.values.single())
    }
}
