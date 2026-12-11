package com.kaiser.rivet.subagent

import com.kaiser.rivet.agent.PromptComposition
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.storage.SessionModelSelection

/** The model slot may change, but a custom prompt may not move to a different recipient. */
internal class CustomWorkerRecipient(
    private val parent: ProviderConfig,
    private val admittedRecipient: String,
    private val providers: ProviderRuntimeSource,
) {
    suspend fun allows(candidate: ProviderConfig): Boolean {
        if (!PromptComposition.sameProvider(parent, candidate)) return false
        val live = providers.attachmentConfig(SessionModelSelection(parent.id, parent.model)) ?: return false
        if (!PromptComposition.sameProvider(parent, live)) return false
        // The admitted digest includes the parent's effort. A same-account worker need
        // not copy the parent's effort or model, but the underlying account must still match.
        val route = live.copy(model = parent.model, reasoning = parent.reasoning)
        return providers.composerRoutePin(route)?.transportFingerprint == admittedRecipient
    }
}
