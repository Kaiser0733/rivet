package com.kaiser.rivet.provider

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val quotaCodes = setOf(
    PLAN_USAGE_LIMIT_CODE, "usage_limit_reached", "usage_limit_exceeded", "quota_exceeded",
    "insufficient_quota", "organization_usage_limit_exceeded", "credit_balance_exhausted",
    "api_key_spend_limit_exceeded", "project_spend_limit_exceeded",
)

// Only read error fields. A message can echo the prompt, a key or an unrelated limit.
internal fun JsonObject.quotaFailure(): ProviderError.UsageLimit? {
    val response = this["response"]?.obj()
    val error = response?.get("error")?.obj() ?: this["error"]?.obj() ?: this
    val code = error["code"]?.str() ?: this["code"]?.str()
    val type = error["type"]?.str()
    val status = error["status"]?.str()
    if (status == "RESOURCE_EXHAUSTED" && code != PLAN_USAGE_LIMIT_CODE && type != PLAN_USAGE_LIMIT_CODE) return null
    if (code !in quotaCodes && type !in quotaCodes && status !in quotaCodes) return null

    fun integer(key: String) = (error[key] as? JsonPrimitive)?.content?.toLongOrNull()
    val window = integer("limit_window_minutes")
    val maxSeconds = when (window) {
        300L, 10080L -> window * 60L
        else -> 31L * 86400
    }
    val now = Instant.now().epochSecond
    val reset = integer("resets_at")?.takeIf { it > now && it <= now + maxSeconds }
        ?: integer("resets_in_seconds")?.takeIf { it in 1..maxSeconds }?.let { now + it }
    return ProviderError.UsageLimit(window, reset?.let(Instant::ofEpochSecond))
}

private val resetTime = DateTimeFormatter.ofPattern("MMM d, HH:mm:ss 'UTC'xxx", Locale.US)

internal fun ProviderError.UsageLimit.description(): String = buildString {
    append(ProviderError.UsageLimit.TITLE)
    when (windowMinutes) {
        300L -> append(" (5-hour window)")
        10080L -> append(" (weekly)")
    }
    append('.')
    if (resetAt != null) {
        append(" Resets at ").append(resetTime.withZone(ZoneId.systemDefault()).format(resetAt)).append('.')
    } else {
        append(" Check your provider's billing or usage settings.")
    }
}
