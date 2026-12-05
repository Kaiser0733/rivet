package com.kaiser.rivet.agent

/** App observations that ride with a turn but are not durable session facts. */
internal object TurnContext {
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
