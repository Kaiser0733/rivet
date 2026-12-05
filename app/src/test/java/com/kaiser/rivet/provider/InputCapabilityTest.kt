package com.kaiser.rivet.provider

import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class InputCapabilityTest {
    private val raw = ProviderConfig("route", ProviderType.OpenAiCompatible, "Route", "https://example.invalid/v1", "sketch")

    @Test fun providerAndManualEvidenceResolveEachTypeIndependently() {
        val metadata = InputCapability.metadata(Json.parseToJsonElement(
            """{"modalities":{"input":["text","image","audio"]},"supports_pdf":true}""",
        ).jsonObject)
        val selected = raw.selectListedModel(ModelInfo("sketch", "Sketch", supportsVision = true, inputModalities = metadata))
        val overridden = selected.withManualInput(InputModality.Audio, false).withManualInput(InputModality.Video, true)
        val inputs = InputCapability.resolve(overridden, table = KnownModelLimits.empty)
        assertEquals(setOf(InputModality.Text, InputModality.Image, InputModality.Video, InputModality.Pdf), inputs.supported)
        assertEquals(true, InputCapability.resolve(overridden.withManualInput(InputModality.Audio, null),
            table = KnownModelLimits.empty)[InputModality.Audio])
        assertFalse(InputCapability.canLearn(overridden, "sketch", InputModality.Audio))
    }

    @Test fun audiobookRejectionDoesNotChangePdfOrImagesAndExpires() {
        val table = BundledModelLimits.parse(listOf(
            "*\tsketch\t16000\t4000\t1\t1\t1\t0\t1",
        ))
        val learned = InputCapability.learn(raw, raw.model, raw.baseUrl, InputModality.Audio, false, now = 1000)
        val resolution = InputCapability.resolve(learned, table = table, now = 1001)
        assertEquals(false, resolution[InputModality.Audio])
        assertEquals(true, resolution[InputModality.Image])
        assertEquals(true, resolution[InputModality.Pdf])
        assertEquals(true, InputCapability.resolve(learned, table = table,
            now = 1000 + TimeUnit.DAYS.toMillis(90))[InputModality.Audio])
    }

    @Test fun splitCatalogVotesOnlySuppressTheDisputedModality() {
        val table = BundledModelLimits.parse(listOf(
            "*\tsketch\t16000\t4000\t1\t1\t\t0\t1",
            "nvidia\tlab/sketch\t16000\t4000\t1\t1\t1\t0\t1",
            "openrouter\tlab/sketch\t16000\t4000\t1\t1\t0\t0\t1",
        ))
        assertNull(table.lookupInput("sketch", null, InputModality.Audio))
        assertEquals(true, table.lookupInput("sketch", null, InputModality.Pdf))
        assertEquals(true, table.lookupInput("lab/sketch", "nvidia", InputModality.Audio))
        assertEquals(false, table.lookupInput("lab/sketch", "openrouter", InputModality.Audio))
    }
}
