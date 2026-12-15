package com.kaiser.rivet.provider

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class QuotaFailureJiTTest {
    @Test fun messageFreeQuotaErrorsAreNotParseFailures() {
        val payload = """{"type":"error","error":{"type":"usage_limit_reached","limit_window_minutes":300}}"""
        val failures = listOf(
            runCatching { OpenAiAgentStream(onDelta = {}).accept(payload) },
            runCatching { AnthropicAgentStream(onDelta = {}).accept(payload) },
            runCatching { GeminiAgentStream(onDelta = {}).accept(payload) },
        )
        for (result in failures) {
            val failure = result.exceptionOrNull()
            assertTrue(failure.toString(), failure is ProviderError.UsageLimit)
            assertTrue("5-hour" in (failure as ProviderError).text())
            assertNull(failure.requestRetryDelay(0))
        }
    }

    @Test fun flatAndNestedResponseErrorsRecognizeExactCodesAndBothWindows() {
        for (payload in listOf(
            """{"type":"error","code":"usage_limit_reached","limit_window_minutes":10080}""",
            """{"type":"response.failed","response":{"error":{"code":"rate_limit_error","type":"usage_limit_reached","limit_window_minutes":10080}}}""",
            """{"error":{"code":"subscription_sharing_usage_limit_exceeded","limit_window_minutes":10080}}""",
        )) {
            val stream = ResponsesAgentStream {}
            val error = runCatching { stream.accept(payload); stream.response() }.exceptionOrNull()
            assertTrue(payload, error is ProviderError.UsageLimit)
            val message = (error as ProviderError).text()
            assertTrue(message, "weekly" in message)
            assertFalse(message, "Resets" in message)
            assertNull(error.requestRetryDelay(0))
        }
    }

    @Test fun resetUsesTheProviderEpochInTheLocalTimeZoneNotRetryAfter() {
        val epoch = Instant.now().plusSeconds(3600).epochSecond
        val expected = DateTimeFormatter.ofPattern("MMM d, HH:mm:ss", Locale.US)
            .withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(epoch))
        val failure = httpError(429, """{"error":{"code":"usage_limit_exceeded","limit_window_minutes":300,
            "resets_at":$epoch,"message":"Bearer secret","resets_in_seconds":3500}}""", "2")
        val message = failure.text()
        assertTrue(message, expected in message && "5-hour" in message)
        assertFalse(message, "secret" in message)
        assertNull(failure.requestRetryDelay(0))
    }

    @Test fun invalidResetNeverTurnsIntoAGuess() {
        for (reset in listOf("-1", "0", "null", "1.1", """{"token":"secret"}""",
            "9999999999999999999999999999", "1797442244123", """"secret"""")) {
            val failure = httpError(429, """{"error":{"type":"usage_limit_reached","resets_at":$reset,
                "resets_in_seconds":$reset,"limit_window_minutes":42,"message":"secret"}}""", "12")
            assertTrue(failure is ProviderError.UsageLimit)
            val message = failure.text()
            assertFalse(message, "Resets" in message || "weekly" in message || "5-hour" in message || "secret" in message)
        }
    }

    @Test fun unknownOrUnrelatedErrorsDoNotClaimAQuotaWindow() {
        val body = """{"error":{"type":"rate_limit_error","code":"usage_limit_reached_soon",
            "message":"usage_limit_reached","limit_window_minutes":300,"resets_in_seconds":100}}"""
        assertTrue(httpError(429, body) is ProviderError.RateLimited)
        assertTrue(httpError(429, """{"error":{"code":"rate_limit_exceeded","message":"Quota exceeded per minute"}}""")
            is ProviderError.RateLimited)
        assertTrue(httpError(429, """{"error":{"type":"rate_limit_error","code":"insufficient_quota"}}""")
            is ProviderError.UsageLimit)
        assertTrue(httpError(429, """{"error":{"type":"rate_limit_error","message":"You exceeded your current quota"}}""")
            is ProviderError.UsageLimit)
        assertTrue(httpError(429, """{"error":{"status":"RESOURCE_EXHAUSTED","code":"subscription_sharing_usage_limit_exceeded"}}""")
            is ProviderError.UsageLimit)
        val cap = """{"error":{"code":"usage_limit_reached","message":"Denied"}}"""
        assertTrue(httpError(401, cap) is ProviderError.Unauthorized)
        assertTrue(httpError(403, cap) is ProviderError.Forbidden)
        assertTrue(httpError(503, cap) is ProviderError.Server)
        assertTrue(httpError(400, """{"error":{"code":"context_length_exceeded","message":"quota exceeded"}}""")
            is ProviderError.ContextOverflow)
        assertTrue(httpError(429, """{"error":{"status":"RESOURCE_EXHAUSTED","code":"quota_exceeded","message":"Quota exceeded"}}""")
            is ProviderError.ResourceExhausted)
        val malformed = runCatching { OpenAiAgentStream(onDelta = {}).accept("""{"error":{"type":"unknown"}}""") }
        assertTrue(malformed.exceptionOrNull() is ProviderError.InvalidResponse)
        val stream = ResponsesAgentStream {}
        stream.accept("""{"type":"response.output_text.delta","delta":"usage_limit_reached"}""")
        stream.accept("""{"type":"response.completed","response":{}}""")
        assertEquals("usage_limit_reached", stream.response().text)
    }
}
