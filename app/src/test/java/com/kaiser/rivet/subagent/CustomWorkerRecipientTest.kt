package com.kaiser.rivet.subagent

import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderHeader
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.storage.SessionModelSelection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomWorkerRecipientTest {
    @Test fun aDifferentWorkerModelCanUseTheSameAccountButNotAReplacementAccount() = runBlocking {
        val parent = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Sample provider",
            "https://account.example.invalid/v1", "parent-model", reasoning = ReasoningLevel.Max)
        var credentialGeneration = "first-account"
        var liveConfig: ProviderConfig? = parent
        val source = object : ProviderRuntimeSource {
            override suspend fun load() = ProviderRuntimeResult.Failure("Offline fixture")
            override suspend fun attachmentConfig(selection: SessionModelSelection?) = liveConfig
            override fun composerRoutePin(config: ProviderConfig) =
                ComposerRoutePin(config.id, config.model, "$credentialGeneration/${config.reasoning}")
        }
        val guard = CustomWorkerRecipient(parent, source.composerRoutePin(parent).transportFingerprint, source)
        val worker = parent.copy(model = "worker-model", reasoning = ReasoningLevel.Low)
        liveConfig = parent.copy(reasoning = ReasoningLevel.Medium)
        assertTrue("Model or effort alone does not change the recipient", guard.allows(worker))
        assertFalse(guard.allows(worker.copy(baseUrl = "https://other.example.invalid/v1")))
        liveConfig = parent.copy(headers = listOf(ProviderHeader("X-Fixture-Account", "other")))
        assertFalse(guard.allows(worker))
        liveConfig = parent
        credentialGeneration = "replacement-account"
        assertFalse("A new credential in the same slot is a new grant", guard.allows(worker))
        liveConfig = null
        assertFalse(guard.allows(worker))
    }
}
