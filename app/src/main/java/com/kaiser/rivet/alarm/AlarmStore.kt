package com.kaiser.rivet.alarm

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.storage.CodingSessions
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json

internal interface AlarmScheduler {
    fun schedule(ticket: AlarmTicket, replace: Boolean = false): Boolean
    fun register(ticket: AlarmTicket): AlarmSignal? = if (schedule(ticket)) AlarmSignal.JobOnly else null
    fun cancel(ticket: AlarmTicket, includeJob: Boolean = true)
}

internal class AlarmStore(
    private val sessions: CodingSessions,
    private val scheduler: AlarmScheduler,
) {
    constructor(context: Context, sessions: CodingSessions) : this(sessions, AndroidAlarmScheduler(context))

    companion object {
        private val process = UUID.randomUUID().toString()
        private const val PREFIX = "model-alarm/"
        private const val THROTTLE = "model-alarm-rate"
        internal const val TRIAL = "model-alarm-trial"
        val revision = MutableStateFlow(0L)

        private fun get(db: SQLiteDatabase, key: String): String? =
            db.rawQuery("SELECT value FROM metadata WHERE key=?", arrayOf(key)).use {
                if (it.moveToFirst()) it.getString(0) else null
            }

        private fun put(db: SQLiteDatabase, key: String, value: String) =
            db.execSQL("INSERT OR REPLACE INTO metadata(key,value) VALUES(?,?)", arrayOf(key, value))

        private fun slot(db: SQLiteDatabase, id: String): AlarmSlot? =
            get(db, PREFIX + id)?.let { Json.decodeFromString(AlarmSlot.serializer(), it) }
                ?.takeIf { it.permit.session == id && (it.ticket == null || it.ticket.permit == it.permit) }

        private fun write(db: SQLiteDatabase, value: AlarmSlot) {
            put(db, PREFIX + value.permit.session, Json.encodeToString(AlarmSlot.serializer(), value))
            revision.update { it + 1 }
        }

        internal fun revoke(db: SQLiteDatabase, id: String): AlarmTicket? {
            val prior = runCatching { slot(db, id) }.getOrNull()
            if (db.delete("metadata", "key=?", arrayOf(PREFIX + id)) > 0) revision.update { it + 1 }
            return prior?.ticket
        }

        private fun matches(db: SQLiteDatabase, permit: AlarmPermit): Boolean =
            db.rawQuery("SELECT workspace_id,provider_id,model_id FROM sessions WHERE id=?",
                arrayOf(permit.session)).use {
                it.moveToFirst() && it.getString(0) == permit.workspace &&
                    it.getString(1) == permit.route.providerId && it.getString(2) == permit.route.modelId
            }

        // Called inside the transaction that appends the typed observation, never after inference.
        fun claim(db: SQLiteDatabase, ticket: AlarmTicket, now: Long) {
            val row = checkNotNull(slot(db, ticket.session))
            check(ticket.due <= now && row.pending == ticket && matches(db, ticket.permit))
            check(!db.rawQuery("SELECT 1 FROM composer_inbox WHERE session_id=? LIMIT 1",
                arrayOf(ticket.session)).use { it.moveToFirst() })
            write(db, row.copy(phase = AlarmPhase.Claimed, updated = now, process = process,
                receipt = row.receipt.copy(claimedAt = now, offline = false),
                result = if (ticket.probe) "Running the local check · 0 API calls."
                    else "Started. If interrupted, the request may have been billed. No automatic retry."))
        }
    }

    suspend fun read(session: String) = sessions.readAlarmDatabase { slot(it, session) }

    suspend fun trial() = sessions.withAlarmDatabase { db -> get(db, TRIAL)?.let { slot(db, it) } }

    suspend fun enable(permit: AlarmPermit): Boolean = sessions.withAlarmDatabase { db ->
        if (!matches(db, permit) || slot(db, permit.session)?.live == true) false
        else {
            write(db, AlarmSlot(permit))
            true
        }
    }

    private fun slots(db: SQLiteDatabase): List<AlarmSlot> =
        db.rawQuery("SELECT key FROM metadata WHERE key GLOB 'model-alarm/*'", null).use {
            buildList {
                while (it.moveToNext()) {
                    val id = it.getString(0).removePrefix(PREFIX)
                    runCatching { slot(db, id) }.getOrNull()?.let(::add)
                }
            }
        }

    private fun pending(db: SQLiteDatabase) = slots(db).mapNotNull { it.pending }

    suspend fun pending() = sessions.withAlarmDatabase { pending(it) }

    // A cold offline check should not scan every chat's alarm history. Never use
    // the receiver path for a network wake, even if its token looks plausible.
    suspend fun pendingWake(token: String, jobId: Int, fromTimer: Boolean) =
        sessions.withAlarmDatabase { db ->
            fun matches(t: AlarmTicket) = t.id == token && t.jobId == jobId
            val probe = get(db, TRIAL)?.let { id -> runCatching { slot(db, id) }.getOrNull() }
                ?.pending?.takeIf { it.probe && matches(it) }
            if (probe != null || fromTimer) probe
            else pending(db).singleOrNull { !it.probe && matches(it) }
        }

    suspend fun arm(ticket: AlarmTicket) = arm(ticket, null, fromTurn = false)

    suspend fun armFromTurn(ticket: AlarmTicket, prior: AlarmSlot?) = arm(ticket, prior, fromTurn = true)

    private suspend fun arm(
        ticket: AlarmTicket, prior: AlarmSlot?, fromTurn: Boolean,
    ): String? = sessions.withAlarmDatabase { db ->
        val row = slot(db, ticket.session)
        val permit = ticket.permit
        val canPin = fromTurn && db.rawQuery(
            "SELECT workspace_id FROM sessions WHERE id=? AND provider_id IS NULL AND model_id IS NULL",
            arrayOf(ticket.session),
        ).use { it.moveToFirst() && it.getString(0) == permit.workspace }
        val changed = if (fromTurn) row != prior else row?.permit != permit
        if (changed || !canPin && !matches(db, permit)) return@withAlarmDatabase "This chat or its connection changed."
        if (row?.pending == ticket) return@withAlarmDatabase null
        if (row?.live == true) return@withAlarmDatabase "An alarm is already active."
        val now = System.currentTimeMillis()
        if (ticket.due !in (now + 1)..(now + 30 * DAY)) return@withAlarmDatabase "Choose a future time."
        val active = pending(db)
        if (!ticket.probe && active.count { !it.probe } >= 8 || active.any { it.jobId == ticket.jobId }) {
            return@withAlarmDatabase "Too many pending AI alarms."
        }
        // Survives cancellation and chat deletion.
        val recent = get(db, THROTTLE).orEmpty().split(',').filter {
            it.substringBefore(':').toLongOrNull()?.let { at -> now - at < DAY } == true
        }
        val scope = UUID.nameUUIDFromBytes(ticket.session.toByteArray()).toString()
        if (!ticket.probe && (recent.size >= 16 || recent.count { it.substringAfter(':') == scope } >= 4)) {
            return@withAlarmDatabase "24-hour alarm limit reached (4 per chat, 16 total)."
        }
        val signal = scheduler.register(ticket) ?: return@withAlarmDatabase "Android didn't accept this alarm."
        if (!ticket.probe) put(db, THROTTLE, (recent + "$now:$scope").joinToString(","))
        // Only an accepted alarm pins a default route. A normal chat keeps following the default.
        if (canPin) db.execSQL("UPDATE sessions SET provider_id=?,model_id=? WHERE id=?",
            arrayOf(permit.route.providerId, permit.route.modelId, ticket.session))
        write(db, AlarmSlot(permit, ticket = ticket, phase = AlarmPhase.Pending, updated = now,
            result = "Waiting", receipt = AlarmReceipt(signal)))
        null
    }

    suspend fun cancel(ticket: AlarmTicket): Boolean {
        val cancelled = finish(ticket, AlarmPhase.Cancelled, "Canceled", pendingOnly = true)
        if (cancelled) scheduler.cancel(ticket)
        return cancelled
    }

    suspend fun trace(ticket: AlarmTicket, change: (AlarmReceipt) -> AlarmReceipt) {
        sessions.withAlarmDatabase { db ->
            val row = slot(db, ticket.session) ?: return@withAlarmDatabase
            if (row.ticket == ticket && row.live) write(db, row.copy(receipt = change(row.receipt)))
        }
    }

    suspend fun finish(
        ticket: AlarmTicket, phase: AlarmPhase, result: String, pendingOnly: Boolean = false,
        reply: AgentMessage? = null,
    ): Boolean = sessions.withAlarmDatabase { db ->
        val row = slot(db, ticket.session)
        if (row?.ticket != ticket || !row.live || pendingOnly && row.pending == null) return@withAlarmDatabase false
        val now = System.currentTimeMillis()
        val verify = phase == AlarmPhase.Completed && !ticket.probe
        val missing = verify && (row.phase != AlarmPhase.Claimed || row.receipt.responseAt == null ||
            !replySaved(db, ticket, reply))
        write(db, row.copy(
            phase = if (missing) AlarmPhase.Unknown else phase,
            result = if (missing) "No saved reply confirmed. No automatic retry." else result,
            updated = now,
            receipt = if (verify && !missing) row.receipt.copy(replyAt = now) else row.receipt,
        ))
        true
    }

    private fun replySaved(db: SQLiteDatabase, ticket: AlarmTicket, reply: AgentMessage?): Boolean {
        if (reply == null || reply.role != AgentRole.Assistant || reply.interrupted ||
            reply.text.isBlank() || reply.toolCalls.isNotEmpty()) return false
        return db.rawQuery(
            "SELECT 1 FROM (SELECT payload FROM events JOIN sessions ON sessions.id=events.session_id " +
                "WHERE session_id=? AND sessions.interrupted=0 ORDER BY events.id DESC LIMIT 1) WHERE payload=?",
            arrayOf(ticket.session, Json.encodeToString(AgentMessage.serializer(), reply)),
        ).use { it.moveToFirst() }
    }

    suspend fun running(ticket: AlarmTicket): Boolean = sessions.withAlarmDatabase { db ->
        val row = slot(db, ticket.session)
        row?.phase == AlarmPhase.Claimed && row.ticket == ticket && matches(db, ticket.permit)
    }

    suspend fun reconcile(clockChanged: Boolean = false) {
        sessions.withAlarmDatabase { db ->
            for (row in slots(db)) {
                if (row.phase == AlarmPhase.Claimed && row.process != process) {
                    write(db, row.copy(phase = AlarmPhase.Unknown, updated = System.currentTimeMillis(),
                        result = if (row.ticket?.probe == true) AlarmTrial.INTERRUPTED
                            else "Rivet closed after starting. The request may have been billed. No retry."))
                }
                val ticket = row.pending ?: continue
                if (matches(db, ticket.permit)) scheduler.schedule(ticket, clockChanged)
                else {
                    revoke(db, ticket.session)
                    scheduler.cancel(ticket)
                }
            }
        }
    }
}
