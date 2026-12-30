package com.kaiser.rivet.provider

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatChoicesJiTTest {
    private val legacy = Json.decodeFromString(ProviderConfig.serializer(), """
        {"id":"p","type":"openai_compatible","name":"One","baseUrl":"https://example.invalid","model":"main",
         "rememberedModels":{"old":{"id":"old","label":"Old choice","inputLimitTokens":24576}}}
    """.trimIndent())
    private val other = ModelInfo("other", "Another", inputLimitTokens = 65536, selectedFromCatalog = true)

    @Test fun legacyDefaultsAndRememberedSelectionsSurviveWithNoCatalog() {
        assertEquals(listOf("main", "old"), legacy.chatChoices().map { it.id })
        assertEquals(listOf("old"), legacy.chatChoices("OLD CHO").map { it.id })
        assertEquals(emptyList<ModelInfo>(), legacy.chatChoices("missing"))
    }

    @Test fun hidingAChoiceDoesNotRebindItsOldChatOrReplaceTheDefault() {
        val current = legacy.withChoice(other, true).withChoice(legacy.rememberedModels.getValue("old"), false)
        val stored = Json.encodeToString(ProviderConfig.serializer(), current)
        val decoded = Json.decodeFromString(ProviderConfig.serializer(), stored)
        assertEquals(listOf("main", "other"), decoded.chatChoices().map { it.id })
        assertEquals(24576, decoded.withChatModel("old")?.modelContextLimit?.inputLimitTokens)
        assertEquals(65536, decoded.withChatModel("other")?.modelContextLimit?.inputLimitTokens)
        assertEquals("main", decoded.model)
        assertEquals(listOf("main"), decoded.withChoice(other, false).chatChoices().map { it.id })
    }

    @Test fun unavailableChoicesAreNotOfferedAndAnEndpointChangeCannotKeepExtras() {
        val selected = legacy.withChoice(other, true)
        val refreshed = selected.refreshRememberedModels(emptyList())
        assertEquals(listOf("main", "old"), refreshed.chatChoices().map { it.id })
        assertNull(refreshed.withChatModel(other.id))
        val reset = selected.withEndpoint(selected.type, "https://different.invalid")
        assertEquals(listOf("main"), reset.chatChoices().map { it.id })
        assertNull(reset.withChatModel("old"))
    }

    @Test fun manuallyConfiguredLegacyLimitsStillApplyToTheOldChat() {
        val old = legacy.copy(manualContextWindowTokens = 40960, manualMaxOutputTokens = 2048)
        val switched = old.rememberDefault().withModelId("actual").rememberDefault()
        val restored = requireNotNull(switched.withChatModel("main"))
        assertEquals(40960, restored.manualContextWindowForModel())
        assertEquals(2048, restored.manualMaxOutputForModel())
        assertNull(switched.manualContextWindowForModel())
    }

    @Test fun changingDefaultKeepsThePreviousBindingAndDoesNotPersistPartialIds() {
        val edit = legacy.rememberDefault().withModelId("a").withModelId("actual").rememberDefault()
        assertEquals(setOf("actual", "main", "old"), edit.chatChoices().map { it.id }.toSet())
        assertEquals("main", edit.withChatModel("main")?.model)
        assertNull(edit.withChatModel("a"))
    }

    @Test fun untickingTheDefaultPromotesTheFirstTickedModelAndKeepsTheLast() {
        val both = legacy.rememberDefault()
        val promoted = both.withChoice(both.chatChoices().first { it.id == "main" }, false)
        assertEquals("old", promoted.model)
        assertEquals(listOf("old"), promoted.chatChoices().map { it.id })
        val last = promoted.withChoice(promoted.chatChoices().single(), false)
        assertEquals("old", last.model)
        assertEquals(listOf("old"), last.chatChoices().map { it.id })
    }
}
