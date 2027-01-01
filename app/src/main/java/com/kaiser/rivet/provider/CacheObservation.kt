package com.kaiser.rivet.provider

import java.net.URI
import java.util.Locale
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal enum class CacheRoute { OpenAiChat, OpenAiResponses, DeepSeekChat, Anthropic, Gemini, Unsupported }
internal enum class CacheOutcome { Complete, Missing, Invalid, Unsupported, Interrupted }

/** Only Complete certifies the input/read pair. A null write is never evidence of zero writes. */
internal data class CacheObservation(
    val outcome: CacheOutcome,
    val inputTokens: Long? = null,
    val cacheReadTokens: Long? = null,
    val cacheWriteTokens: Long? = null,
    val promptTokens: Long? = null,
    val toolInputTokens: Long? = null,
)

// Route by actual adapter and exact wire path, not model, price catalog or "compatible" label.
internal fun cacheRoute(config: ProviderConfig): CacheRoute {
    val endpoint = when (config.type) {
        ProviderType.OpenAiCompatible, ProviderType.OpenAi, ProviderType.OpenRouter ->
            Endpoints.openAiChat(config.baseUrl)
        ProviderType.Anthropic -> Endpoints.anthropicChat(config.baseUrl)
        ProviderType.Gemini -> Endpoints.geminiChat(config.baseUrl, config.model)
        ProviderType.ChatGptPlan -> return if (config.nativePlan) CacheRoute.OpenAiResponses else CacheRoute.Unsupported
        ProviderType.Local -> return CacheRoute.Unsupported
    }
    val url = runCatching { URI(endpoint) }.getOrNull() ?: return CacheRoute.Unsupported
    if (!url.scheme.equals("https", true) || (url.port != -1 && url.port != 443) ||
        url.rawUserInfo != null || url.rawFragment != null) return CacheRoute.Unsupported
    val host = url.host?.lowercase(Locale.ROOT) ?: return CacheRoute.Unsupported
    if (config.type == ProviderType.Gemini) {
        return if (host == "generativelanguage.googleapis.com" && url.rawQuery == "alt=sse" &&
            geminiPath.matches(url.rawPath.orEmpty())) CacheRoute.Gemini else CacheRoute.Unsupported
    }
    if (url.rawQuery != null) return CacheRoute.Unsupported
    return when (host + url.rawPath) {
        "api.openai.com/v1/chat/completions", "api.river.ai/v1/chat/completions" -> CacheRoute.OpenAiChat
        "api.deepseek.com/chat/completions", "api.deepseek.com/v1/chat/completions" -> CacheRoute.DeepSeekChat
        "api.anthropic.com/v1/messages" -> CacheRoute.Anthropic
        else -> CacheRoute.Unsupported
    }
}

private val geminiPath = Regex("/v1beta/models/[a-zA-Z0-9._-]+:streamGenerateContent")

/**
 * One per actual request, fed the adapter's already decoded events. Never retain the response
 * body or add together repeated cumulative reports. This does not participate in AgentUsage,
 * spend, occupancy, retry decisions or whether the model's answer is accepted.
 */
internal class CacheAccumulator(val route: CacheRoute) {
    private var result: CacheObservation? = null
    private val missing = CacheObservation(CacheOutcome.Missing)
    private var latest = missing
    private var invalid = false
    private var interrupted = false
    private var fixedPrompt: Long? = null
    private var fixedRead: Long? = null
    private var fixedWrite: Long? = null
    private var lastOutput: Long? = null
    private var lastTotal: Long? = null
    private var lastTools: Long? = null
    private var lastThoughts: Long? = null

    fun accept(root: JsonObject) {
        if (result != null || invalid) return
        when (route) {
            CacheRoute.OpenAiChat, CacheRoute.DeepSeekChat -> {
                // include_usage sends null on ordinary, non-usage chunks.
                val usage = if (root["usage"] == JsonNull) null else root.details("usage")
                if (usage != null) openAi(usage, responses = false) else latest = missing
            }
            CacheRoute.OpenAiResponses -> when (root["type"]?.str()) {
                "response.completed" -> root.details("response")?.details("usage")?.let { openAi(it, responses = true) }
                "response.failed", "response.incomplete", "error" -> interrupted = true
                null -> root.details("usage")?.let { openAi(it, responses = true) }
            }
            CacheRoute.Anthropic -> when (root["type"]?.str()) {
                "message_start" -> root.details("message")?.details("usage")?.let { anthropic(it, delta = false) }
                "message_delta" -> root.details("usage")?.let { anthropic(it, delta = true) }
                "error" -> interrupted = true
                null, "message" -> root.details("usage")?.let { anthropic(it, delta = false) }
            }
            CacheRoute.Gemini -> gemini(root.details("usageMetadata"))
            CacheRoute.Unsupported -> Unit
        }
    }

    // The adapter owns terminal proof: EOF alone or a failed stream is not a completed request.
    fun finish(completed: Boolean): CacheObservation {
        result?.let { return it }
        val outcome = when {
            !completed || interrupted -> CacheOutcome.Interrupted
            route == CacheRoute.Unsupported -> CacheOutcome.Unsupported
            invalid -> CacheOutcome.Invalid
            else -> latest.outcome
        }
        return latest.copy(outcome = outcome).also { result = it }
    }

