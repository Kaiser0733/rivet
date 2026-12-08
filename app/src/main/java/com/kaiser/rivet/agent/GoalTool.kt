package com.kaiser.rivet.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object GoalTool {
    const val NAME = "update_goal"

    val definition = AgentToolDefinition(
        NAME, "Complete the active goal with evidence, or pause it with a blocker.",
        buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(JsonPrimitive("complete"))
                        add(JsonPrimitive("pause"))
                    })
                })
                put("reason", buildJsonObject {
                    put("type", "string")
                    put("description", "How you verified completion, or the concrete blocker that prevents progress.")
                })
            })
            put("required", buildJsonArray {
                add(JsonPrimitive("action"))
                add(JsonPrimitive("reason"))
            })
        },
    )

    fun prepare(
        call: AgentToolCall,
        update: suspend (GoalState, String) -> Boolean,
    ): PreparedAgentTool {
        val args = runCatching { Json.parseToJsonElement(call.arguments) as? JsonObject }.getOrNull()
        val state = when ((args?.get("action") as? JsonPrimitive)?.content) {
            "complete" -> GoalState.Done
            "pause" -> GoalState.Paused
            else -> null
        }
        val reason = (args?.get("reason") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        if (state == null || reason.isNullOrEmpty()) {
            return PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) {
                AgentToolResult(call.id, call.name, "Use complete with evidence or pause with a blocker.", error = true)
            }
        }
        val title = if (state == GoalState.Done) "Complete goal" else "Pause goal"
        return PreparedAgentTool(call, AgentApprovalRequest(call, title, reason),
            effect = AgentToolEffect.GoalStateChange) {
            if (!update(state, reason)) {
                AgentToolResult(call.id, call.name, "The active goal changed or is unavailable.", error = true)
            } else {
                val summary = if (state == GoalState.Done) "Goal completed" else "Goal paused"
                AgentToolResult(call.id, call.name, "$summary. Report the outcome to the user.", summary = summary)
            }
        }
    }
}
