package com.kaiser.rivet.agent

internal enum class BuiltInSlash(val token: String) {
    Goal("goal"), Feedback("feedback"), Compact("compact"), Yolo("yolo"), BasicYolo("basic-yolo"), Chess("chess"),
}

/**
 * Client-side slash command checks. Only the first whitespace-delimited token is a
 * command candidate; slashes later in a message are ordinary text.
 */
internal object SlashCommands {
    fun normalize(input: String): String = input.trim()

    fun builtIn(input: String): BuiltInSlash? {
        val normalized = normalize(input)
        if (!normalized.startsWith('/')) return null
        if (parseGoalCommand(normalized) != null) return BuiltInSlash.Goal
        val command = normalized.drop(1)
        if (command.equals("basic yolo", ignoreCase = true)) return BuiltInSlash.BasicYolo
        return BuiltInSlash.entries.firstOrNull { it != BuiltInSlash.Goal && it.token.equals(command, ignoreCase = true) }
    }
}
