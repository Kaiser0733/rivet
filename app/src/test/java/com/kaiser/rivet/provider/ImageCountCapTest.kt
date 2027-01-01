package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.VideoAttachment
import com.kaiser.rivet.agent.evenlySpaced
import com.kaiser.rivet.agent.videoSamplingPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageCountCapTest {
    private fun config() = ProviderConfig(
        "p", ProviderType.OpenAiCompatible, "Gateway", "https://example.invalid/v1", "minimaxai/minimax-m3.1-flash",
    )

    @Test fun onlyExplicitImageCountComplaintsQualify() {
        assertTrue(VisionCapability.imageCountRejection(
            ProviderError.ProviderMessage("input rejected by content safety screening", 400), 10))
        assertTrue(VisionCapability.imageCountRejection(
            ProviderError.ProviderMessage("The request has too many images", 400), 20))
        assertTrue(VisionCapability.imageCountRejection(
            ProviderError.ProviderMessage("number of images exceeds the limit", 400), 11))
        assertFalse(VisionCapability.imageCountRejection(
            ProviderError.ProviderMessage("input rejected by content safety screening", 400), 8))
        assertFalse(VisionCapability.imageCountRejection(
            ProviderError.ProviderMessage("invalid image format", 400), 10))
        assertFalse(VisionCapability.imageCountRejection(
            ProviderError.ProviderMessage("too many images", 500), 10))
        assertTrue("explicit count complaints must work below 8",
            VisionCapability.imageCountRejection(
                ProviderError.ProviderMessage("too many images", 400), 6))
    }

    @Test fun aManualImageSettingIsNeverOverriddenByALearnedCap() {
        val off = ProviderConfig(
            "p", ProviderType.OpenAiCompatible, "Gateway", "https://example.invalid/v1", "m",
            modelTokenSettings = mapOf("m" to ModelTokenSettings(supportsVision = false)),
        )
        assertEquals(off, VisionCapability.learnImageCap(off, "m", off.baseUrl, 8))
        assertNull(VisionCapability.learnedImageCap(off, "m"))

        val on = off.copy(modelTokenSettings = mapOf("m" to ModelTokenSettings(supportsVision = true)))
        assertNull(VisionCapability.learnedImageCap(on, "m"))
        assertFalse(VisionCapability.canLearnImageCap(on, "m"))
    }

    @Test fun aLearnedCapIsScopedToTheEndpointAndExpires() {
        val config = config()
        val learned = VisionCapability.learnImageCap(config, config.model, config.baseUrl, 8, now = 1_000)
        assertEquals(8, learned.imageCountLearning[config.model]?.maxImages)
        assertEquals(8, VisionCapability.learnedImageCap(learned, config.model, now = 2_000))
        assertNull(VisionCapability.learnedImageCap(learned, config.model, now = Long.MAX_VALUE))
        val moved = learned.copy(baseUrl = "https://other.invalid/v1")
        assertNull(VisionCapability.learnedImageCap(moved, config.model, now = 2_000))
        assertEquals(learned, VisionCapability.learnImageCap(learned, config.model,
            "https://other.invalid/v1", 4, now = 2_000))
    }

    @Test fun theCapSurvivesStoreSerializationAndEndpointEditsDropIt() {
        val config = config()
        val learned = VisionCapability.learnImageCap(config, config.model, config.baseUrl, 8)
        val encoded = kotlinx.serialization.json.Json { encodeDefaults = true }
            .encodeToString(ProviderConfig.serializer(), learned)
        val decoded = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            .decodeFromString(ProviderConfig.serializer(), encoded)
        assertEquals(8, VisionCapability.learnedImageCap(decoded, config.model))
        assertNull(VisionCapability.learnedImageCap(
            learned.withEndpoint(learned.type, "https://other.invalid/v1"), config.model))
    }

    @Test fun samplingUsesTheLearnedCapAndKeepsFirstAndLastWhenThinning() {
        assertEquals(20, videoSamplingPlan(120_000, 20).size)
        val capped = videoSamplingPlan(120_000, 8)
        assertEquals(8, capped.size)
        assertTrue(capped.zipWithNext().all { (a, b) -> a < b })

        val thinned = evenlySpaced((0 until 20).toList(), 8)
        assertEquals(8, thinned.size)
        assertEquals(0, thinned.first())
        assertEquals(19, thinned.last())
        assertEquals(20, evenlySpaced((0 until 20).toList(), 20).size)
        assertEquals(listOf(0), evenlySpaced((0 until 20).toList(), 1))
    }

    @Test fun preparationEncodesOnlyTheCappedVideoFrames() {
        val frames = (0 until 20).map { "/tmp/video-input/frame-$it.jpg" }
        val message = AgentMessage.user("Watch").copy(
            userImagePath = frames.first(),
            userImagePaths = frames.drop(1),
            videoAttachments = listOf(VideoAttachment("clip.mp4", 20_000, "Attached video", frameCount = 20)),
        )
        val encode = { _: String -> EncodedImage("image/jpeg", "QUJD") }
        val (_, all) = ProviderVisionAttachments.prepare(
            listOf(message), VisionSupport.Supported, encode = encode)
        val (_, capped) = ProviderVisionAttachments.prepare(
            listOf(message), VisionSupport.Supported, videoFrameLimit = 8, encode = encode)
        assertEquals(20, all.size)
        assertEquals(8, capped.size)
    }
}
