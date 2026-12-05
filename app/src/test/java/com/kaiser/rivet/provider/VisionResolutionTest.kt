package com.kaiser.rivet.provider

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class VisionResolutionTest {
    private val model = "thinkingmachines/inkling-2-small"
    private val nim = ProviderConfig(
        "nim", ProviderType.OpenAiCompatible, "NVIDIA", "https://integrate.api.nvidia.com/v1", model,
    )

    @Test fun nimCatalogWithoutVisionFieldsUsesTheBundledProviderRow() {
        val payload = Json.parseToJsonElement(
            """{"id":"thinkingmachines/inkling-2-small","object":"model","created":0,"owned_by":"thinkingmachines"}""",
        ).jsonObject
        val metadata = VisionCapability.openAiVisionSupport(payload)
        assertNull(metadata)
        assertEquals(VisionSupport.Supported, VisionCapability.assess(nim.selectListedModel(ModelInfo(model, model,
            supportsVision = metadata))))
        assertEquals(1_048_576, KnownModelLimits.bundled.lookup(model, "nvidia")?.contextTokens)
    }

    @Test fun topLevelBooleanAndInputModalitiesCarryBothAnswers() {
        fun parse(raw: String) = VisionCapability.openAiVisionSupport(Json.parseToJsonElement(raw).jsonObject)
        assertEquals(true, parse("""{"supports_vision":true}"""))
        assertEquals(false, parse("""{"supports_vision":false}"""))
        assertEquals(true, parse("""{"modalities":{"input":["text","image"]}}"""))
        assertEquals(false, parse("""{"modalities":{"input":["text"],"output":["image"]}}"""))
        assertNull(parse("""{"supports_vision":"true","modalities":{"input":[]}}"""))
    }

    @Test fun splitVotesAcrossNormalizedIdsDoNotBecomeCanonicalVision() {
        val table = BundledModelLimits.parse(listOf(
            "*\tlab/sketch\t2000\t1000\t1",
            "nvidia\tlab/sketch\t2000\t1000\t1",
            "openrouter\tlab/sketch-2026-01-01\t3000\t1000\t0",
            "*\tlab/unanimous\t2000\t1000\t1",
            "nvidia\tlab/unanimous\t2000\t1000\t1",
            "*\tlab/legacy\t2000\t1000",
        ))
        val gateway = nim.copy(baseUrl = "https://gateway.example/v1", model = "lab/sketch")
        assertEquals(VisionSupport.Unknown, VisionCapability.assess(gateway, gateway.model, table))
        assertEquals(true, table.lookup("lab/sketch", "nvidia")?.supportsVision)
        assertEquals(false, table.lookup("lab/sketch", "openrouter")?.supportsVision)
        assertEquals(true, table.lookup("alias/unanimous", null)?.supportsVision)
        assertNull(table.lookup("lab/legacy", null)?.supportsVision)
        assertEquals(2000, table.lookup("lab/sketch", null)?.contextTokens)
    }

    @Test fun manualImageInputWinsOverMetadataAndTheTableAndSurvivesEditing() {
        val off = nim.withManualVision(false).withManualMaxOutputTokens(4000).withManualMaxOutputTokens(null)
        assertTrue(VisionCapability.assess(off) is VisionSupport.Unsupported)
        val metadata = nim.selectListedModel(ModelInfo(model, model, supportsVision = false))
        val on = metadata.withManualVision(true)
        val stored = Json.decodeFromString<ProviderConfig>(Json.encodeToString(ProviderConfig.serializer(), on))
        assertEquals(VisionSupport.Supported, VisionCapability.assess(stored))
        assertEquals(stored, VisionCapability.learn(stored, model, nim.baseUrl, false, now = 1))
        assertNull(stored.withModelId("other").manualVisionForModel())
        assertEquals(true, stored.withModelId("other").withModelId(model).manualVisionForModel())
        assertTrue(VisionCapability.assess(stored.withManualVision(null)) is VisionSupport.Unsupported)
    }

    @Test fun visionFamilyPatternsAvoidTextAndOutputOnlyVariants() {
        for (id in listOf("team/unlisted-vl", "gpt-4o-mini-2024-07-18", "gpt-4.1-nano",
            "gpt-5.2-pro", "claude-3-5-sonnet", "claude-sonnet-4-6", "gemini-2.5-flash",
            "llama-3.2-11b-vision-instruct", "grok-2-vision", "pixtral-12b-2409")) {
            assertEquals(id, VisionSupport.Supported,
                VisionCapability.assess(nim.copy(model = id), id, KnownModelLimits.empty))
        }
        for (id in listOf("deepseek-chat", "gpt-4-turbo", "gpt-4o-mini-tts", "gpt-5-codex",
            "gemini-embedding-001", "gemini-2.5-flash-preview-tts", "llama-3.2-3b-instruct")) {
            assertEquals(id, VisionSupport.Unknown,
                VisionCapability.assess(nim.copy(model = id), id, KnownModelLimits.empty))
        }
    }

    @Test fun learnedRejectionExpiresAtNinetyDaysAndCannotCrossEndpointsOrModels() {
        val model = "unlisted-vl"
        val config = nim.copy(model = model)
        val observedAt = 10_000L
        val learned = VisionCapability.learn(config, model, config.baseUrl, false, observedAt)
        val expiry = observedAt + TimeUnit.DAYS.toMillis(90)
        assertTrue(VisionCapability.assess(learned, model, KnownModelLimits.empty, expiry - 1) is VisionSupport.Unsupported)
        assertEquals(VisionSupport.Supported, VisionCapability.assess(learned, model, KnownModelLimits.empty, expiry))
        assertEquals(VisionSupport.Unknown, VisionCapability.assess(learned, "other", KnownModelLimits.empty, observedAt))
        val differentEndpoint = learned.copy(baseUrl = "https://other.example/v1")
        assertEquals(VisionSupport.Supported, VisionCapability.assess(differentEndpoint, model, KnownModelLimits.empty, observedAt))
        assertEquals(differentEndpoint, VisionCapability.learn(differentEndpoint, model, config.baseUrl, true, observedAt))
    }
}
