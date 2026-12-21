package com.kaiser.rivet.alarm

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
    private val onArmed: suspend () -> Unit = {},
    private val wake: AlarmTicket? = null,
    private val current: suspend () -> Boolean,
) {
    companion object {
        const val NAME = "set_alarm"
        private const val LIST = "list_alarms"
        private const val CANCEL = "cancel_alarm"

        fun handles(name: String) = name == NAME || name == LIST || name == CANCEL

        private fun definition(name: String, text: String, vararg fields: String) =
            AgentToolDefinition(name, text, buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    for (key in fields) put(key, buildJsonObject { put("type", "string") })
                })
                if (fields.isNotEmpty()) put("required", buildJsonArray { fields.forEach { add(JsonPrimitive(it)) } })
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
        val saved = alarms.read(permit.session)
        val bound = saved?.permit?.takeIf { it.copy(generation = permit.generation) == permit } ?: permit
        if (saved?.live == true && saved.permit != bound) return immediate("This alarm belongs to a different scope.")
        if (action == "list" && fields.isEmpty()) {
            return PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly, validateTarget = current) {
                val row = alarms.read(permit.session)?.takeIf { it.permit == bound }
                val pending = row?.pending ?: row?.successor
                val ticket = pending ?: row?.ticket
                if (ticket == null) reply("No pending alarm.", false)
                else {
                    val label = if (pending != null) "Pending: ${ticket.id}" else "Last: ${row?.phase}"
                    val detail = when {
                        row?.pending != null -> row.receipt.describe(ticket.due)
                        row?.successor != null -> row.successorReceipt.describe(ticket.due)
                        else -> row?.receipt?.describe(ticket.due).orEmpty()
                    }
                    val state = when {
                        row?.pending != null -> row.result
                        row?.successor != null -> "Waiting"
                        else -> row?.result.orEmpty()
                    }
                    reply("$label · ${ticket.timeLabel} · $state$detail", false)
                }
            }
        }
        val cancel = action == "cancel"
        val ticket = if (cancel && fields == setOf("id")) {
            (saved?.pending ?: saved?.successor)?.takeIf { arg("id") == it.id }
                ?: return immediate("No matching pending alarm.")
        } else {
            val time = arg("time")
            val note = arg("message")
            if (action != "set" || args.keys.any { it !in setOf("action", "time", "message") } ||
                time == null || note.isNullOrBlank() || note.toByteArray().size > 512 ||
                !Charsets.UTF_8.newEncoder().canEncode(note) || note.any { it.isISOControl() && it != '\n' } ||
                SecretRedactor.redact(note, secrets) != note) {
                return immediate("Use a time and a plain message of 1–512 bytes without credentials.")
            }
            if (wake == null && saved?.live == true) return immediate("This chat already has an alarm. List it or cancel it first.")
            if (wake != null && saved?.successor != null) return immediate("This wake already saved its next alarm.")
            val zone = ZoneId.systemDefault()
            val due = AlarmTime.parse(time, System.currentTimeMillis(), zone)
                ?: return immediate("Use 1 minute to 30 days ahead. For ambiguous times give a date and UTC offset.")
            AlarmTicket(bound, due, zone.id, note, access, goal, round)
        }
        return PreparedAgentTool(call, null, effect = AgentToolEffect.AlarmChange, validateTarget = current) {
            requireCurrentAction()
            markActionDispatched()
            if (cancel) {
                if (alarms.cancel(ticket)) reply("AI alarm canceled.", false)
                else reply("That alarm already started or changed.")
            } else {
                val reason = if (wake == null) alarms.armFromTurn(ticket, saved) else alarms.stageSuccessor(wake, ticket)
                if (reason != null) reply(reason)
                else {
                    if (wake != null) {
                        onArmed()
                        return@PreparedAgentTool AgentToolResult(call.id, call.name,
                            "Next alarm ${ticket.id} saved for ${ticket.timeLabel}. It will fire at its scheduled time even if this wake is interrupted.",
                            summary = "Next alarm saved")
                    }
                    onArmed()
                    val delivery = alarms.read(permit.session)?.takeIf { it.ticket == ticket }?.receipt?.signal
                    AgentToolResult(call.id, call.name,
                        "Alarm ${ticket.id} saved for ${ticket.timeLabel}. ${alarmTimingAdvice(delivery)} Finish this turn to wait.",
                        summary = "Alarm saved")
                }
            }
        }
    }
}
