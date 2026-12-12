package com.kaiser.rivet.ui.chat

import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.Skill
import com.kaiser.rivet.plugin.PackChoice

internal typealias SlashAction = com.kaiser.rivet.agent.BuiltInSlash

internal data class SlashRow(
    val group: String?,
    val name: String,
    val description: String,
    val action: SlashAction? = null,
    val skill: Skill? = null,
    val enabled: Boolean = true,
    val pack: PackChoice? = null,
)

internal fun skillCommandQuery(text: String): String? {
    if (!text.startsWith("/")) return null
    return text.drop(1).takeUnless { it.any(Char::isWhitespace) }
}

internal fun slashRows(installed: List<Skill>, query: String, compactEnabled: Boolean = true,
                       autonomyMode: AutonomyMode = AutonomyMode.Ask,
                       packs: List<PackChoice> = emptyList()): List<SlashRow> = buildList {
    fun row(group: String?, name: String, description: String, action: SlashAction) {
        if (action.token.startsWith(query, ignoreCase = true) ||
            name.startsWith(query, ignoreCase = true)) {
            add(SlashRow(group, name, description, action = action,
                enabled = action != SlashAction.Compact || compactEnabled))
        }
    }
    row(null, "Goal", "Set a goal or change its round cap with /goal --rounds <number>", SlashAction.Goal)
    row(null, "Feedback", "Record feedback about this session", SlashAction.Feedback)
    row("Commands", "Compact", "Compact older conversation history", SlashAction.Compact)
    row("Commands", "YOLO",
        if (autonomyMode == AutonomyMode.Yolo) "On · No approval prompts" else "Run without approval prompts",
        SlashAction.Yolo)
    row("Commands", "Basic YOLO",
        if (autonomyMode == AutonomyMode.BasicYolo) "On · Sensitive actions still ask" else "Ask before sensitive actions",
        SlashAction.BasicYolo)
    row("Commands", "Chess", "Play against a saved API", SlashAction.Chess)
    installed.filter { it.name.startsWith(query, ignoreCase = true) }
        .forEach { skill -> add(SlashRow(group = "Skills", name = skill.name,
            description = skill.description, skill = skill, enabled = skill.userInvocable != false)) }
    packs.filter { it.id.startsWith(query, ignoreCase = true) || it.ref.packId.startsWith(query, ignoreCase = true) }
        .forEach { pick ->
            val kind = if (pick.tool) "Project read" else "Skill"
            add(SlashRow("Plugins", pick.label, "$kind · ${pick.ref.version}", pack = pick))
        }
}
