package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentUsage
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

private fun JsonElement?.count(): Long? =
    (this as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }

private fun openAiUsageObject(root: JsonObject): JsonObject? =
    root["usage"]?.obj()
        ?: root["message"]?.obj()?.get("usage")?.obj()
        ?: root["response"]?.obj()?.get("usage")?.obj()
        ?: root["choices"]?.arr()?.firstOrNull()?.obj()?.get("message")?.obj()?.get("usage")?.obj()

private fun cacheReadObject(value: JsonElement?): Long? {
    if (value == null) return null
    if (value is JsonPrimitive) return value.count()
    val obj = value as? JsonObject ?: return null
    return obj["tokens"].count() ?: obj["count"].count() ?: obj["value"].count()
}

private fun cacheCreationObject(value: JsonElement?): Long? {
    if (value == null) return null
    if (value is JsonPrimitive) return value.count()
    val obj = value as? JsonObject ?: return null
    var sum = 0L
    var found = false
    for ((_, item) in obj) {
        val count = item.count() ?: continue
        found = true
        sum = try { Math.addExact(sum, count) } catch (_: ArithmeticException) { return null }
    }
    return sum.takeIf { found }
}

internal fun openAiUsage(root: JsonObject, documentedCacheWrites: Boolean = false,
                         billingScope: String? = null): AgentUsage? {
    val usage = openAiUsageObject(root) ?: return null
    val prompt = usage["prompt_tokens"].count()
    val rawInput = usage["input_tokens"].count()
    val output = usage["completion_tokens"].count() ?: usage["output_tokens"].count()
    val total = usage["total_tokens"].count()
    val promptDetails = usage["prompt_tokens_details"]?.obj()
    val inputDetails = usage["input_tokens_details"]?.obj()
    val cache = promptDetails?.get("cached_tokens").count()
        ?: inputDetails?.get("cached_tokens").count()
        // Some compatible routes such as Kimi report the cached subset at the usage top level.
        ?: usage["cached_tokens"].count()
        ?: usage["cache_read_input_tokens"].count()
        ?: inputDetails?.get("cache_read_input_tokens").count()
        ?: promptDetails?.get("cache_read_input_tokens").count()
        ?: usage["prompt_cache_hit_tokens"].count()
        ?: cacheReadObject(usage["cache_read"])
    val reasoning = usage["completion_tokens_details"]?.obj()?.get("reasoning_tokens").count()
        ?: usage["output_tokens_details"]?.obj()?.get("reasoning_tokens").count()
        ?: usage["reasoning_tokens"].count()
    val creation = usage["cache_creation_input_tokens"].count()
        ?: cacheCreationObject(usage["cache_creation"])
        ?: promptDetails?.get("cache_creation_input_tokens").count()
        ?: inputDetails?.get("cache_creation_input_tokens").count()
        ?: (if (documentedCacheWrites) promptDetails?.get("cache_write_tokens").count() else null)
    // Anthropic-style usage reports input_tokens without the cache categories; OpenAI
    // prompt_tokens/input_tokens already include cached tokens as a subset.
    val anthropicStyle = usage["cache_read_input_tokens"] != null ||
        usage["cache_creation_input_tokens"] != null || usage["cache_creation"] != null ||
        inputDetails?.get("cache_read_input_tokens") != null ||
        promptDetails?.get("cache_read_input_tokens") != null
    val input = if (prompt == null && rawInput != null && anthropicStyle) {
        try {
            Math.addExact(Math.addExact(rawInput, cache ?: 0L), creation ?: 0L)
        } catch (_: ArithmeticException) { rawInput }
    } else prompt ?: rawInput
    val cost = if (billingScope == "openrouter") (usage["cost"] as? JsonPrimitive)?.doubleOrNull
        ?.takeIf { it.isFinite() && it >= 0.0 } else null
    if (listOf(input, output, total, cache, reasoning, creation).all { it == null } && cost == null) return null
    return AgentUsage(input, output, cache, reasoning, total, cacheCreationTokens = creation, reportedCostUsd = cost)
}

internal fun anthropicUsage(root: JsonObject): AgentUsage? {
    val usage = root["usage"]?.obj() ?: return null
    val input = usage["input_tokens"].count()
    val output = usage["output_tokens"].count()
    val cache = usage["cache_read_input_tokens"].count()
    val creation = usage["cache_creation_input_tokens"].count()
    if (input == null && output == null && cache == null && creation == null) return null
    return AgentUsage(input, output, cache, cacheCreationTokens = creation)
}

internal fun AgentUsage.contextInputTokens(type: ProviderType): Long? {
    if (type != ProviderType.Anthropic) return inputTokens
    if (inputTokens == null && cacheReadTokens == null && cacheCreationTokens == null) return null
    return try {
        Math.addExact(Math.addExact(inputTokens ?: 0L, cacheReadTokens ?: 0L), cacheCreationTokens ?: 0L)
    } catch (_: ArithmeticException) { null }
}

internal fun geminiUsage(root: JsonObject): AgentUsage? {
    val usage = root["usageMetadata"]?.obj() ?: return null
    val input = usage["promptTokenCount"].count()
    val output = usage["candidatesTokenCount"].count()
    val total = usage["totalTokenCount"].count()
    val cache = usage["cachedContentTokenCount"].count()
    val reasoning = usage["thoughtsTokenCount"].count()
    if (listOf(input, output, total, cache, reasoning).all { it == null }) return null
    return AgentUsage(input, output, cache, reasoning, total)
}

// Input semantics on a saved response. This never certifies the attempt ledger.
internal fun AgentUsage.recordedCacheInput(type: ProviderType?): Long? {
    val input = inputTokens?.takeIf { it >= 0 } ?: return null
    val read = cacheReadTokens?.takeIf { it >= 0 } ?: return null
    return when (type) {
        ProviderType.Local, null -> null
        ProviderType.Anthropic -> cacheCreationTokens?.takeIf { it >= 0 }?.let { contextInputTokens(type) }
        ProviderType.Gemini -> input.takeIf {
            // Gemini reports cached prompt tokens separately from extra tool-use prompt input.
            val remaining = totalTokens?.takeIf { it >= input }?.minus(input)
            val output = outputTokens?.takeIf { it >= 0 }
            remaining != null && output != null && remaining >= output &&
                remaining - output == (reasoningTokens ?: 0)
        }
        ProviderType.ChatGptPlan, ProviderType.OpenAi, ProviderType.OpenRouter ->
            input.takeIf {
                val total = totalTokens
                val output = outputTokens
                read <= input && (total == null || (total >= input && (output == null || total - input == output)))
            }
        ProviderType.OpenAiCompatible ->
            input.takeIf {
                val total = totalTokens
                read <= input && (total == null || total >= input)
            }
    }
}
