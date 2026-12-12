package com.kaiser.rivet.alarm

import com.kaiser.rivet.agent.AgentApprovalRequest
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.AgentToolEffect
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.PreparedAgentTool
import com.kaiser.rivet.agent.SecretRedactor
import com.kaiser.rivet.agent.markActionDispatched
import com.kaiser.rivet.agent.requireCurrentAction
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class AlarmTool(
    private val permit: AlarmPermit,
    private val access: String,
    private val goal: String?,
    private val round: Int?,
    private val alarms: AlarmStore,
    private val secrets: List<String>,
    private val current: suspend () -> Boolean,
) {
    companion object {
        const val NAME = "set_alarm"
        private const val LIST = "list_alarms"
        private const val CANCEL = "cancel_alarm"

        private fun definition(name: String, text: String, vararg fields: String) =
            AgentToolDefinition(name, text, buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    for (key in fields) put(key, buildJsonObject { put("type", "string") })
                })
                put("required", buildJsonArray { fields.forEach { add(JsonPrimitive(it)) } })
                put("additionalProperties", false)
            })

        val definitions = listOf(
            definition(NAME, "Resume this chat once. Time: 10hr, 6:22pm local or ISO offset, 1 min–30 days. " +
                "Own note ≤512 bytes. Android may run an hour or more late.", "time", "message"),
            definition(LIST, "Show this chat's pending alarm."),
            definition(CANCEL, "Cancel this chat's pending alarm by id.", "id"),
        )
    }

    suspend fun prepare(call: AgentToolCall): PreparedAgentTool {
        fun reply(text: String, failure: Boolean = true) =
            AgentToolResult(call.id, call.name, text, error = failure,
                summary = if (failure) "AI alarm not changed" else "AI alarm")
        fun immediate(text: String, failure: Boolean = true) =
            PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) { reply(text, failure) }
        val args = runCatching { Json.parseToJsonElement(call.arguments) as? JsonObject }.getOrNull()
            ?: return immediate("Invalid alarm arguments.")
        fun arg(key: String) = (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val action = when (call.name) {
            LIST -> "list"
            CANCEL -> "cancel"
            NAME -> if ("action" in args) arg("action") else "set"
            else -> return immediate("Unknown alarm tool.")
        }
        val fields = if (call.name == NAME) args.keys - "action" else args.keys
        val saved = alarms.read(permit.session)?.takeIf { it.permit == permit }
            ?: return immediate("AI alarms are off for this chat or connection.")
        if (action == "list" && fields.isEmpty()) {
            return PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly, validateTarget = current) {
                val row = alarms.read(permit.session)?.takeIf { it.permit == permit }
                if (row == null) reply("AI alarms are off for this chat or connection.")
                else reply(row.pending?.let {
                    "Pending: ${it.id} · ${it.timeLabel} · ${JsonPrimitive(it.message)}"
                } ?: "No pending alarm.", false)
            }
        }
        val cancel = action == "cancel"
        val ticket = if (cancel && fields == setOf("id")) {
            saved.pending?.takeIf { arg("id") == it.id } ?: return immediate("No matching pending alarm.")
        } else {
            val time = arg("time")
            val note = arg("message")
            if (action != "set" || args.keys.any { it !in setOf("action", "time", "message") } ||
                time == null || note.isNullOrBlank() || note.toByteArray().size > 512 ||
                !Charsets.UTF_8.newEncoder().canEncode(note) || note.any { it.isISOControl() && it != '\n' } ||
                SecretRedactor.redact(note, secrets) != note) {
                return immediate("Use a time and a plain message of 1–512 bytes without credentials.")
            }
            if (saved.live) return immediate("This chat already has an alarm. List it or cancel it first.")
            val zone = ZoneId.systemDefault()
            val due = AlarmTime.parse(time, System.currentTimeMillis(), zone)
                ?: return immediate("Use 1 minute to 30 days ahead. For ambiguous times give a date and UTC offset.")
            AlarmTicket(permit, due, zone.id, note, access, goal, round)
        }
        val title = if (cancel) "Cancel AI alarm?" else "Let this model resume on its own?"
        val policy = if (cancel) "" else "\nUp to $MAX_WAKE_REQUESTS model calls, including on mobile data. " +
            "May run an hour or more late. Uses plan allowance or API credit. Approval settings still apply."
        val review = AgentApprovalRequest(call, title, "${ticket.timeLabel}\n${ticket.message}$policy")
        return PreparedAgentTool(call, review, effect = AgentToolEffect.AlarmChange, validateTarget = current) {
            requireCurrentAction()
            markActionDispatched()
            if (cancel) {
                if (alarms.cancel(ticket)) reply("AI alarm canceled.", false)
                else reply("That alarm already started or changed.")
            } else {
                val reason = alarms.arm(ticket)
                if (reason != null) reply(reason)
                else AgentToolResult(call.id, call.name,
                    "AI alarm ${ticket.id} saved for ${ticket.timeLabel}. Inexact; may run an hour or more late. Finish this turn to wait.",
                    summary = "AI alarm · ${ticket.timeLabel}")
            }
        }
    }
}
