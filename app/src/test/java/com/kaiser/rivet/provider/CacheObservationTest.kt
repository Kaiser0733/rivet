package com.kaiser.rivet.provider

import com.kaiser.rivet.provider.CacheOutcome.Complete
import com.kaiser.rivet.provider.CacheOutcome.Interrupted
import com.kaiser.rivet.provider.CacheOutcome.Invalid
import com.kaiser.rivet.provider.CacheOutcome.Missing
import com.kaiser.rivet.provider.CacheRoute.Anthropic
import com.kaiser.rivet.provider.CacheRoute.DeepSeekChat
import com.kaiser.rivet.provider.CacheRoute.Gemini
import com.kaiser.rivet.provider.CacheRoute.OpenAiChat
import com.kaiser.rivet.provider.CacheRoute.OpenAiResponses
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class CacheObservationTest {
    private fun json(raw: String) = Json.parseToJsonElement(raw).jsonObject

    private fun observe(route: CacheRoute, vararg events: String, completed: Boolean = true): CacheObservation {
        val stream = CacheAccumulator(route)
        events.forEach { stream.accept(json(it)) }
        return stream.finish(completed)
    }

    private fun chat(read: String, extra: String = "", input: String = "100") =
        """{"usage":{"prompt_tokens":$input,"prompt_tokens_details":{"cached_tokens":$read$extra}}}"""

    private fun route(type: ProviderType, baseUrl: String = type.defaultBaseUrl, model: String = "model-1.0") =
        cacheRoute(ProviderConfig("id", type, "openai", baseUrl, model))

    @Test fun directAdapterAndEndpointNotDisplayNameOrModelEstablishTheFormat() {
        assertEquals(OpenAiChat, route(ProviderType.OpenAi))
        assertEquals(OpenAiChat, route(ProviderType.OpenAiCompatible, "https://API.OPENAI.COM:443/v1/chat/completions/"))
        assertEquals(OpenAiChat, route(ProviderType.OpenAiCompatible, "https://api.river.ai/v1", "deepseek-ai/DeepSeek-V4.1-Flash"))
        assertEquals(OpenAiResponses, route(ProviderType.ChatGptPlan))
        assertEquals(DeepSeekChat, route(ProviderType.OpenAiCompatible, "https://api.deepseek.com"))
        assertEquals(DeepSeekChat, route(ProviderType.OpenAiCompatible, "https://api.deepseek.com/v1"))
        assertEquals(Anthropic, route(ProviderType.Anthropic, "https://api.anthropic.com/v1/"))
        assertEquals(Gemini, route(ProviderType.Gemini))
        assertEquals(Gemini, route(ProviderType.Gemini, "https://generativelanguage.googleapis.com/v1beta", "models/gemini"))
    }

    @Test fun incompatibleEndpointsAndGatewaysDoNotAcquireDirectCacheSemantics() {
        listOf(
            "http://api.openai.com/v1", "https://api.openai.com/v1?mode=chat", "https://api.openai.com/v1#fragment",
            "https://user@api.openai.com/v1", "https://api.openai.com:444/v1", "https://api.openai.com.evil.test/v1",
            "https://api.openai.com/gateway/v1", "https://api.openai.com/V1", "https://api.openai.com/%761",
            "https://api.deepseek.com/anthropic", "https://generativelanguage.googleapis.com/v1beta/openai",
            "https://api.river.ai.example/v1", "https://api.river.ai/proxy/v1",
            "https://api.river.ai/v1?scope=sample", "https://gateway.example/openai/v1", "not a URL",
        ).forEach { assertEquals(it, CacheRoute.Unsupported, route(ProviderType.OpenAiCompatible, it, "gpt-6.3-astra")) }
        assertEquals(CacheRoute.Unsupported, route(ProviderType.OpenRouter))
        assertEquals(CacheRoute.Unsupported, route(ProviderType.Local))
        assertEquals(CacheRoute.Unsupported, route(ProviderType.ChatGptPlan, "https://gateway.example/v1"))
        assertEquals(CacheRoute.Unsupported, route(ProviderType.Anthropic, "https://api.deepseek.com/anthropic"))
        assertEquals(CacheRoute.Unsupported, route(ProviderType.Gemini, model = "a/b"))
        assertEquals(CacheObservation(CacheOutcome.Unsupported), observe(CacheRoute.Unsupported, chat("80")))
    }

    @Test fun zeroMissingAndMalformedAreNotInterchangeable() {
        assertEquals(CacheObservation(Complete, 100, 0), observe(OpenAiChat, chat("0")))
        assertEquals(CacheObservation(Complete, 0, 0), observe(OpenAiChat, chat("0", input = "0")))
        assertEquals(CacheObservation(Missing, 100), observe(OpenAiChat, """{"usage":{"prompt_tokens":100}}"""))
        for (bad in listOf("null", "true", "\"80\"", "[]", "{}", "-1", "1.5", "1e1", "9223372036854775808")) {
            assertEquals(bad, CacheObservation(Invalid, 100), observe(OpenAiChat, chat(bad)))
            assertEquals(bad, Invalid, observe(OpenAiChat, chat("0", input = bad)).outcome)
        }
        for (bad in listOf("[]", "null", "1", "\"oops\"")) {
            assertEquals(Invalid, observe(OpenAiChat, """{"usage":{"prompt_tokens":100,"prompt_tokens_details":$bad}}""").outcome)
            // include_usage normally emits a null usage envelope before the final chunk.
            val expected = if (bad == "null") Missing else Invalid
            assertEquals(expected, observe(OpenAiChat, """{"usage":$bad}""").outcome)
        }
    }

    @Test fun validateBucketsBeforeTheSessionSumCanHideAnImpossibleRead() {
        fun rows(vararg counts: Int) = counts.map { observe(OpenAiChat, chat(it.toString())).outcome }
        assertEquals(listOf(Complete, Complete, Complete), rows(100, 70, 60))
        assertEquals(listOf(Invalid, Complete, Complete), rows(101, 69, 60))
        assertEquals(CacheObservation(Complete, 100, 80, 10), observe(OpenAiChat, chat("80", ""","cache_write_tokens":10""")))
        assertEquals(Invalid, observe(OpenAiChat, chat("80", ""","cache_write_tokens":21""")).outcome)
        assertEquals(Invalid, observe(OpenAiChat, chat("80", ""","cache_write_tokens":"10"""")).outcome)
        assertEquals(CacheObservation(Complete, Long.MAX_VALUE, Long.MAX_VALUE),
            observe(OpenAiChat, chat(Long.MAX_VALUE.toString(), input = Long.MAX_VALUE.toString())))
        assertEquals(Invalid, observe(OpenAiChat,
            chat(Long.MAX_VALUE.toString(), ""","cache_write_tokens":1""", Long.MAX_VALUE.toString())).outcome)
    }

    @Test fun totalCannotContradictInputAndOutputOrWrap() {
        fun observeTotal(input: Long, total: Long) = observe(OpenAiChat,
            """{"usage":{"prompt_tokens":$input,"prompt_tokens_details":{"cached_tokens":80},"completion_tokens":11,"total_tokens":$total}}""")
        assertEquals(Complete, observeTotal(100, 111).outcome)
        assertEquals(Invalid, observeTotal(100, 110).outcome)
        assertEquals(Invalid, observeTotal(Long.MAX_VALUE, Long.MAX_VALUE).outcome)
    }

    @Test fun responsesUsesOnlyTerminalInputDetailsNotReasoningOrBilling() {
        val created = """{"type":"response.created","response":{"usage":null}}"""
        val end = """{"type":"response.completed","response":{"usage":{"input_tokens":100,"input_tokens_details":{"cached_tokens":80,"cache_write_tokens":10},"output_tokens":25,"output_tokens_details":{"reasoning_tokens":20},"total_tokens":125}}}"""
        assertEquals(CacheObservation(Complete, 100, 80, 10), observe(OpenAiResponses, created, end))
        assertEquals(Invalid, observe(OpenAiResponses, end.replace("tokens\":10}", "tokens\":21}")).outcome)
        assertEquals(Interrupted, observe(OpenAiResponses, end.replace("response.completed", "response.incomplete")).outcome)
        assertEquals(Interrupted, observe(OpenAiResponses, created, completed = false).outcome)
    }

    @Test fun deepSeekRequiresAllThreeBucketsAndNoConflictingAlias() {
        fun deep(bucket: String) = observe(DeepSeekChat, """{"usage":{"prompt_tokens":100,$bucket}}""")
        val buckets = """"prompt_cache_hit_tokens":80,"prompt_cache_miss_tokens":20"""
        assertEquals(CacheObservation(Complete, 100, 80), deep(buckets))
        assertEquals(Complete, deep(buckets + ""","prompt_tokens_details":{"cached_tokens":80}""").outcome)
        assertEquals(Invalid, deep(buckets + ""","prompt_tokens_details":{"cached_tokens":79}""").outcome)
        assertEquals(Invalid, deep(buckets.replace(":20", ":21")).outcome)
        assertEquals(Missing, deep(""""prompt_cache_hit_tokens":80""").outcome)
        assertEquals(Missing, deep(""""prompt_cache_miss_tokens":20,"prompt_tokens_details":{"cached_tokens":80}""").outcome)
        assertEquals(Invalid, deep(buckets.replace(":80", ":9223372036854775807")).outcome)
    }

    private val start = """{"type":"message_start","message":{"usage":{"input_tokens":20,"cache_read_input_tokens":70,"cache_creation_input_tokens":30,"output_tokens":1}}}"""
    private val delta = """{"type":"message_delta","usage":{"output_tokens":10}}"""
    private val stop = """{"type":"message_stop"}"""

    @Test fun anthropicInputIncludesReadAndWriteExactlyOnce() {
        assertEquals(CacheObservation(Complete, 120, 70, 30, 20), observe(Anthropic, start, delta, delta, stop))
        assertEquals(CacheObservation(Complete, 120, 70, 30, 20),
            observe(Anthropic, start, delta.replace(""""output_tokens":10""", """"input_tokens":20,"output_tokens":8"""), delta, stop))
        assertEquals(Missing, observe(Anthropic, start.replace(""","cache_creation_input_tokens":30""", ""), delta, stop).outcome)
        assertEquals(Invalid, observe(Anthropic, start.replace(":20", ":9223372036854775807"), stop).outcome)
    }

    @Test fun explicitInvalidAnthropicReplacementCannotFallBackToAnOlderReport() {
        val bad = """{"type":"message_delta","usage":{"cache_read_input_tokens":"70","output_tokens":2}}"""
        val seen = observe(Anthropic, start, bad, delta, stop)
        assertEquals(Invalid, seen.outcome)
        assertNull(seen.cacheReadTokens)
        assertEquals(Interrupted, observe(Anthropic, start, delta, completed = false).outcome)
    }

    private val gemini = """{"usageMetadata":{"promptTokenCount":100,"cachedContentTokenCount":80,"candidatesTokenCount":20,"thoughtsTokenCount":12,"totalTokenCount":132}}"""

    @Test fun geminiRequiresProvenZeroToolsForAPromptOnlyRead() {
        val tools = gemini.replace(":132", """:139,"toolUsePromptTokenCount":7""")
        assertEquals(CacheObservation(Missing, null, 80, null, 100, 7), observe(Gemini, tools))
        assertEquals(CacheObservation(Complete, 100, 80, null, 100, 0), observe(Gemini, gemini))
        assertEquals(Missing, observe(Gemini, gemini.replace(":132", ":139")).outcome)
        assertEquals(Missing, observe(Gemini, gemini.replace(""","thoughtsTokenCount":12""", "")).outcome)
        assertEquals(Complete, observe(Gemini, """{"usageMetadata":{"promptTokenCount":100,"cachedContentTokenCount":0,"toolUsePromptTokenCount":0}}""").outcome)
        val badTools = observe(Gemini, gemini.replace(":132", """:132,"toolUsePromptTokenCount":null"""))
        assertEquals(Invalid, badTools.outcome)
        assertNull(badTools.toolInputTokens)
        assertEquals(Invalid, observe(Gemini, tools.replace(":139", ":138")).outcome)
        assertEquals(Invalid, observe(Gemini, tools.replace(":80", ":101")).outcome)
        assertEquals(Invalid, observe(Gemini, tools.replace(":100", ":9223372036854775807")).outcome)
    }

    @Test fun streamsNeverAddRepeatedReportsOrInheritAnEarlierPartialChunk() {
        assertEquals(CacheObservation(Complete, 100, 80), observe(OpenAiChat, """{"usage":null}""", chat("80"), chat("80")))
        assertEquals(Invalid, observe(OpenAiChat, chat("80"), chat("70")).outcome)
        assertEquals(Invalid, observe(OpenAiChat, chat("80"), """{"usage":null}""", chat("70")).outcome)
        assertEquals(Missing, observe(OpenAiChat, chat("80"), """{"usage":null}""").outcome)
        assertEquals(Invalid, observe(OpenAiChat, chat("-1"), chat("80")).outcome)
        assertEquals(Missing, observe(OpenAiChat, chat("80"), """{"usage":{"prompt_tokens":100}}""").outcome)
        assertEquals(Complete, observe(Gemini, gemini.replace(":20", ":15").replace(":132", ":127"), gemini).outcome)
        assertEquals(Missing, observe(Gemini, gemini, """{"candidates":[{"finishReason":"STOP"}]}""").outcome)
        assertEquals(Interrupted, observe(OpenAiChat, chat("80"), completed = false).outcome)
        val once = CacheAccumulator(OpenAiChat)
        val receipt = once.finish(false)
        once.accept(json(chat("80")))
        assertSame(receipt, once.finish(true))
    }

    @Test fun legacyAnswerUsageAndSpendEvidenceRemainIndependent() {
        val root = json(chat("80", ""","cache_write_tokens":21"""))
        val before = openAiUsage(root)
        val observation = CacheAccumulator(OpenAiChat).apply { accept(root) }.finish(true)
        assertEquals(Invalid, observation.outcome)
        assertEquals(100L, before?.inputTokens)
        assertEquals(80L, before?.cacheReadTokens)
        assertNull(before?.cacheCreationTokens)
        assertEquals(before, openAiUsage(root))
    }
}
