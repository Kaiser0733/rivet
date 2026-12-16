package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.ContextBudget
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderError
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.withManualMaxOutputTokens
import com.kaiser.rivet.storage.CodingSessions
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class LowWindowFirstTurnJiTTest {
    private val config = ProviderConfig("river", ProviderType.OpenAiCompatible, "River",
        "https://api.river.ai/v1", "deepseek-ai/DeepSeek-V4.1-Flash-1017",
        manualContextWindowTokens = 16_384).withManualMaxOutputTokens(16_384)

    @Test fun firstFreshSendFitsWithoutTrimmingTheUserOrCompacting() = runBlocking<Unit> {
        val store = CodingSessions(RuntimeEnvironment.getApplication())
        val id = checkNotNull(store.create(null).id)
        val rows = listOf(AgentMessage.user("Keep every part of this request."))
        store.save(rows, true, id)
        val prompt = "Shape of a large fixed prompt. ".repeat(1150)
        val context = ContextPreparation(store, id, provider, config, "fresh", "", useRequestEstimate = true) { messages, _ ->
            AgentRequest(config.model, messages, prompt, ReasoningLevel.Default, emptyList())
        }

        val original = context.requestFor(rows)
        val before = ContextBudget.estimateRequestTokens(original)
        assertTrue("Fixture must need a little more than the ordinary reserve permits: $before", before in 11_900L..12_800L)
        assertEquals(rows, context.prepare(rows))
        val request = context.requestFor(rows)
        val cap = requireNotNull(request.outputLimitOverride)
        assertTrue("Output cap did not fit: $cap", cap >= 1024 && cap < 4096 && before + cap + 512 <= 16_384)
        assertEquals(prompt, request.system)
        assertEquals(rows, request.messages)
        assertEquals(rows, store.load(id).messages)
    }

    @Test fun trulyTooLargeFirstTurnIsNotTruncatedOrSent() = runBlocking<Unit> {
        val store = CodingSessions(RuntimeEnvironment.getApplication())
        val id = checkNotNull(store.create(null).id)
        val rows = listOf(AgentMessage.user("Cannot be clipped. ".repeat(4000)))
        store.save(rows, true, id)
        val context = ContextPreparation(store, id, provider, config, "big", "", useRequestEstimate = true) { messages, _ ->
            AgentRequest(config.model, messages, "", ReasoningLevel.Default, emptyList())
        }
        val failure = runCatching { context.prepare(rows) }.exceptionOrNull()
        assertTrue(failure is ProviderError.ContextUnfit)
        assertEquals(rows, store.load(id).messages)
    }

    private val provider = object : ProviderClient {
        override suspend fun listModels() = error("No provider")
        override suspend fun testConnection() = error("No provider")
        override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                         onDelta: (String) -> Unit) = error("Fresh input cannot need a compaction request")
    }
}
