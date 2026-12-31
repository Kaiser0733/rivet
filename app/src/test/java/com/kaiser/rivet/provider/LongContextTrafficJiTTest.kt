package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.agent.ReasoningLevel
import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LongContextTrafficJiTTest {
    private class FakeClock {
        var now = 0L
        suspend fun sleep(ms: Long) { now += ms }
    }

    private data class Post(val at: Long, val tokens: Long, val accepted: Boolean)

    private class ProviderWindow(private val tpm: Long, private val rpm: Int, private val clock: () -> Long) {
        private data class Accepted(val at: Long, val tokens: Long)
        private val accepted = ArrayDeque<Accepted>()

        private fun prune(now: Long) {
            while (accepted.isNotEmpty() && accepted.first().at + 60_000L <= now) accepted.removeFirst()
        }

        fun rejectionWait(now: Long, tokens: Long): Long? {
            prune(now)
            val tooManyTokens = accepted.sumOf { it.tokens } + tokens > tpm
            val tooManyRequests = accepted.size + 1 > rpm
            if (!tooManyTokens && !tooManyRequests) return null
            if (accepted.isEmpty()) return null
            if (!tooManyTokens && tooManyRequests) return accepted.first().at + 60_000L - now
            val first = accepted.first()
            return (first.at + 60_000L - now).coerceAtLeast(1L)
        }

        fun accept(now: Long, tokens: Long) {
            prune(now)
            accepted.addLast(Accepted(now, tokens))
        }
    }

    private fun request() = AgentRequest("m", emptyList(), "", ReasoningLevel.Default, emptyList())
    private fun headers() = Headers.Builder()
        .add("x-ratelimit-limit-tokens", "1000000")
        .add("x-ratelimit-limit-requests", "20")
        .build()

    private fun peak(posts: List<Post>): Pair<Int, Long> {
        val sorted = posts.sortedBy { it.at }
        var maxRequests = 0
        var maxTokens = 0L
        for (start in sorted) {
            val window = sorted.filter { it.at >= start.at && it.at < start.at + 60_000L }
            maxRequests = maxOf(maxRequests, window.size)
            maxTokens = maxOf(maxTokens, window.sumOf { it.tokens })
        }
        return maxRequests to maxTokens
    }

    @Test fun longContextTurnUnderAThrottledProviderSendsFewerPostsAndAutoResumes() = runBlocking {
        val tokensPerRequest = 441_000L
        val headers = headers()
        val fake = FakeClock()
        val provider = ProviderWindow(tpm = 1_000_000L, rpm = 20, clock = { fake.now })
        val traffic = ProviderTraffic({ fake.now }, { fake.sleep(it) }, { 1.0 })
        val key = TrafficKey("known", ProviderType.OpenAi, "https://example.invalid/v1", "m")
        val posts = mutableListOf<Post>()
        var completedBatches = 0
        repeat(4) {
            while (true) {
                val lease = requireNotNull(traffic.admit(key, TrafficPriority.Foreground, tokensPerRequest))
                val rejectedWait = provider.rejectionWait(fake.now, tokensPerRequest)
                if (rejectedWait != null) {
                    val error = ProviderError.RateLimited(
                        retryAfterMs = rejectedWait,
                        limitRequestsPerMinute = 20,
                        limitTokensPerMinute = 1_000_000L,
                    )
                    posts += Post(fake.now, tokensPerRequest, false)
                    traffic.fail(lease, error)
                    continue
                }
                provider.accept(fake.now, tokensPerRequest)
                posts += Post(fake.now, tokensPerRequest, true)
                traffic.complete(lease, AgentResponse(text = "done", usage = AgentUsage(
                    inputTokens = tokensPerRequest, outputTokens = 0, totalTokens = tokensPerRequest,
                )), request(), headers)
                completedBatches++
                break
            }
        }
        assertEquals(4, completedBatches)
        assertEquals("no rejected retries after the first success teaches the limit",
            listOf(true, true, true, true), posts.map { it.accepted })
        val (requestsPerMinute, tokensPerMinute) = peak(posts)
        assertTrue("peak requests/min must stay disciplined: $requestsPerMinute", requestsPerMinute <= 2)
        assertTrue("peak tokens/min must stay under the learned limit: $tokensPerMinute", tokensPerMinute <= 1_000_000L)
        assertEquals(60_001L, fake.now)
    }

    // Mirrors the previous policy so the report's before number is reproducible in a test:
    // no shared TPM pacing, Retry-After > 10 s dropped, exponential waits, then the turn fails.
    private fun legacyPosts(clock: FakeClock, provider: ProviderWindow, tokensPerRequest: Long): List<Post> {
        val posts = mutableListOf<Post>()
        repeat(4) {
            var attempt = 0
            while (true) {
                val rejected = provider.rejectionWait(clock.now, tokensPerRequest)
                posts += Post(clock.now, tokensPerRequest, rejected == null)
                if (rejected == null) {
                    provider.accept(clock.now, tokensPerRequest)
                    return@repeat
                }
                if (attempt >= 5) return posts
                // The old loop capped at 5 retries, ignored Retry-After above 10 s, and failed the turn.
                clock.now += (500L shl attempt).coerceAtMost(10_000L)
                attempt++
            }
        }
        return posts
    }

    @Test fun legacyRetryStormAndPacedPolicyMeasurements() = runBlocking {
        val tokens = 441_000L
        val fake = FakeClock()
        val provider = ProviderWindow(1_000_000L, 20) { fake.now }
        val legacy = legacyPosts(fake, provider, tokens)
        val (legacyRpm, legacyTpm) = peak(legacy)
        assertEquals("legacy policy repeats rejected attempts", 8, legacy.size)
        assertEquals("legacy peak requests/min", 8, legacyRpm)
        assertEquals("legacy peak tokens/min", 3_528_000L, legacyTpm)
        assertTrue(legacy.any { !it.accepted })
    }

    @Test fun healthyLongContextTrafficAddsNoWait() = runBlocking {
        val fake = FakeClock()
        val traffic = ProviderTraffic({ fake.now }, { fake.sleep(it) }, { 1.0 })
        val key = TrafficKey("healthy", ProviderType.OpenAi, "https://example.invalid/v1", "m")
        repeat(4) {
            val lease = requireNotNull(traffic.admit(key, TrafficPriority.Foreground, 441_000))
            traffic.complete(lease, AgentResponse(text = "ok", usage = AgentUsage(
                inputTokens = 441_000, outputTokens = 0, totalTokens = 441_000,
            )), request())
        }
        assertEquals("healthy requests must never wait for a limiter", 0L, fake.now)
        assertEquals(4, traffic.snapshot(key).requestsInWindow)
    }
}
