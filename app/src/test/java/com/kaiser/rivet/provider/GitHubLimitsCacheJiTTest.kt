package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentUsage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubLimitsCacheJiTTest {
    private fun usage(json: String) = openAiUsage(Json.parseToJsonElement(json).jsonObject)

    @Test fun tokenRouterCacheReadInputIsCapturedWithoutKnownScope() {
        val u = usage("""{"usage":{"prompt_tokens":100,"completion_tokens":20,"cache_read_input_tokens":80}}""")
        assertEquals(80L, u?.cacheReadTokens)
        assertEquals(100L, u?.inputTokens)
    }

    @Test fun metaCachedTokensAndCacheCreationAreCaptured() {
        val u = usage("""{"usage":{"prompt_tokens":100,"completion_tokens":20,"prompt_tokens_details":{"cached_tokens":60},"cache_creation_input_tokens":25}}""")
        assertEquals(60L, u?.cacheReadTokens)
        assertEquals(25L, u?.cacheCreationTokens)
    }

    @Test fun anthropicStyleInputTokensAndCacheCreationObjectAreCaptured() {
        val u = usage("""{"usage":{"input_tokens":12,"output_tokens":4,"cache_read_input_tokens":88,"cache_creation":{"ephemeral_5m_input_tokens":7,"ephemeral_1h_input_tokens":3}}}""")
        assertEquals(88L, u?.cacheReadTokens)
        assertEquals(10L, u?.cacheCreationTokens)
        assertEquals(110L, u?.inputTokens)
    }

    @Test fun inputTokensDetailsCachedTokensIsCaptured() {
        val u = usage("""{"usage":{"input_tokens":50,"output_tokens":5,"input_tokens_details":{"cached_tokens":40}}}""")
        assertEquals(40L, u?.cacheReadTokens)
        assertEquals(90L, u?.inputTokens)
    }

    @Test fun promptCacheHitTokensIsCapturedForUnknownProviders() {
        val u = usage("""{"usage":{"prompt_tokens":50,"prompt_cache_hit_tokens":40}}""")
        assertEquals(40L, u?.cacheReadTokens)
    }

    @Test fun cacheReadObjectAndNestedMessageUsageAreCaptured() {
        val nested = usage("""{"choices":[{"message":{"usage":{"prompt_tokens":70,"completion_tokens":3,"prompt_tokens_details":{"cached_tokens":55}}}}]}""")
        assertEquals(55L, nested?.cacheReadTokens)
        assertEquals(70L, nested?.inputTokens)
        val objectRead = usage("""{"usage":{"prompt_tokens":30,"cache_read":{"tokens":18}}}""")
        assertEquals(18L, objectRead?.cacheReadTokens)
    }

    @Test fun streamChunksMergeUsageInsteadOfOverwritingCacheHit() {
        val chunks = mutableListOf<String>()
        val stream = OpenAiAgentStream(onDelta = { chunks += it }, billingScope = null)
        stream.acceptProgress("""{"choices":[{"delta":{"content":"hel"}}],"usage":{"prompt_tokens":100,"completion_tokens":0,"cache_read_input_tokens":80}}""")
        stream.acceptProgress("""{"choices":[{"delta":{"content":"lo"},"finish_reason":"stop"}],"usage":{"prompt_tokens":100,"completion_tokens":5}}""")
        assertEquals("hello", chunks.joinToString(""))
        val u = stream.finalUsage
        assertEquals(80L, u?.cacheReadTokens)
        assertEquals(5L, u?.outputTokens)
        assertEquals(100L, u?.inputTokens)
    }

    @Test fun recordedCacheInputAcceptsCustomRoutesWithLargerTotals() {
        val u = AgentUsage(inputTokens = 100, outputTokens = 20, cacheReadTokens = 80, totalTokens = 150)
        assertEquals(100L, u.recordedCacheInput(ProviderType.OpenAiCompatible))
    }
}
