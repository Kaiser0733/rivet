package com.kaiser.rivet.agent

import com.kaiser.rivet.local.LocalPrompt
import com.kaiser.rivet.provider.Endpoints
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.resolvedContextWindowTokens
import com.kaiser.rivet.storage.UserPromptChoice

/** Freeze this after admission. It is not rebuilt as terminal, clock or browser state changes. */
internal data class ComposedPrompt(
    val system: String,
    val tools: List<AgentToolDefinition>,
    val localWirePrepared: Boolean = false,
    val localExactPrompt: Boolean = false,
)

internal enum class PromptProfile { Lean, Guided }

internal object PromptComposition {
    fun profile(config: ProviderConfig): PromptProfile {
        // A display name or the same model ID at a different provider is not this deployment.
        return if (config.type == ProviderType.ChatGptPlan &&
            Endpoints.openAiResponses(config.baseUrl) == "https://api.openai.com/v1/responses" &&
            config.model == "gpt-6.2-astra" && config.reasoning == ReasoningLevel.Max
        ) PromptProfile.Lean else PromptProfile.Guided
    }

    fun build(config: ProviderConfig, workspace: Boolean, tools: List<AgentToolDefinition>,
              choice: UserPromptChoice): ComposedPrompt {
        val local = config.type == ProviderType.Local
        val window = if (local) config.resolvedContextWindowTokens() else 0
        val base = PromptSpine.compose(workspace, profile(config), choice, compactLocal = window in 1..4096)
        val eligible = ToolGuidance.forWire(tools)
        if (!local) return ComposedPrompt(base, eligible)
        val wire = LocalPrompt.wire(base, eligible, window, workspace)
        return ComposedPrompt(wire.system, wire.tools, localWirePrepared = true,
            localExactPrompt = choice.mode == com.kaiser.rivet.storage.UserPromptMode.Custom)
    }

    // The setting permits the current route, not disclosure to another account or endpoint.
    fun sameProvider(parent: ProviderConfig, worker: ProviderConfig): Boolean =
        parent.id == worker.id && parent.type == worker.type &&
            parent.baseUrl.trim().trimEnd('/') == worker.baseUrl.trim().trimEnd('/') &&
            parent.headers == worker.headers
}
