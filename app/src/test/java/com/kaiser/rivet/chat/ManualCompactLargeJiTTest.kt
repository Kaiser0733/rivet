package com.kaiser.rivet.chat

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentContext
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.TaskCheckpoint
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.RequestPurpose
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.provider.withManualContextWindow
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Real slash command, request meter and SQLite projection. Only the provider is scripted. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class ManualCompactLargeJiTTest {
    private val calls = CopyOnWriteArrayList<AgentRequest>()
    private val config = ProviderConfig("test", ProviderType.OpenAiCompatible, "Test",
        "https://example.invalid/v1", "large").withManualContextWindow(1_050_000)
    private val rule = "Keep the release branch untouched."

    private fun history(pairs: Int = 240, question: String = "Finish reviewing the patch.") = buildList {
        repeat(pairs) { i ->
            add(AgentMessage.user("Q[$i]\n" + (if (i == 0) "$rule\n" else "") + "u".repeat(2_915)))
            add(AgentMessage.assistant("A[$i] " + "a".repeat(2_915)))
        }
        add(AgentMessage.user(question))
        add(AgentMessage.assistant("", listOf(AgentToolCall("read", "read_file", """{"path":"README"}"""))))
        add(AgentMessage.tools(listOf(AgentToolResult("read", "read_file", "current contents"))))
        add(AgentMessage.assistant("Reviewed."))
    }

    private fun compact(
        history: List<AgentMessage> = history(),
        invalid: Boolean = false,
        trimPressure: Boolean = false,
        archivedToolText: String? = null,
        digest: String = """{"STATE":["reviewed"]}""",
        check: (before: Long, after: Long, active: List<AgentMessage>, summary: String) -> Unit,
    ) = runBlocking {
        val app: Application = RuntimeEnvironment.getApplication()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        var owner: ChatViewModel? = null
        try {
            app.deleteDatabase("coding-sessions.db")
            AgentSessionStore(app).clear()
            val store = CodingSessions(app)
            val id = checkNotNull(store.load().id)
            store.rename(id, "Fixture")
            store.save(history, interrupted = false)
            if (trimPressure) store.maxEventsPerSession = 100
            val client = object : ProviderClient {
                override suspend fun listModels() = emptyList<ModelInfo>()
                override suspend fun testConnection() = TestResult(true, "fixture")
                override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                                 onDelta: (String) -> Unit): AgentResponse {
                    calls += request
                    val text = if (invalid) "invalid" else digest
                    text.chunked(256).forEach(onDelta)
                    return AgentResponse(text = text)
                }
            }
            val vm = ChatViewModel(app, store, ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "fixture") },
                { _, _ -> client })
            owner = vm
            withTimeout(60_000) {
                vm.uiState.first { it.ready && !it.projectLoading && !it.recoveringProjectChanges }
                vm.refreshContextMeter(config)
                val meter = checkNotNull(vm.uiState.value.contextMeter)
                assertEquals(1_050_000, meter.contextWindow)
                assertTrue(vm.send("/compact"))
                while (vm.uiState.value.streaming || vm.uiState.value.compacting ||
                    id in vm.runRegistry.activeRuns.value || vm.runRegistry.isQueued(id)) delay(10)
                val state = vm.uiState.value
                if (invalid) assertNotNull(state.error) else assertNull(state.error)
                val reopened = CodingSessions(app)
                val session = reopened.load(id)
                val after = checkNotNull(state.contextMeter).usedTokens
                val bytes = calls.sumOf { it.messages.single().text.toByteArray().size }
                println("Manual: ${meter.usedTokens} -> $after; serialized history " +
                    "${AgentContext.serializedBytes(history)} -> ${AgentContext.serializedBytes(session.messages)}; " +
                    "checkpoint ${session.summary.toByteArray().size}; helper calls ${calls.size}, input bytes $bytes")
                assertTrue(calls.all { it.purpose == RequestPurpose.Compaction && it.tools.isEmpty() })
                assertTrue(AgentContext.validGroups(session.messages))
                assertTrue(reopened.recent(id, 500).take(history.size) == history)
                if (archivedToolText != null) {
                    val hits = reopened.searchArchive(id, listOf(archivedToolText))
                    assertTrue(hits.any { it.source == "Tool" && archivedToolText in it.match })
                }
                check(meter.usedTokens, after, session.messages, session.summary)
            }
        } finally {
            owner?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
            owner?.runRegistry?.scope?.coroutineContext?.get(Job)?.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }

    @Test fun slashDeepensTheActiveRequestNotJustTheCheckpoint() = compact { before, after, active, summary ->
        assertTrue("fixture was $before", before in 475_000..500_000)
        assertTrue("request still uses $after", after in 60_000..80_000)
        assertTrue(active.takeLast(4) == history(0))
        assertTrue(rule in TaskCheckpoint.previous(summary).userQuotes)
    }

    @Test fun slashPaysForOneBoundedDigestWithEveryRemovedTurnRepresented() = compact { _, _, active, _ ->
        assertEquals(1, calls.size)
        val digest = calls.single().messages.single().text
        assertTrue(digest.toByteArray().size <= 96 * 1024)
        for (i in 0 until 240) for (marker in listOf("Q[$i]", "A[$i]")) {
            assertTrue("lost $marker", marker in digest || active.any { it.text.startsWith(marker) })
        }
    }

    @Test fun abbreviatedCheckpointCannotDiscardTheOriginalEventsUnderTrimPressure() =
        compact(trimPressure = true) { _, _, _, summary ->
            assertTrue(TaskCheckpoint.previous(summary).omitted)
        }

    @Test fun slash385kFitsOneOverlongValidReplyWithoutBillingTwiceOrDroppingArchive() {
        val polling = (1..120).map { "poll $it " + "x".repeat(79) }
        val digest = TaskCheckpoint(state = polling + "latest status", openThreads = listOf("Verify the fix"),
            decisions = listOf("Keep the branch because it is the tested one")).encode()
        compact(history(190), trimPressure = true, digest = digest) { before, after, active, summary ->
            assertTrue("fixture was $before", before in 375_000..395_000)
            assertTrue("after was $after", after in 60_000..80_000)
            assertEquals(1, calls.size)
            assertTrue(summary.toByteArray().size <= 8192)
            assertTrue(summary.contains("latest status") && summary.contains("Verify the fix"))
            assertTrue(summary.contains("because") && summary.contains(rule))
            assertTrue(active.takeLast(4) == history(0))
        }
    }

    @Test fun manualArchivesEvenARecentRunlogAndShowsTheHelperThatWorkWasClosed() {
        val pair = listOf(
            AgentMessage.assistant("", listOf(AgentToolCall("log", "read_file", """{"path":"x/RUNLOG.md","offset":0}"""))),
            AgentMessage.tools(listOf(AgentToolResult("log", "read_file", "stalejob " + "z".repeat(58_336)))),
            AgentMessage.assistant("Job cancelled. Do not restart."),
        )
        val rows = history(190).dropLast(4) + pair + history(0)
        compact(rows, trimPressure = true, archivedToolText = "stalejob") { _, after, active, _ ->
            assertTrue(after in 60_000..80_000)
            val receipt = active.flatMap { it.toolResults }.single { it.callId == "log" }
            assertTrue("withheld" in receipt.content && "offset" in receipt.content)
            val digest = calls.single().messages.single().text
            assertTrue("Job cancelled. Do not restart." in digest)
            assertTrue("stalejob" !in digest)
            assertTrue(active.takeLast(4) == history(0))
        }
    }

    @Test fun onlyIdenticalConsecutiveCompletedPollsCollapseAtTheCut() {
        fun poll(id: String, status: String, error: Boolean = false) = listOf(
            AgentMessage.assistant("", listOf(AgentToolCall(id, "process_output", """{"process_id":"test"}"""))),
            AgentMessage.tools(listOf(AgentToolResult(id, "process_output", status, error = error))),
        )
        val rows = history(190).dropLast(4) + poll("old", "step 5") + poll("middle", "step 5") +
            poll("last", "step 5") + poll("progress", "step 6") + poll("failure", "paused", true) +
            AgentMessage.assistant("Paused.") + history(0)
        compact(rows, trimPressure = true) { _, _, active, _ ->
            val ids = active.flatMap { it.toolResults }.map { it.callId }
            assertEquals(listOf("last", "progress", "failure", "read"), ids)
        }
    }

    @Test fun manualNeverCutsTheIrreducibleUserRequest() {
        val rows = history(60, "current-" + "z".repeat(260_000))
        compact(rows) { before, after, active, _ ->
            assertTrue(after in 80_001L..100_000L && after < before)
            assertTrue(rows[rows.size - 4] in active)
        }
    }

    @Test fun rejectedDigestLeavesTheWholeProjectionIntact() {
        val rows = history(100)
        compact(rows, invalid = true) { before, after, active, summary ->
            assertEquals(1, calls.size)
            assertEquals(before, after)
            assertTrue(active == rows && summary.isEmpty())
        }
    }
}
