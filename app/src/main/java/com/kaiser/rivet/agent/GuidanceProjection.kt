package com.kaiser.rivet.agent

/**
 * Historical imports and interrupted saves can contain the same project event twice.
 * Process left to right so appending a change never reorders any already-sent evidence.
 * Never deduplicate user messages or tool output by looking at their text.
 */
internal object GuidanceProjection {
    private data class Revision(val digest: String, val order: Int)

    fun once(input: List<AgentMessage>): List<AgentMessage> {
        val seen = mutableMapOf<String, MutableMap<String, Revision>>()
        var copy: MutableList<AgentMessage>? = null
        input.forEachIndexed { index, message ->
            val kind = message.internalContext?.kind
            val record = if (kind == "project" || kind == "project_snapshot" || kind == MovedProjectHistory.FENCE)
                message.validatedContext() else null
            val workspace = record?.workspaceId
            val keep = when {
                record == null || workspace == null -> true
                record.kind == MovedProjectHistory.FENCE -> { seen.clear(); true }
                record.kind == "project_snapshot" -> {
                    val fresh = record.projectFiles.associateTo(linkedMapOf()) {
                        it.path to Revision(InternalContext.digest(it.content), it.order)
                    }
                    seen.put(workspace, fresh) != fresh
                }
                else -> {
                    val current = seen.getOrPut(workspace) { linkedMapOf() }
                    if (record.removed) {
                        current.remove(record.scope)
                        true // Keep revocations, even if the prior scope was outside this slice.
                    } else {
                        val revision = Revision(record.digest, record.order)
                        current.put(record.scope, revision) != revision
                    }
                }
            }
            if (keep) copy?.add(message)
            else if (copy == null) copy = input.take(index).toMutableList()
        }
        return copy ?: input
    }
}
