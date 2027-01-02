package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentResponse
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderResetHeaderTest {
    private class FakeClock(var now: Long = 50_000L) {
        suspend fun sleep(ms: Long) {
            now += ms
        }
    }

    private fun request() = AgentRequest(
        model = "m",
        messages = emptyList(),
        system = "",
        reasoning = ReasoningLevel.Default,
        tools = emptyList(),
    )

    private fun key(id: String) = TrafficKey(id, ProviderType.OpenAi, "https://example.invalid/v1", "m")

    @Test fun epochSecondsResetHeaderConvertsToDeltaOnMonotonicClock() = runBlocking {
        val fake = FakeClock(now = 50_000L)
        val traffic = ProviderTraffic({ fake.now }, { fake.sleep(it) }, { 1.0 })
        val epochSeconds = (System.currentTimeMillis() / 1000L) + 15L

        val reqKey = key("epoch-sec-requests")
        val reqLease = requireNotNull(traffic.admit(reqKey, TrafficPriority.Foreground, 10))
        traffic.complete(
            reqLease,
            AgentResponse(text = "ok"),
            request(),
            Headers.Builder()
                .add("x-ratelimit-remaining-requests", "0")
                .add("x-ratelimit-reset-requests", epochSeconds.toString())
                .build(),
        )
        val reqCooldown = traffic.cooldownRemaining(reqKey)
        assertTrue(
            "epoch seconds reset must convert to ~15s delta, not days: $reqCooldown ms",
            reqCooldown in 5_000L..20_000L,
        )
        // Advancing only the monotonic clock clears the cooldown without wall time passing.
        fake.now += reqCooldown + 1L
        assertEquals(0L, traffic.cooldownRemaining(reqKey))

        val tokKey = key("epoch-sec-tokens")
        val tokLease = requireNotNull(traffic.admit(tokKey, TrafficPriority.Foreground, 10))
        traffic.complete(
            tokLease,
            AgentResponse(text = "ok"),
            request(),
            Headers.Builder()
                .add("x-ratelimit-remaining-tokens", "0")
                .add("x-ratelimit-reset-tokens", ((System.currentTimeMillis() / 1000L) + 15L).toString())
                .build(),
        )
        val tokCooldown = traffic.cooldownRemaining(tokKey)
        assertTrue(
            "epoch seconds token reset must convert to ~15s delta, not days: $tokCooldown ms",
            tokCooldown in 5_000L..20_000L,
        )
        val start = fake.now
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            traffic.admit(tokKey, TrafficPriority.Foreground, 10)
        }
        val resumed = requireNotNull(waiting.await())
        val waited = fake.now - start
        assertTrue("foreground admit should wait ~15s, not days: $waited ms", waited in 5_000L..20_000L)
        traffic.settleCancelled(resumed)
    }

    @Test fun epochMillisResetHeaderConvertsToDeltaWithoutOverflow() = runBlocking {
        val fake = FakeClock(now = 50_000L)
        val traffic = ProviderTraffic({ fake.now }, { fake.sleep(it) }, { 1.0 })
        val epochMillis = System.currentTimeMillis() + 15_000L
        val k = key("epoch-ms")
        val lease = requireNotNull(traffic.admit(k, TrafficPriority.Foreground, 10))
        traffic.complete(
            lease,
            AgentResponse(text = "ok"),
            request(),
            Headers.Builder()
                .add("x-ratelimit-remaining-tokens", "0")
                .add("x-ratelimit-reset-tokens", epochMillis.toString())
                .build(),
        )
        val cooldown = traffic.cooldownRemaining(k)
        assertTrue(
            "epoch millis reset must convert to ~15s delta, not decades: $cooldown ms",
            cooldown in 5_000L..20_000L,
        )
    }

    @Test fun anthropicIso8601ResetHeaderSchedulesCooldown() = runBlocking {
        val fake = FakeClock(now = 50_000L)
        val traffic = ProviderTraffic({ fake.now }, { fake.sleep(it) }, { 1.0 })
        val target = Instant.ofEpochMilli(System.currentTimeMillis() + 15_000L)

        val utcKey = key("anthropic-z")
        val utcLease = requireNotNull(traffic.admit(utcKey, TrafficPriority.Foreground, 10))
        traffic.complete(
            utcLease,
            AgentResponse(text = "ok"),
            request(),
            Headers.Builder()
                .add("anthropic-ratelimit-requests-remaining", "0")
                .add("anthropic-ratelimit-requests-reset", target.toString())
                .build(),
        )
        val utcCooldown = traffic.cooldownRemaining(utcKey)
        assertTrue(
            "RFC 3339 Z reset header must schedule ~15s cooldown: $utcCooldown ms",
            utcCooldown in 5_000L..20_000L,
        )

        val offsetKey = key("anthropic-offset")
        val offsetLease = requireNotNull(traffic.admit(offsetKey, TrafficPriority.Foreground, 10))
        val offsetStamp = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(target.atOffset(ZoneOffset.UTC))
        traffic.complete(
            offsetLease,
            AgentResponse(text = "ok"),
            request(),
            Headers.Builder()
                .add("anthropic-ratelimit-input-tokens-remaining", "0")
                .add("anthropic-ratelimit-input-tokens-reset", offsetStamp)
                .build(),
        )
        val offsetCooldown = traffic.cooldownRemaining(offsetKey)
        assertTrue(
            "RFC 3339 offset reset header must schedule ~15s cooldown: $offsetCooldown ms",
            offsetCooldown in 5_000L..20_000L,
        )
    }

    @Test fun pastEpochResetHeaderDoesNotFreezeLane() = runBlocking {
        val fake = FakeClock(now = 50_000L)
        val traffic = ProviderTraffic({ fake.now }, { fake.sleep(it) }, { 1.0 })
        val pastSec = (System.currentTimeMillis() / 1000L) - 30L
        val pastMs = System.currentTimeMillis() - 30_000L

        val secKey = key("past-sec")
        val secLease = requireNotNull(traffic.admit(secKey, TrafficPriority.Foreground, 10))
        traffic.complete(
            secLease,
            AgentResponse(text = "ok"),
            request(),
            Headers.Builder()
                .add("x-ratelimit-remaining-requests", "0")
                .add("x-ratelimit-reset-requests", pastSec.toString())
                .build(),
        )
        assertEquals(0L, traffic.cooldownRemaining(secKey))

        val msKey = key("past-ms")
        val msLease = requireNotNull(traffic.admit(msKey, TrafficPriority.Foreground, 10))
        traffic.complete(
            msLease,
            AgentResponse(text = "ok"),
            request(),
            Headers.Builder()
                .add("x-ratelimit-remaining-tokens", "0")
                .add("x-ratelimit-reset-tokens", pastMs.toString())
                .build(),
        )
        assertEquals(0L, traffic.cooldownRemaining(msKey))
    }

    @Test fun longAndAmbiguousResetHeadersNeverFreezeBeyondRetryCap() = runBlocking {
        val fake = FakeClock(now = 50_000L)
        val traffic = ProviderTraffic({ fake.now }, { fake.sleep(it) }, { 1.0 })

        val longKey = key("long-duration")
        val longLease = requireNotNull(traffic.admit(longKey, TrafficPriority.Foreground, 10))
        traffic.complete(
            longLease,
            AgentResponse(text = "ok"),
            request(),
            Headers.Builder()
                .add("x-ratelimit-remaining-tokens", "0")
                .add("x-ratelimit-reset-tokens", "24h")
                .build(),
        )
        val longCooldown = traffic.cooldownRemaining(longKey)
        assertTrue(
            "reset header must not bypass MAX_RETRY_WAIT_MS: $longCooldown ms",
            longCooldown <= ProviderTraffic.MAX_RETRY_WAIT_MS,
        )

        val ambiguousKey = key("ambiguous-digits")
        val ambiguousLease = requireNotNull(traffic.admit(ambiguousKey, TrafficPriority.Foreground, 10))
        traffic.complete(
            ambiguousLease,
            AgentResponse(text = "ok"),
            request(),
            Headers.Builder()
                .add("x-ratelimit-remaining-requests", "0")
                .add("x-ratelimit-reset-requests", "100000000")
                .build(),
        )
        val ambiguousCooldown = traffic.cooldownRemaining(ambiguousKey)
        assertTrue(
            "ambiguous numeric reset must not freeze lane for hours: $ambiguousCooldown ms",
            ambiguousCooldown <= ProviderTraffic.MAX_RETRY_WAIT_MS,
        )

        val failKey = key("rate-limited-with-epoch-reset")
        val failLease = requireNotNull(traffic.admit(failKey, TrafficPriority.Foreground, 10))
        val epochSoon = (System.currentTimeMillis() / 1000L) + 12L
        traffic.fail(
            failLease,
            ProviderError.RateLimited(retryAfterMs = 5_000L),
            Headers.Builder()
                .add("Retry-After", "5")
                .add("x-ratelimit-remaining-requests", "0")
                .add("x-ratelimit-reset-requests", epochSoon.toString())
                .build(),
        )
        val failCooldown = traffic.cooldownRemaining(failKey)
        assertTrue(
            "429 with epoch reset must not override Retry-After into a multi-day freeze: $failCooldown ms",
            failCooldown in 5_000L..17_000L,
        )
    }

    @Test fun headersRetryAfterMsParsesEpochSecondsEpochMillisCompoundDurationAndPastEpoch() {
        val nowMillis = 1_800_000_000_000L

        val epochSec = Headers.Builder()
            .add("x-ratelimit-reset-tokens", "1800000012")
            .build()
        assertEquals(12_000L, epochSec.retryAfterMs(nowMillis))

        val epochMs = Headers.Builder()
            .add("x-ratelimit-reset-tokens", "1800000012500")
            .build()
        assertEquals(12_500L, epochMs.retryAfterMs(nowMillis))

        val pastEpoch = Headers.Builder()
            .add("x-ratelimit-reset-tokens", "1799999990")
            .build()
        assertNull(pastEpoch.retryAfterMs(nowMillis))

        val compound = Headers.Builder()
            .add("x-ratelimit-reset-tokens", "1m30s")
            .build()
        assertEquals(90_000L, compound.retryAfterMs(nowMillis))

        val relative = Headers.Builder()
            .add("x-ratelimit-reset-tokens", "6s")
            .build()
        assertEquals(6_000L, relative.retryAfterMs(nowMillis))

        val explicitRetryAfter = Headers.Builder()
            .add("Retry-After", "4")
            .add("x-ratelimit-reset-tokens", "1800000012")
            .build()
        assertEquals(4_000L, explicitRetryAfter.retryAfterMs(nowMillis))
    }

    @Test fun relativeDurationsHttpDateAndNonZeroRemainingKeepExistingBehavior() = runBlocking {
        val fake = FakeClock(now = 50_000L)
        val traffic = ProviderTraffic({ fake.now }, { fake.sleep(it) }, { 1.0 })

        suspend fun recordTokensReset(id: String, remaining: String, reset: String): Long {
            val k = key(id)
            val lease = requireNotNull(traffic.admit(k, TrafficPriority.Foreground, 10))
            traffic.complete(
                lease,
                AgentResponse(text = "ok"),
                request(),
                Headers.Builder()
                    .add("x-ratelimit-remaining-tokens", remaining)
                    .add("x-ratelimit-reset-tokens", reset)
                    .build(),
            )
            return traffic.cooldownRemaining(k)
        }

        assertEquals(250L, recordTokensReset("rel-ms", "0", "250ms"))
        assertEquals(12_000L, recordTokensReset("rel-sec", "0", "12"))
        assertEquals(90_000L, recordTokensReset("rel-compound", "0", "1m30s"))
        assertEquals(0L, recordTokensReset("remaining-positive", "5", "60s"))

        val httpDate = DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC)
            .format(Instant.ofEpochMilli(System.currentTimeMillis() + 15_000L))
        val dateCooldown = recordTokensReset("rfc1123", "0", httpDate)
        assertTrue("RFC 1123 date reset should schedule ~15s cooldown: $dateCooldown ms",
            dateCooldown in 5_000L..20_000L)
    }
}
