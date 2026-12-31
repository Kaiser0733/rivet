package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentStopReason
import com.kaiser.rivet.agent.AgentUsage
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.Headers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RateLimitResilienceJiTTest {
    private class FakeClock {
        var now = 0L
        suspend fun sleep(ms: Long) {
            now += ms
        }
    }

    private fun request(purpose: RequestPurpose = RequestPurpose.Conversation) = AgentRequest(
        model = "m",
        messages = emptyList(),
        system = "",
        reasoning = ReasoningLevel.Default,
        tools = emptyList(),
        purpose = purpose,
    )


    @Test fun agentLoopHonorsLargeRetryAfterWithVirtualTimeWithoutStorm() = runTest {
        val start = testScheduler.currentTime
        val times = mutableListOf<Long>()
        var attempts = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                times += testScheduler.currentTime - start
                if (attempts++ == 0) throw ProviderError.RateLimited(retryAfterMs = 60_000)
                AgentResponse(text = "Recovered")
            },
            prepareTool = { error("No tool requested") },
            requestApproval = { error("No approval required") },
        ).run(listOf(AgentMessage.user("Continue")), emptyList())
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals(listOf(0L, 60_000L), times)
        assertEquals(2, attempts)
    }

    @Test fun foregroundRequestsQueueBehindOneAnotherUnderPressure() = runBlocking {
        val fake = FakeClock()
        val traffic = ProviderTraffic({ fake.now }, { fake.sleep(it) }, { 1.0 })
        val key = TrafficKey("p", ProviderType.OpenAi, "https://example.invalid/v1", "m")
        traffic.recordFailure(key, ProviderError.RateLimited(retryAfterMs = 1_000))
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            traffic.admit(key, TrafficPriority.Foreground, 10)
        }
        val firstLease = requireNotNull(first.await())
        assertEquals(1_000L, fake.now)
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            traffic.admit(key, TrafficPriority.Foreground, 10)
        }
        assertFalse("second request queues while the first is in flight", second.isCompleted)
        assertEquals(1_000L, fake.now)
        traffic.settleCancelled(firstLease)
        val secondLease = requireNotNull(second.await())
        traffic.settleCancelled(secondLease)
    }

    @Test fun largeRetryAfterIsHonoredInsteadOfDroppedToTenSeconds() {
        val error = ProviderError.RateLimited(retryAfterMs = 120_000)
        assertEquals(120_000L, error.requestRetryDelay(0))
        assertNotNull("rate limits keep a wider retry budget", error.requestRetryDelay(11))
        assertNull("retry storm still ends eventually", error.requestRetryDelay(12))
        assertEquals("explicit Retry-After above the wait cap is bounded",
            5 * 60_000L, ProviderError.RateLimited(retryAfterMs = 3_600_000).requestRetryDelay(0))
    }

    @Test fun retryAfterParsesSecondsDecimalsAndHttpDates() {
        assertEquals(5_000L, parseRetryAfter("5"))
        assertEquals(1_500L, parseRetryAfter("1.5"))
        val now = 1_700_000_000_000L
        val date = DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC)
            .format(Instant.ofEpochMilli(now + 12_000))
        assertEquals(12_000L, parseRetryAfter(date, now))
        assertNull(parseRetryAfter("0"))
        assertNull(parseRetryAfter("not a date"))
    }

    @Test fun retryAfterFallsBackToRateLimitedBodyAndLearnsProviderLimits() {
        val openAi = httpError(429,
            """{"error":{"message":"Request too large for model on tokens per minute (TPM): limit 6000, requested 7000","retry_after":3}}""")
        assertTrue(openAi is ProviderError.RateLimited)
        openAi as ProviderError.RateLimited
        assertEquals(3_000L, openAi.retryAfterMs)
        assertEquals(6_000L, openAi.limitTokensPerMinute)

        val gemini = httpError(429,
            """{"error":{"status":"RESOURCE_EXHAUSTED","message":"Quota exceeded for quota metric 'Generate Content API requests per minute' and limit 'GenerateContentRequestsPerMinutePerProjectPerModel-FreeTier' of 15 per minute per project."}}""")
        assertTrue(gemini is ProviderError.ResourceExhausted)
        gemini as ProviderError.ResourceExhausted
        assertEquals(15, gemini.limitRequestsPerMinute)
    }

    @Test fun retryAfterMsHeaderAndRateLimitHeadersAreRead() {
        val headers = Headers.Builder()
            .add("Retry-After", "4")
            .add("x-ratelimit-limit-tokens", "900000")
            .add("x-ratelimit-limit-requests", "30")
            .build()
        assertEquals(4_000L, headers.retryAfterMs())
        val millis = Headers.Builder().add("retry-after-ms", "250").build()
        assertEquals(250L, millis.retryAfterMs())
    }

    @Test fun streamErrorEventsBecomeRetryableRateLimits() {
        val openAi = runCatching {
            OpenAiAgentStream(onDelta = {}).accept("""{"error":{"code":"rate_limit_exceeded","message":"too many requests"}}""")
        }.exceptionOrNull()
        assertTrue(openAi.toString(), openAi is ProviderError.RateLimited)

        val anthropic = runCatching {
            AnthropicAgentStream(onDelta = {}).accept(
                """{"type":"error","error":{"type":"rate_limit_error","message":"slow down"}}""")
        }.exceptionOrNull()
        assertTrue(anthropic.toString(), anthropic is ProviderError.RateLimited)

        val gemini = runCatching {
            GeminiAgentStream(onDelta = {}).accept(
                """{"error":{"status":"RESOURCE_EXHAUSTED","message":"Quota exceeded for requests per minute of 10 per minute"}}""")
        }.exceptionOrNull()
        assertTrue(gemini.toString(), gemini is ProviderError.ResourceExhausted)
    }

    @Test fun backgroundRequestsSkipInsteadOfHammering() = runBlocking {
        val fake = FakeClock()
        val traffic = ProviderTraffic({ fake.now }, { fake.sleep(it) }, { 1.0 })
        val key = TrafficKey("p", ProviderType.OpenAi, "https://example.invalid/v1", "m")
        val foreground = requireNotNull(traffic.admit(key, TrafficPriority.Foreground, 100))
        assertNull("title/archive work never races a live foreground request",
            traffic.admit(key, TrafficPriority.Background, 100))
        traffic.complete(foreground, AgentResponse(text = "ok"), request())
        val background = traffic.admit(key, TrafficPriority.Background, 100)
        assertNotNull("background work still runs when the route is idle", background)
        traffic.complete(requireNotNull(background), AgentResponse(text = "title"), request(RequestPurpose.Title))

        traffic.recordFailure(key, ProviderError.RateLimited(retryAfterMs = 5_000))
        assertNull("a cooling route defers background work", traffic.admit(key, TrafficPriority.Background, 100))
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            traffic.admit(key, TrafficPriority.Foreground, 100)
        }
        val resumed = requireNotNull(waiting.await())
        assertEquals(5_000L, fake.now)
        traffic.settleCancelled(resumed)
    }

    @Test fun knownTokenLimitPacesTheNextRequestWithoutSlowingHealthyTraffic() = runBlocking {
        val fake = FakeClock()
        val traffic = ProviderTraffic({ fake.now }, { fake.sleep(it) }, { 1.0 })
        val key = TrafficKey("p", ProviderType.OpenAi, "https://example.invalid/v1", "m")
        val headers = Headers.Builder()
            .add("x-ratelimit-limit-tokens", "1000")
            .add("x-ratelimit-limit-requests", "10")
            .build()
        val first = requireNotNull(traffic.admit(key, TrafficPriority.Foreground, 600))
        assertEquals("a healthy first request is not delayed", 0L, fake.now)
        traffic.complete(first, AgentResponse(text = "ok",
            usage = AgentUsage(inputTokens = 600, outputTokens = 100, totalTokens = 700)), request(), headers)
        assertEquals(1000L, traffic.limitTokensPerMinute(key))
        assertEquals(700L, traffic.snapshot(key).tokensInWindow)
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            traffic.admit(key, TrafficPriority.Foreground, 500)
        }
        assertEquals("the next request waits for the learned TPM window", 60_001L, fake.now)
        val second = requireNotNull(waiting.await())
        traffic.settleCancelled(second)
    }

    @Test fun cachedTokensAreCountedOnceInTheProviderWindow() = runBlocking {
        val fake = FakeClock()
        val traffic = ProviderTraffic({ fake.now }, { fake.sleep(it) }, { 1.0 })
        val request = request()
        val openAiKey = TrafficKey("openai", ProviderType.OpenAi, "https://example.invalid/v1", "m")
        val openAi = requireNotNull(traffic.admit(openAiKey, TrafficPriority.Foreground, 1_000))
        traffic.complete(openAi, AgentResponse(text = "ok", usage = AgentUsage(
            inputTokens = 1000, outputTokens = 100, cacheReadTokens = 800, totalTokens = 1100,
        )), request)
        assertEquals("cached tokens are already inside OpenAI input_tokens",
            1100L, traffic.snapshot(openAiKey).tokensInWindow)

        val anthropicKey = TrafficKey("anthropic", ProviderType.Anthropic, "https://example.invalid", "m")
        val anthropic = requireNotNull(traffic.admit(anthropicKey, TrafficPriority.Foreground, 1_000))
        traffic.complete(anthropic, AgentResponse(text = "ok", usage = AgentUsage(
            inputTokens = 100, outputTokens = 50, cacheReadTokens = 800, cacheCreationTokens = 100,
        )), request)
        assertEquals("Anthropic input_tokens excludes cache categories",
            1050L, traffic.snapshot(anthropicKey).tokensInWindow)
    }

    @Test fun streamWaitObserverGetsCountdownTicksAndClear() = runBlocking {
        val fake = FakeClock()
        val traffic = ProviderTraffic({ fake.now }, { fake.sleep(it) }, { 1.0 })
        val key = TrafficKey("p", ProviderType.OpenAi, "https://example.invalid/v1", "m")
        val ticks = mutableListOf<Long>()
        val observer = RateWaitObserver { _, remaining -> ticks += remaining }
        val error = ProviderError.RateLimited(retryAfterMs = 2_500)
        traffic.recordFailure(key, error, delayMs = 2_500)
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            traffic.admit(key, TrafficPriority.Foreground, 10, observer)
        }
        val lease = requireNotNull(waiting.await())
        traffic.settleCancelled(lease)
        assertEquals(listOf(2_500L, 1_500L, 500L, 0L), ticks)
        assertEquals("Rate limited · resuming in 3s", rateWaitText(error, 2_500))
        assertTrue(isRateWaitLabel("Rate limited · resuming in 1s"))
    }
}
