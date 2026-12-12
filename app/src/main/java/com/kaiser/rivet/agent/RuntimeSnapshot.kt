package com.kaiser.rivet.agent

/** The session facts that change between turns, delivered as a superseding user-role snapshot. */
internal object RuntimeSnapshot {
    const val KIND = "runtime_snapshot"
    const val INTRO = "The following describes your current session:"
    const val REPLACES = "This replaces earlier versions of this context, including anything kept in summaries."

    data class Facts(
        val project: String?,
        val grants: List<String>,
        val autonomy: AutonomyMode,
        val subagents: Boolean,
        val explicitGrantsOnly: Boolean = false,
    )

    fun render(facts: Facts, replacement: Boolean): String =
        (if (replacement) REPLACES else INTRO) + "\n" + body(facts)

    private fun body(facts: Facts): String = buildString {
        append("Current project: ")
        append(facts.project?.let { "\"$it\"" } ?: "none")
        append(".\n")
        if (facts.explicitGrantsOnly && facts.grants.isNotEmpty()) {
            append("External: list grants")
        } else {
            append("Granted folders: ")
            append(if (facts.grants.isEmpty()) "none" else facts.grants.joinToString(", "))
        }
        append(".\n")
        append(approval(facts.autonomy)).append('\n')
        append(filePolicy(facts.project != null)).append('\n')
        append(if (facts.subagents) "Subagents are available in this chat."
        else "No subagents in this chat.")
    }

    fun updates(messages: List<AgentMessage>, workspace: String?, facts: Facts): List<AgentMessage> {
        val previous = messages.asReversed().firstNotNullOfOrNull { message ->
            message.validatedContext()?.takeIf { it.kind == KIND }
        }
        val current = body(facts)
        if (previous != null && previous.workspaceId == workspace &&
            previous.content.substringAfter('\n') == current) return emptyList()
        val text = render(facts, replacement = previous != null)
        return listOf(InternalContext(kind = KIND, workspaceId = workspace, content = text,
            digest = InternalContext.digest(text)).event())
    }

    private fun approval(mode: AutonomyMode): String = when (mode) {
        AutonomyMode.Ask -> "Approval prompts are on — Rivet will ask before sensitive actions."
        AutonomyMode.BasicYolo ->
            "Basic YOLO is on — routine actions run without asking; sensitive actions still ask."
        AutonomyMode.Yolo ->
            "Full YOLO is on — no approval prompts; act, and Undo covers mistakes."
    }

    private fun filePolicy(bound: Boolean): String = if (bound) {
        "Files: edit the bound project in place; granted folders are outside the project and outside Undo; " +
            "HOME and TMPDIR are outside the workspace and outside Undo."
    } else {
        "Files: no project is bound; only granted folders and phone tools are available, and they are outside Undo."
    }
}
