package com.kaiser.rivet.agent

import com.kaiser.rivet.runtime.RuntimeCommandResult
import kotlinx.serialization.json.JsonPrimitive

/** Never promote a shell's text, a previous turn or a blanket network diagnosis to device state. */
internal object RuntimeDiagnostics {
    const val SSL_LOADER = "stderr_reports_python_ssl_loader_failure"
    const val BATTERY = "battery_low_not_started"

    fun command(result: RuntimeCommandResult): String? = when {
        result.error == "battery_low" && result.sync == "not_started" -> BATTERY
        result.exitCode == null || result.exitCode == 0 || result.timedOut ||
            result.processId != null || result.sync == "not_started" -> null
        // Inspect the bounded stderr before presentation slicing. Only emit our own fixed label.
        result.stderr.lineSequence().any { line ->
            line.contains("RuntimeError: Sandbox Python could not load _ssl:") ||
                (line.contains("libpyext__ssl.so") && line.contains("dlopen failed", ignoreCase = true) &&
                    (line.contains("ImportError:") || line.contains("OSError:")))
        } -> SSL_LOADER
        else -> null
    }

    fun observations(messages: List<AgentMessage>, workspace: String?): String {
        if (workspace == null) return ""
        val start = messages.indexOfLast {
            it.role == AgentRole.User && it.internalContext == null && it.provenance == null
        }
        val human = messages.getOrNull(start) ?: return ""
        if (!human.isHumanUserTurn || human.composerWorkspaceId != workspace ||
            human.composerProjectScope == ComposerProjectScope.ChatOnly) return ""
        var ssl = false
        var blocked = false
        for (i in messages.lastIndex downTo start + 1) {
            val row = messages[i]
            if (row.role != AgentRole.Assistant || row.toolCalls.none { it.name == "run_command" || it.name == "spawn_process" }) continue
            for (result in messages.receiptsForCallsAt(i).values) {
                if (!result.error || (result.name != "run_command" && result.name != "spawn_process")) continue
                val fields = AgentToolError.details(result) ?: continue
                if (fields["error"] == JsonPrimitive("battery_low")) blocked = true
                if (result.name == "run_command" && fields["runtime_observation"] == JsonPrimitive(SSL_LOADER)) ssl = true
            }
            if (ssl && blocked) break
        }
        if (!ssl && !blocked) return ""
        return buildString {
            append("Earlier this turn only:")
            if (blocked) append(" low battery blocked launch;")
            if (ssl) append(" stderr reported Python _ssl load failure;")
            append(" recheck before assuming current.")
        }
    }
}