    private fun openAi(usage: JsonObject, responses: Boolean) {
        val input = usage.count(if (responses) "input_tokens" else "prompt_tokens")
        val output = usage.count(if (responses) "output_tokens" else "completion_tokens")
        val total = usage.count("total_tokens")
        checkOutput(output)
        checkTotal(total, input, output)
        val details = usage.details(if (responses) "input_tokens_details" else "prompt_tokens_details")
        val nested = details?.count("cached_tokens")
        val read: Long?
        val write: Long?
        var covered = true
        if (route == CacheRoute.DeepSeekChat) {
            read = usage.count("prompt_cache_hit_tokens")
            val miss = usage.count("prompt_cache_miss_tokens")
            write = null // A miss is not a write.
            agree(read, nested)
            agree(input, add(read, miss))
            agree(input, add(nested, miss))
            bounded(miss, input)
            covered = miss != null
        } else {
            val topCached = listOf("cached_tokens", "cache_read_input_tokens", "prompt_cache_hit_tokens")
                .firstNotNullOfOrNull { key -> if (key in usage) usage.count(key) else null }
            read = nested ?: topCached
            write = details?.count("cache_write_tokens")
            bounded(write, input)
            bounded(add(read, write), input)
        }
        bounded(nested, input)
        bounded(read, input)
        report(input, read, write, covered = covered)
    }

    private fun anthropic(usage: JsonObject, delta: Boolean) {
        // message_delta is cumulative. Only absent keys may inherit message_start fields.
        fun field(key: String, prior: Long?): Long? {
            if (delta && key !in usage) return prior
            return usage.count(key).also { bounded(prior, it) }
        }
        val prompt = field("input_tokens", latest.promptTokens)
        val read = field("cache_read_input_tokens", latest.cacheReadTokens)
        val write = field("cache_creation_input_tokens", latest.cacheWriteTokens)
        checkOutput(usage.count("output_tokens"))
        report(add(add(prompt, read), write), read, write, prompt)
    }

    private fun gemini(usage: JsonObject?) {
        if (usage == null) {
            // Don't promote a partial earlier report when the last frame has no usage.
            latest = missing
            return
        }
        val prompt = usage.count("promptTokenCount")
        val read = usage.count("cachedContentTokenCount")
        val candidates = usage.count("candidatesTokenCount")
        val thoughts = usage.count("thoughtsTokenCount")
        val total = usage.count("totalTokenCount")
        val tools = if ("toolUsePromptTokenCount" in usage) usage.count("toolUsePromptTokenCount")
            else 0L.takeIf { total != null && total == add(add(prompt, candidates), thoughts) }
        checkOutput(candidates)
        bounded(lastThoughts, thoughts)
        bounded(lastTools, tools)
        if (thoughts != null) lastThoughts = thoughts
        if (tools != null) lastTools = tools
        checkTotal(total, prompt, candidates, thoughts, tools)
        bounded(read, prompt)
        // R covers the prompt, not additional tool input. Keep partial evidence only.
        val fullInput = add(prompt, tools)
        report(fullInput.takeIf { tools == 0L }, read, null, prompt, tools)
    }

    private fun report(
        input: Long?, read: Long?, write: Long?, prompt: Long? = null,
        tools: Long? = null, covered: Boolean = true,
    ) {
        if (route != CacheRoute.Anthropic) {
            // Compare across omissions too, but never fill a later gap from an earlier report.
            agree(fixedPrompt, prompt ?: input)
            agree(fixedRead, read)
            agree(fixedWrite, write)
            if (fixedPrompt == null) fixedPrompt = prompt ?: input
            if (fixedRead == null) fixedRead = read
            if (fixedWrite == null) fixedWrite = write
        }
        val complete = covered && input != null && read != null
        latest = CacheObservation(if (complete) CacheOutcome.Complete else CacheOutcome.Missing,
            input, read, write, prompt, tools)
    }

    private fun JsonObject.details(key: String): JsonObject? {
        val value = get(key) ?: return null
        if (value !is JsonObject) invalid = true
        return value as? JsonObject
    }

    private fun JsonObject.count(key: String): Long? {
        val value = get(key) ?: return null
        val raw = (value as? JsonPrimitive)?.takeUnless { it.isString }?.content
        val count = raw?.takeIf { it.length in 1..19 && it.all { digit -> digit in '0'..'9' } }?.toLongOrNull()
        if (count == null) invalid = true
        return count
    }

    private fun checkOutput(output: Long?) {
        bounded(lastOutput, output)
        if (output != null) lastOutput = output
    }

    private fun checkTotal(total: Long?, vararg parts: Long?) {
        bounded(lastTotal, total)
        if (total != null) lastTotal = total
        var sum = 0L
        for (part in parts) if (part != null) sum = add(sum, part) ?: return
        bounded(sum, total)
        if (parts.all { it != null }) agree(total, sum)
    }

    private fun add(a: Long?, b: Long?): Long? {
        if (a == null || b == null) return null
        if (a <= Long.MAX_VALUE - b) return a + b
        invalid = true
        return null
    }

    private fun agree(a: Long?, b: Long?) {
        if (a != null && b != null && a != b) invalid = true
    }

    private fun bounded(part: Long?, bound: Long?) {
        if (part != null && bound != null && part > bound) invalid = true
    }
}
