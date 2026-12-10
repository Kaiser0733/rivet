package com.kaiser.rivet.chat

import android.app.Application
import android.content.Context
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.provider.AnthropicAgentStream
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelContextLimit
import com.kaiser.rivet.provider.OpenAiAgentStream
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderError
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SpendStore
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class CompactionSpendTest {
    private val usage = AgentUsage(inputTokens = 10_000, outputTokens = 1_000)
    private val rate = 0.00168
    private val done = "Run finished"
    private val summary = """{"STATE":["Inspected code"],"OPEN THREADS":["Verify"]}"""

    private fun exercise(
        longHistory: Boolean = true,
        autoTitle: Boolean = false,
        reply: suspend (String) -> String,
        check: suspend (ChatViewModel, List<String>, SpendStore) -> Unit,
    ) = runBlocking {
        val app: Application = RuntimeEnvironment.getApplication()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        var vm: ChatViewModel? = null
        try {
            app.getSharedPreferences("spend_guard", Context.MODE_PRIVATE).edit().clear().commit()
            AgentSessionStore(app).clear()
            app.deleteDatabase("coding-sessions.db")
            val store = CodingSessions(app)
            val id = checkNotNull(store.load().id)
            if (!autoTitle) store.rename(id, "Spend test")
            if (longHistory) store.save(buildList {
                repeat(10) { i ->
                    add(AgentMessage.user("Inspect $i " + "x".repeat(5000)))
                    add(AgentMessage.assistant("Analysis $i " + "y".repeat(2000)))
                }
            }, interrupted = false)
            val model = "deepseek-ai/DeepSeek-V4.1-Flash-1017"
            val url = "https://api.river.ai/v1"
            val config = ProviderConfig("test", ProviderType.OpenAiCompatible, "River", url, model,
                modelContextLimit = ModelContextLimit(model, url, 16_000))
            val calls = CopyOnWriteArrayList<String>()
            val client = object : ProviderClient {
                override suspend fun listModels() = emptyList<ModelInfo>()
                override suspend fun testConnection() = TestResult(true, "OK")
                override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                                 onDelta: (String) -> Unit): AgentResponse {
                    val kind = when {
                        "\"DECISIONS + WHY\"" in request.system -> "summary"
                        request.messages.singleOrNull()?.text?.startsWith("First user message:") == true -> "title"
                        else -> "main"
                    }
                    calls += kind
                    return AgentResponse(text = reply(kind), usage = usage)
                }
            }
            val active = ChatViewModel(app, store, ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "fixture") },
                { _, _ -> client })
            vm = active
            withTimeout(20_000) { active.uiState.first { it.ready && !it.projectLoading && !it.recoveringProjectChanges } }
            if (autoTitle) {
                val oldId = active.uiState.value.currentSessionId
                active.newSession()
                withTimeout(15_000) { active.uiState.first { it.currentSessionId != oldId && !it.projectLoading } }
            }
            withTimeout(30_000) { check(active, calls, SpendStore(app)) }
        } finally {
            vm?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
            vm?.runRegistry?.scope?.coroutineContext?.get(Job)?.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }

    @Test fun summaryAndReplyBothAppearInTheRunCost() = exercise(
        reply = { if (it == "summary") summary else done },
    ) { vm, calls, month ->
        assertTrue(vm.send("Continue"))
        val first = vm.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == done }
        assertEquals(listOf("summary", "main"), calls.toList())
        assertEquals(2 * rate, first.runSpendUsd, 1e-10)
        assertEquals("$0.0034", first.spendLabel)
        assertTrue(vm.send("One more question"))
        val second = vm.uiState.first { !it.streaming && it.messages.count { m -> m.text == done } == 2 }
        assertEquals(listOf("summary", "main", "main"), calls.toList())
        assertEquals(rate, second.runSpendUsd, 1e-10)
        assertEquals(3 * rate, month.month().first, 1e-10)
    }

    @Test fun rejectedSummaryStillCountsWhenTheMainRequestFails() = exercise(reply = {
        if (it == "summary") "not a checkpoint" else throw ProviderError.Unauthorized()
    }) { vm, calls, month ->
        assertTrue(vm.send("Continue"))
        val state = vm.uiState.first { !it.streaming && it.error != null }
        assertEquals(listOf("summary", "main"), calls.toList())
        assertEquals(rate, state.runSpendUsd, 1e-10)
        assertEquals("$0.0017", state.spendLabel)
        assertEquals(rate, month.month().first, 1e-10)
    }

    @Test fun manualCompactionRecordsItsReplyEvenIfTheCheckpointIsUnusable() = exercise(
        reply = { "not a checkpoint" },
    ) { vm, calls, month ->
        repeat(2) { attempt ->
            vm.compactHistory()
            val state = vm.uiState.first { !it.streaming && it.error != null && calls.size == attempt + 1 }
            assertEquals("$0.0017", state.spendLabel)
            assertEquals(rate, state.runSpendUsd, 1e-10)
        }
        assertEquals(listOf("summary", "summary"), calls.toList())
        assertEquals(2 * rate, month.month().first, 1e-10)
    }

    @Test fun lengthCutStillBillsReportedUsage() = exercise(reply = {
        if (it == "summary") summary else OpenAiAgentStream(onDelta = {}).run {
            accept("""{"choices":[{"delta":{"content":"cut off"},"finish_reason":"length"}]}""")
            accept("""{"choices":[],"usage":{"prompt_tokens":10000,"completion_tokens":1000}}""")
            response().text
        }
    }) { vm, calls, month ->
        assertTrue(vm.send("Continue"))
        val state = vm.uiState.first { !it.streaming && (it.error != null || it.interruptedTurn) }
        assertEquals(listOf("summary", "main"), calls.toList())
        assertEquals(2 * rate, state.runSpendUsd, 1e-10)
        assertEquals(2 * rate, month.month().first, 1e-10)
    }

    @Test fun droppedReplyWithoutUsageCannotTurnThePaidSummaryIntoAWholeRunTotal() = exercise(reply = {
        if (it == "summary") summary else throw ProviderError.IncompleteGeneration("incomplete stream", "cut off")
    }) { vm, calls, month ->
        assertTrue(vm.send("Continue"))
        val state = vm.uiState.first { !it.streaming && (it.error != null || it.interruptedTurn) }
        assertEquals(listOf("summary", "main"), calls.toList())
        assertEquals(rate, state.runSpendUsd, 1e-10)
        assertEquals("Known subtotal $0.0017 (some calls unpriced)", state.spendLabel)
        assertEquals(rate, month.month().first, 1e-10)
    }

    @Test fun invalidToolDataCannotEraseTheProvidersFinalUsage() = exercise(reply = {
        if (it == "summary") summary else OpenAiAgentStream(onDelta = {}).run {
            accept("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c","function":{"arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""")
            accept("""{"choices":[],"usage":{"prompt_tokens":10000,"completion_tokens":1000}}""")
            response().text
        }
    }) { vm, calls, month ->
        assertTrue(vm.send("Continue"))
        val state = vm.uiState.first { !it.streaming && it.error != null }
        assertEquals(listOf("summary", "main"), calls.toList())
        assertEquals("$0.0034", state.spendLabel)
        assertEquals(2 * rate, month.month().first, 1e-10)
    }

    @Test fun anOpeningTokenCountIsNotTheBillForAnInterruptedReply() = exercise(reply = {
        if (it == "summary") summary else AnthropicAgentStream(onDelta = {}).run {
            accept("""{"type":"message_start","message":{"usage":{"input_tokens":10000,"output_tokens":1}}}""")
            response().text
        }
    }) { vm, calls, month ->
        assertTrue(vm.send("Continue"))
        val state = vm.uiState.first { !it.streaming && it.error != null }
        assertEquals(listOf("summary", "main"), calls.toList())
        assertEquals("Known subtotal $0.0017 (some calls unpriced)", state.spendLabel)
        assertEquals(rate, month.month().first, 1e-10)
    }

    @Test fun titleReturningDuringTheNextTurnCannotBillThatTurn() {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        exercise(longHistory = false, autoTitle = true, reply = {
            if (it == "title") {
                started.complete(Unit)
                release.await()
                "First title"
            } else done
        }) { vm, calls, month ->
            assertTrue(vm.send("First question"))
            started.await()
            assertTrue(vm.send("Second question"))
            val second = vm.uiState.first { !it.streaming && it.messages.count { m -> m.text == done } == 2 }
            assertEquals(rate, second.runSpendUsd, 1e-10)
            release.complete(Unit)
            vm.uiState.first { it.currentSessionTitle == "First title" }
            assertEquals(listOf("main", "title", "main"), calls.toList())
            assertEquals(rate, vm.uiState.value.runSpendUsd, 1e-10)
            assertEquals(3 * rate, month.month().first, 1e-10)
        }
    }
}
