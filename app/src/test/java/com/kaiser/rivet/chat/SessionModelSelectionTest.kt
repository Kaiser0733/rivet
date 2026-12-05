package com.kaiser.rivet.chat

import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.refreshRememberedModels
import com.kaiser.rivet.provider.selectChatModel
import com.kaiser.rivet.storage.SessionModelSelection
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionModelSelectionTest {
    @Test fun anotherChatsModelChangeDoesNotEraseAStoredChoice() {
        val a = ModelInfo("a", "Model A", inputLimitTokens = 25_000, selectedFromCatalog = true)
        val b = ModelInfo("b", "Model B", selectedFromCatalog = true)
        val current = ProviderConfig("route", ProviderType.OpenAiCompatible, "Route", "https://example.invalid", "a")
            .selectChatModel(a).selectChatModel(b)
        val saved = SessionModelSelection(current.id, a.id)
        val restored = selectSessionModel(saved, current.id, listOf(current))
        assertEquals("a", restored?.model)
        assertEquals(25_000, restored?.modelContextLimit?.inputLimitTokens)
        assertEquals("b", selectSessionModel(null, current.id, listOf(current))?.model)
        assertEquals("b", selectSessionModel(saved, current.id, listOf(current.refreshRememberedModels(listOf(b))))?.model)
        assertEquals("b", selectSessionModel(saved.copy(providerId = "deleted"), current.id, listOf(current))?.model)
    }
}
