package com.kaiser.rivet.storage

import android.app.Application
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.provider.CacheAccumulator
import com.kaiser.rivet.provider.CacheObservation
import com.kaiser.rivet.provider.CacheOutcome
import com.kaiser.rivet.provider.CacheRoute
import com.kaiser.rivet.provider.EncodedImage
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.VisionSupport
import com.kaiser.rivet.provider.ProviderVisionAttachments
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class CacheAuditWholeAppJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Test fun prefixAuditHashesWireFieldsOnlyAndFlagsReasoningReplayBoundary() {
        val first = AgentMessage.user("Hello").copy(
            composerRoute = ComposerRoutePin("p", "m", "one"),
            composerTurnId = "turn-1",
            interrupted = true,
        )
        val sameWire = AgentMessage.user("Hello").copy(
            composerRoute = ComposerRoutePin("p", "m", "two"),
            composerTurnId = "turn-2",
            interrupted = false,
        )
        val (_, s0) = PrefixAudit.evaluate(null, "p", "m", listOf(first), "sys", emptyList(),
            "https://example.invalid", ReasoningLevel.Default, replayReasoning = true)
        val (r1, s1) = PrefixAudit.evaluate(s0, "p", "m", listOf(sameWire), "sys", emptyList(),
            "https://example.invalid", ReasoningLevel.Default, replayReasoning = true)
        assertFalse("composer-only metadata must not look like a prefix change", r1.changed)
        assertNull(r1.change)
        val (r2, s2) = PrefixAudit.evaluate(s1, "p", "m",
            listOf(sameWire, AgentMessage.assistant("Done")), "sys", emptyList(),
            "https://example.invalid", ReasoningLevel.Default, replayReasoning = true)
        assertFalse(r2.changed)
        assertNull("a stable append is not a prefix change", r2.change)
        val (r3, s3) = PrefixAudit.evaluate(s2, "p", "m",
            listOf(sameWire, AgentMessage.assistant("Done")), "sys", emptyList(),
            "https://example.invalid", ReasoningLevel.Default, replayReasoning = false)
        assertTrue(r3.changed)
        assertTrue(r3.change!!, "reasoning replay" in r3.change!!)
        val (r4, _) = PrefixAudit.evaluate(s3, "p", "m",
            listOf(AgentMessage.user("Changed")), "sys", emptyList(),
            "https://example.invalid", ReasoningLevel.Default, replayReasoning = false)
        assertTrue(r4.changed)
        assertTrue(r4.change!!, "message 0 changed" in r4.change!!)
    }

    @Test fun recordedCacheExcludesHelperRowsAndLastTurnSurvivesMissingSessionProof() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        sessions.recordUsage(id, "main-1", "p", "m",
            AgentUsage(inputTokens = 1_000, outputTokens = 20, cacheReadTokens = 900), emptyList(), "", providerType = ProviderType.OpenAiCompatible)
        sessions.recordUsage(id, "title-1", "p", "m",
            AgentUsage(inputTokens = 5_000, outputTokens = 10, cacheReadTokens = 0), emptyList(), "", providerType = ProviderType.OpenAiCompatible)
        sessions.recordUsage(id, "compaction-1", "p", "m",
            AgentUsage(inputTokens = 4_000, outputTokens = 10, cacheReadTokens = 0), emptyList(), "", providerType = ProviderType.OpenAiCompatible)
        sessions.recordUsage(id, "worker-1", "p", "m",
            AgentUsage(inputTokens = 3_000, outputTokens = 10, cacheReadTokens = 0), emptyList(), "", providerType = ProviderType.OpenAiCompatible)
        assertEquals(ChatCacheReading(90, recordedOnly = true), sessions.cacheReading(id).first())

        val missing = checkNotNull(sessions.beginCacheAttempt(id))
        sessions.finishCacheAttempt(missing, 1, 200, CacheObservation(CacheOutcome.Missing, 1_000))
        val display = sessions.cacheDisplay(id).first()
        assertNull("missing coverage must not claim a verified session ratio", display.session)
        assertEquals("last turn still has a valid provider pair", 90, display.lastTurnPercent)
    }

    @Test fun cacheAccumulatorAcceptsTopLevelCachedTokensLikeSavedUsage() {
        val root = Json.parseToJsonElement(
            """{"usage":{"prompt_tokens":100,"completion_tokens":5,"prompt_cache_hit_tokens":80}}""",
        ).jsonObject
        val accumulator = CacheAccumulator(CacheRoute.OpenAiChat)
        accumulator.accept(root)
        val observation = accumulator.finish(completed = true)
        assertEquals(CacheOutcome.Complete, observation.outcome)
        assertEquals(100L, observation.inputTokens)
        assertEquals(80L, observation.cacheReadTokens)
    }

    @Test fun providerImageCapKeepsEarliestAttachmentsAndStablePrefix() {
        fun rows(count: Int) = (1..count).map { index ->
            AgentMessage.tools(listOf(AgentToolResult(
                callId = "shot-$index", name = "browser_shot",
                content = """{"path":"/tmp/shot-$index.png","vision_attached":true}""",
                imagePath = "/tmp/shot-$index.png", imageMime = "image/jpeg",
            )))
        }
        val encode = { _: String -> EncodedImage("image/jpeg", "QUJD") }
        val initial = rows(10)
        val (prepared, images) = ProviderVisionAttachments.prepare(
            initial, VisionSupport.Supported, videoFrameLimit = 4, encode = encode)
        assertEquals(4, images.size)
        assertTrue("earliest four rows stay attached", (0 until 4).all { prepared[it].toolResults.single().imagePath != null })
        assertTrue("later rows are projected text-only",
            (4 until 10).all { index ->
                val result = prepared[index].toolResults.single()
                result.imagePath == null && result.content.contains("\"vision_attached\":false")
            })
        val (preparedAgain, imagesAgain) = ProviderVisionAttachments.prepare(
            initial, VisionSupport.Supported, videoFrameLimit = 4, encode = encode)
        assertEquals(images.keys, imagesAgain.keys)
        assertEquals(prepared, preparedAgain)
        val (later, laterImages) = ProviderVisionAttachments.prepare(
            rows(11), VisionSupport.Supported, videoFrameLimit = 4, encode = encode)
        assertEquals(images.keys, laterImages.keys)
        assertEquals("appending a new screenshot must not rewrite earlier rows", prepared, later.take(10))
    }
}
