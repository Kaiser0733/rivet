package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.agent.ContextBudget
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderEstimateReuseTest {
    private class FakeClock(var now: Long = 0L) {
        suspend fun sleep(ms: Long) {
            now += ms
        }
    }

    private class ObservingList<T>(
        private val delegate: List<T>,
        private val onElementRead: (Thread) -> Unit,
    ) : AbstractList<T>() {
        override val size: Int get() = delegate.size

        override fun get(index: Int): T {
            onElementRead(Thread.currentThread())
            return delegate[index]
        }
    }

    private fun sampleMessages(repeatCount: Int = 1_500): List<AgentMessage> = listOf(
        AgentMessage.user("Analyze this trace: " + "x".repeat(repeatCount)),
        AgentMessage.assistant(
            text = "Checking files.",
            toolCalls = listOf(AgentToolCall("c1", "read_file", """{"path":"Main.kt"}""")),
        ),
        AgentMessage.tools(
            listOf(AgentToolResult("c1", "read_file", """{"content":"${"y".repeat(repeatCount)}"}""")),
        ),
        AgentMessage.user("Explain the root cause."),
    )

    private fun sampleTools(): List<AgentToolDefinition> = listOf(
        AgentToolDefinition(
            name = "read_file",
            description = "Read a file from the project.",
            parameters = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("path", buildJsonObject { put("type", "string") })
                })
            },
        ),
    )

    private fun config(id: String = "p") = ProviderConfig(
        id = id,
        type = ProviderType.OpenAiCompatible,
        name = "Test",
        baseUrl = "https://example.invalid/v1",
        model = "fixture-model",
    )

    @Test fun providerTrafficTrackedComputesRawEstimateOnceOffCallerThreadAndReusesItForCalibration() = runBlocking {
        val fake = FakeClock()
        val traffic = ProviderTraffic({ fake.now }, { fake.sleep(it) }, { 1.0 })
        val cfg = config("reuse-tracked")
        val key = trafficKey(cfg)
        val plain = AgentRequest(cfg.model, sampleMessages(), "System instructions", ReasoningLevel.Default, sampleTools())
        val raw = ContextBudget.estimateRequestTokens(plain).coerceAtLeast(1L)

        val callerReads = AtomicInteger()
        val totalReads = AtomicInteger()
        var readsBeforeComplete = -1

        Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "rivet-test-main") }
            .asCoroutineDispatcher()
            .use { caller ->
                withContext(caller) {
                    val callerThread = Thread.currentThread()
                    val record: (Thread) -> Unit = { thread ->
                        totalReads.incrementAndGet()
                        if (thread === callerThread) callerReads.incrementAndGet()
                    }
                    val trackedRequest = plain.copy(
                        messages = ObservingList(plain.messages, record),
                        tools = ObservingList(plain.tools, record),
                    )
                    traffic.tracked(cfg, trackedRequest) {
                        readsBeforeComplete = totalReads.get()
                        AgentResponse(
                            text = "ok",
                            usage = AgentUsage(
                                inputTokens = raw * 2L,
                                outputTokens = 20L,
                                totalTokens = raw * 2L + 20L,
                            ),
                        )
                    }
                }
            }

        assertTrue("admission should measure the request once", readsBeforeComplete > 0)
        assertEquals("tracked estimation must not run on caller thread", 0, callerReads.get())
        assertEquals(
            "completion calibration must reuse the admission raw estimate without re-traversing the request",
            0,
            totalReads.get() - readsBeforeComplete,
        )
        // Calibration blends 1.0 (weight 3) with reported/raw = 2.0 (weight 1) -> 1.25.
        val expectedCalibrated = (raw * 1.25).toLong().coerceAtLeast(1L)
        assertEquals(expectedCalibrated, traffic.estimateTokens(key, plain))
    }

    @Test fun estimateTokensDoesNotHoldTrafficLockWhileMeasuringRequest() = runBlocking {
        withTimeout(10_000) {
            val fake = FakeClock()
            val traffic = ProviderTraffic({ fake.now }, { fake.sleep(it) }, { 1.0 })
            val keyA = TrafficKey("lane-a", ProviderType.OpenAi, "https://a.invalid/v1", "m")
            val keyB = TrafficKey("lane-b", ProviderType.OpenAi, "https://b.invalid/v1", "m")

            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val blockedOnce = AtomicBoolean(false)
            val blockingRequest = AgentRequest(
                model = "m",
                messages = ObservingList(sampleMessages()) {
                    if (blockedOnce.compareAndSet(false, true)) {
                        entered.countDown()
                        release.await(3, TimeUnit.SECONDS)
                    }
                },
                system = "System",
                reasoning = ReasoningLevel.Default,
                tools = sampleTools(),
            )

            val estimating = async(Dispatchers.IO) {
                traffic.estimateTokens(keyA, blockingRequest)
            }
            try {
                assertTrue("estimator should start reading request", entered.await(3, TimeUnit.SECONDS))
                val otherLaneDone = CountDownLatch(1)
                val probe = async(Dispatchers.IO) {
                    traffic.allowBackground(keyB)
                    traffic.snapshot(keyB)
                    otherLaneDone.countDown()
                }
                assertTrue(
                    "unrelated lane must not block on ProviderTraffic lock during estimateTokens",
                    otherLaneDone.await(300, TimeUnit.MILLISECONDS),
                )
                probe.await()
            } finally {
                release.countDown()
            }
            assertTrue(estimating.await() > 0L)
        }
    }

    @Test fun directCompleteDoesNotHoldTrafficLockWhileMeasuringUncachedRequest() = runBlocking {
        withTimeout(10_000) {
            val fake = FakeClock()
            val traffic = ProviderTraffic({ fake.now }, { fake.sleep(it) }, { 1.0 })
            val keyA = TrafficKey("complete-a", ProviderType.OpenAi, "https://a.invalid/v1", "m")
            val keyB = TrafficKey("complete-b", ProviderType.OpenAi, "https://b.invalid/v1", "m")
            val lease = requireNotNull(traffic.admit(keyA, TrafficPriority.Foreground, 100))

            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val blockedOnce = AtomicBoolean(false)
            val blockingRequest = AgentRequest(
                model = "m",
                messages = ObservingList(sampleMessages()) {
                    if (blockedOnce.compareAndSet(false, true)) {
                        entered.countDown()
                        release.await(3, TimeUnit.SECONDS)
                    }
                },
                system = "System",
                reasoning = ReasoningLevel.Default,
                tools = sampleTools(),
            )

            val completing = async(Dispatchers.IO) {
                traffic.complete(
                    lease,
                    AgentResponse(text = "ok", usage = AgentUsage(inputTokens = 500, outputTokens = 10, totalTokens = 510)),
                    blockingRequest,
                )
            }
            try {
                assertTrue("complete should read uncached request for calibration", entered.await(3, TimeUnit.SECONDS))
                val otherLaneDone = CountDownLatch(1)
                val probe = async(Dispatchers.IO) {
                    traffic.snapshot(keyB)
                    otherLaneDone.countDown()
                }
                assertTrue(
                    "unrelated lane must not block on ProviderTraffic lock during complete",
                    otherLaneDone.await(300, TimeUnit.MILLISECONDS),
                )
                probe.await()
            } finally {
                release.countDown()
            }
            completing.await()
        }
    }

    @Test fun contextBudgetReusesExactRequestEstimateAndRecomputesAfterCompaction() {
        val reads = AtomicInteger()
        val request = AgentRequest(
            model = "fixture-model",
            messages = ObservingList(sampleMessages(repeatCount = 3_000)) { reads.incrementAndGet() },
            system = "System prompt",
            reasoning = ReasoningLevel.Default,
            tools = sampleTools(),
        )

        val first = ContextBudget.estimateRequestTokens(request)
        val readsAfterFirst = reads.get()
        assertTrue(first > 0L)
        assertTrue(readsAfterFirst > 0)

        val second = ContextBudget.estimateRequestTokens(request)
        assertEquals(first, second)
        assertEquals(
            "estimating the exact same AgentRequest twice must not re-serialize its history",
            readsAfterFirst,
            reads.get(),
        )

        // Compaction or any prompt/tool change produces a new request and must recompute.
        val compacted = request.copy(messages = listOf(AgentMessage.user("Compacted summary.")))
        val compactedEstimate = ContextBudget.estimateRequestTokens(compacted)
        assertTrue("compacted request must not reuse pre-compaction estimate: $compactedEstimate vs $first",
            compactedEstimate < first)
        assertEquals(
            ContextBudget.estimateRequestTokens(
                AgentRequest(compacted.model, compacted.messages, compacted.system, compacted.reasoning, compacted.tools),
            ),
            compactedEstimate,
        )

        val largerSystem = request.copy(system = request.system + " " + "z".repeat(3_000))
        assertTrue(ContextBudget.estimateRequestTokens(largerSystem) > first)

        val noTools = request.copy(tools = emptyList())
        assertTrue(ContextBudget.estimateRequestTokens(noTools) < first)
    }

    @Test fun trackedCalibrationUsesCompactedRequestEstimateNotPriorTurnEstimate() = runBlocking {
        val fake = FakeClock()
        val traffic = ProviderTraffic({ fake.now }, { fake.sleep(it) }, { 1.0 })
        val cfg = config("compaction-calibration")
        val key = trafficKey(cfg)

        val largeRequest = AgentRequest(
            cfg.model, sampleMessages(repeatCount = 4_000), "System", ReasoningLevel.Default, sampleTools(),
        )
        val compactedRequest = largeRequest.copy(messages = listOf(AgentMessage.user("Short compacted summary.")))
        val largeRaw = ContextBudget.estimateRequestTokens(largeRequest).coerceAtLeast(1L)
        val compactedRaw = ContextBudget.estimateRequestTokens(compactedRequest).coerceAtLeast(1L)
        assertTrue(compactedRaw * 4L < largeRaw)

        // Turn 1: reported == 2x raw -> calibration becomes (3 * 1.0 + 2.0) / 4 = 1.25.
        traffic.tracked(cfg, largeRequest) {
            AgentResponse(text = "ok", usage = AgentUsage(inputTokens = largeRaw * 2L, outputTokens = 10L, totalTokens = largeRaw * 2L + 10L))
        }
        // Turn 2 after compaction: reported == 1x compactedRaw -> calibration becomes (3 * 1.25 + 1.0) / 4 = 1.1875.
        traffic.tracked(cfg, compactedRequest) {
            AgentResponse(text = "ok", usage = AgentUsage(inputTokens = compactedRaw, outputTokens = 10L, totalTokens = compactedRaw + 10L))
        }

        val expected = (compactedRaw * 1.1875).toLong().coerceAtLeast(1L)
        assertEquals(expected, traffic.estimateTokens(key, compactedRequest))
    }
}
