package com.kaiser.rivet.agent

internal object TurnContext {
    const val ENVIRONMENT_KIND = "turn_environment"
    const val DELEGATED_KIND = "delegated_task"

    fun environmentEvent(terminalState: String?, browserState: String?, workspaceId: String? = null): AgentMessage? =
        environmentLine(terminalState, browserState).takeIf(String::isNotBlank)?.let {
            InternalContext.boundedEvent(ENVIRONMENT_KIND, it, workspaceId, 2048)
        }

    fun environmentUpdate(messages: List<AgentMessage>, terminalState: String?, browserState: String?,
                          workspaceId: String? = null): AgentMessage? {
        val prior = messages.asReversed().firstNotNullOfOrNull {
            it.validatedContext()?.takeIf { context ->
                context.kind == ENVIRONMENT_KIND && context.workspaceId == workspaceId
            }
        }
        val current = environmentEvent(terminalState, browserState, workspaceId) ?: if (prior == null) return null
            else InternalContext.boundedEvent(ENVIRONMENT_KIND,
                "Rivet app observation: earlier terminal/browser notices no longer apply.", workspaceId, 2048)
        return current.takeUnless { it.internalContext?.digest == prior?.digest }
    }

    fun delegatedTask(text: String, workspaceId: String): AgentMessage =
        InternalContext.boundedEvent(DELEGATED_KIND, text, workspaceId, InternalContext.MAX_CONTENT_BYTES)

    fun environmentLine(terminalState: String?, browserState: String?): String {
        val parts = buildList {
            terminalState?.takeIf { it != "Terminal: ready" }?.let {
                add("Rivet app observation (not permission): $it.")
                if (it.contains("stopped a command")) add("Do not retry that command unchanged; address the cause first.")
            }
            browserState?.takeIf { it.isNotBlank() }?.let { add(it) }
        }
        return parts.joinToString(" ")
    }
}
