package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentUsage
import org.junit.Assert.*
import org.junit.Test

class PlanReceiptJiTTest {
    private val counts = """{"input_tokens":20,"output_tokens":5,"total_tokens":25,
        "input_tokens_details":{"cached_tokens":12,"cache_write_tokens":8},
        "output_tokens_details":{"reasoning_tokens":3}}"""
    private val expected = AgentUsage(20, 5, 12, 3, 25, 8)

    private fun terminal(type: String, usage: String = counts) = ResponsesAgentStream {}.apply {
        accept("""{"type":"response.$type","response":{"usage":$usage}}""")
    }

    @Test fun writesAreNotASecondInputAndReasoningIsNotASecondOutput() {
        assertEquals(expected, terminal("completed").response().usage)
    }

    @Test fun failedUsageIsRetainedWithoutConvertingFailureToSuccess() {
        val error = assertThrows(ProviderError.ProviderMessage::class.java) { terminal("failed").response() }
        assertEquals(expected, error.billedUsage)
    }

    @Test fun incompleteUsageIsRetainedWithoutConvertingFailureToSuccess() {
        val error = assertThrows(ProviderError.IncompleteGeneration::class.java) { terminal("incomplete").response() }
        assertEquals(expected, error.billedUsage)
    }

    @Test fun doneAliasIsNotACompletedPlanResponse() {
        assertThrows(ProviderError.IncompleteGeneration::class.java) { terminal("done").response() }
    }

    @Test fun contradictionsAndMalformedCountsAreUnknown() {
        val inconsistent = counts.replace("cache_write_tokens\":8", "cache_write_tokens\":9")
        val invalid = terminal("completed", inconsistent).response().usage
        assertNull(invalid?.cacheReadTokens)
        assertNull(invalid?.cacheCreationTokens)
        assertNull(terminal("completed", """{"input_tokens":"0"}""").response().usage?.inputTokens)
        assertNull(terminal("completed", """{"input_tokens":{}}""").response().usage?.inputTokens)
        assertNull(terminal("completed", counts.replace("reasoning_tokens\":3", "reasoning_tokens\":7"))
            .response().usage?.reasoningTokens)
        assertNull(terminal("completed", counts.replace("total_tokens\":25", "total_tokens\":26"))
            .response().usage?.totalTokens)
        assertEquals(0L, terminal("completed", """{"input_tokens":0}""").response().usage?.inputTokens)
    }
}
