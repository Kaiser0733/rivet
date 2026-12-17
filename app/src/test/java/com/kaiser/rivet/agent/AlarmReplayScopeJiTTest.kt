package com.kaiser.rivet.agent

import com.kaiser.rivet.alarm.AlarmPermit
import com.kaiser.rivet.alarm.AlarmTicket
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AlarmReplayScopeJiTTest {
    @get:Rule val temp = TemporaryFolder()
    private val call = AgentToolCall("old", "open_file", """{"path":"fixture.txt"}""")
    private val fresh = call.copy(id = "fresh")
    private val user = AgentMessage.user("Schedule checks")

    private fun wake(id: String) = AlarmTicket(
        AlarmPermit("chat", ComposerRoutePin("provider", "model", "transport"), null, "prompt", AutonomyMode.Yolo, "gen"),
        100L, "UTC", "Check $id", "test", null, null, id = id,
    ).event(100L)

    private fun receipt(unknown: Boolean = false) = listOf(
        AgentMessage.assistant("", listOf(call)),
        AgentMessage.tools(listOf(AgentToolResult(call.id, call.name,
            if (unknown) AgentToolError.content("outcome_unknown") else "{}", error = unknown))),
    )

    private suspend fun dispatch(history: List<AgentMessage>, count: Int, expected: String) {
        var requests = 0
        var effects = 0
        val result = AgentLoop(
            requestModel = { sent, defs, _ ->
                if (requests++ == 0) {
                    assertEquals(history, sent)
                    assertTrue(defs.isEmpty())
                    AgentResponse(toolCalls = listOf(fresh))
                } else AgentResponse("Done.")
            },
            prepareTool = { tool ->
                PreparedAgentTool(tool, null, replay = ActionReplay.SingleAttempt) {
                    effects++
                    AgentToolResult(tool.id, tool.name, """{"opened":true}""")
                }
            },
            requestApproval = { error("Unexpected approval") },
        ).run(history, emptyList(), currentAutonomyMode = { AutonomyMode.Yolo })
        assertEquals(2, requests)
        assertEquals(count, effects)
        assertTrue(result.messages.flatMap { it.toolResults }.single { it.callId == fresh.id }.content.contains(expected))
    }

    @Test fun freshWakeDoesNotInheritToolReceiptFromHumanTurn() = runTest {
        dispatch(listOf(user) + receipt() + wake("wake1"), 1, "opened")
    }

    @Test fun freshWakeDoesNotInheritUnknownOutcomeFromEarlierWake() = runTest {
        dispatch(listOf(user, wake("wake1")) + receipt(unknown = true) +
            listOf(AgentMessage.assistant("Prior wake ended."), wake("wake2")), 1, "opened")
    }

    @Test fun resumeStillFencesSameWakeAndRejectsUnadmittedBoundary() = runTest {
        dispatch(listOf(user, wake("wake1")) + receipt(), 0, "already_done")
        dispatch(listOf(user, wake("wake1")) + receipt(unknown = true), 0, "outcome_unknown")
        dispatch(listOf(user) + receipt(unknown = true) + wake("wake1").copy(text = "not admitted"),
            0, "outcome_unknown")
    }

    // The old component opened by session/actor only. Run the exact same fixture
    // against that entry point on the parent rather than failing compilation there.
    private suspend fun reopen(journal: RunJournal, anchor: String): ScopedActionReceipts {
        val companion = ScopedActionReceipts.Companion
        val scoped = companion.javaClass.methods.firstOrNull {
            it.name == "openCoordinator" && it.parameterCount == 5
        } ?: return ScopedActionReceipts.open(journal, "coordinator", "chat", resuming = true)
        return suspendCoroutineUninterceptedOrReturn { continuation: Continuation<ScopedActionReceipts> ->
            scoped.invoke(companion, journal, "chat", anchor, true, continuation)
        }
    }

    @Test fun unboundWakeDoesNotAdoptEarlierCoordinatorReceiptsAcrossReopen() = runTest {
        fun journal() = RunJournal(DirectoryRunStorage(temp.root))
        val older = RunToolReceipt("browser_open", failed = false)
        journal().save(RunMachine.begin("coordinator", null, "Local action receipts", sessionId = "chat")
            .copy(turnAnchor = "alarm-one").withActionReceipt("same-action", older))
        assertEquals(mapOf("same-action" to older), reopen(journal(), "alarm-one").attempts)
        val later = reopen(journal(), "alarm-two")
        assertTrue(later.attempts.isEmpty())
        assertFalse(later.ownsActionJournal)
    }
}
