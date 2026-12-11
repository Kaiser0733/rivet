package com.kaiser.rivet.local

import com.kaiser.rivet.agent.AgentToolDefinition

/** The planner and local provider use one assembled request, without text marker inference. */
internal data class LocalWireRequest(
    val system: String,
    val tools: List<AgentToolDefinition>,
)

internal object LocalPrompt {
    const val MARKER = "\n\n## Local tools\n"
    private const val COMPACT_WINDOW = 4096

    fun wire(baseSystem: String, tools: List<AgentToolDefinition>, contextWindow: Int,
             workspace: Boolean): LocalWireRequest {
        val profiled = LocalToolProtocol.profile(tools)
        val compact = contextWindow in 1..COMPACT_WINDOW
        val sentTools = if (compact) profiled.map { it.copy(description = "") } else profiled
        // The shared core is now short enough for 4K. Only the contract becomes compact:
        // replacing the base would erase the user's choice and could silently switch behavior.
        val localFacts = buildString {
            if (workspace && sentTools.isNotEmpty()) append("\nProject paths are relative; empty means root.")
            append("\nPhone tools need a cloud model.")
        }
        val system = baseSystem + localFacts + LocalToolProtocol.systemSuffix(sentTools, compact)
        return LocalWireRequest(system, sentTools)
    }
}
