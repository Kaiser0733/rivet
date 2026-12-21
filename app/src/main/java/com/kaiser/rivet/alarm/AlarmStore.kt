package com.kaiser.rivet.alarm

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.validatedContext
import com.kaiser.rivet.storage.CodingSessions
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json

internal interface AlarmScheduler {
    fun schedule(ticket: AlarmTicket, replace: Boolean = false): Boolean
    fun register(ticket: AlarmTicket): AlarmSignal? = if (schedule(ticket)) AlarmSignal.JobOnly else null
    fun refreshSignal(ticket: AlarmTicket, replace: Boolean, restoreDueSignal: Boolean): AlarmSignal? {
        schedule(ticket, replace)
        return null
    }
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

        internal fun revoke(db: SQLiteDatabase, id: String, keepUnfinished: Boolean = false): AlarmTicket? {
            val prior = runCatching { slot(db, id) }.getOrNull()
            if (keepUnfinished && prior?.phase == AlarmPhase.Unknown) return null
            if (db.delete("metadata", "key=?", arrayOf(PREFIX + id)) > 0) revision.update { it + 1 }
            return prior?.ticket
        }

        private fun matches(db: SQLiteDatabase, permit: AlarmPermit): Boolean =
            db.rawQuery("SELECT workspace_id,provider_id,model_id FROM sessions WHERE id=?",
                arrayOf(permit.session)).use {
                it.moveToFirst() && it.getString(0) == permit.workspace &&
                    it.getString(1) == permit.route.providerId && it.getString(2) == permit.route.modelId
            }

        private fun processClosedResult(ticket: AlarmTicket?, calls: Int): String = when {
            ticket?.probe == true -> AlarmTrial.INTERRUPTED
            calls == 0 -> "Rivet closed with no recorded provider request for this alarm."
            else -> "Rivet closed before saving the alarm reply. The provider may have billed it."
        }

        // Called inside the transaction that appends the typed observation, never after inference.
        fun claim(db: SQLiteDatabase, ticket: AlarmTicket, now: Long, eventId: Long) {
            val row = checkNotNull(slot(db, ticket.session))
            check(ticket.due <= now && matches(db, ticket.permit))
            check(!db.rawQuery("SELECT 1 FROM composer_inbox WHERE session_id=? LIMIT 1",
                arrayOf(ticket.session)).use { it.moveToFirst() })
            val result = when {
                ticket.probe -> "Running the local check · 0 API calls."
                ticket.retryAttempt > 0 -> "Retry started. If interrupted, the request may have been billed. Check progress first."
                else -> "Started. If interrupted, the request may have been billed. No automatic retry."
            }
            if (row.pending == ticket) {
                write(db, row.copy(phase = AlarmPhase.Claimed, updated = now, process = process,
                    receipt = row.receipt.copy(claimedAt = now, offline = false, claimEventId = eventId),
                    result = result))
                return
            }
            if (row.retry == ticket) {
                check(row.phase == AlarmPhase.Unknown)
                val previous = row.ticket?.let { old ->
                    AlarmRecovery(ticket = old, phase = checkNotNull(row.phase), updated = row.updated,
                        result = row.result, process = row.process, receipt = row.receipt,
                        openSettings = row.openSettings)
                }
                write(db, AlarmSlot(row.permit, ticket = ticket, phase = AlarmPhase.Claimed, updated = now,
                    process = process, result = result,
                    receipt = row.retryReceipt.copy(claimedAt = now, offline = false, claimEventId = eventId),
                    successor = row.successor, successorReceipt = row.successorReceipt,
                    recoveries = row.recoveries + listOfNotNull(previous),
                    retryCount = row.retryCount))
                return
            }
            // A successor fires while its earlier wake may still be unresolved. Move the
            // earlier wake into recoveries rather than overwriting its recovery record.
            check(row.successor == ticket)
            check(!(row.phase == AlarmPhase.Claimed && row.process == process))
            val prior = if (row.phase == AlarmPhase.Unknown || row.phase == AlarmPhase.Claimed) {
                val old = if (row.phase == AlarmPhase.Claimed) row.copy(
                    phase = AlarmPhase.Unknown,
                    receipt = if (row.ticket?.probe == true) row.receipt else row.receipt.copy(stop = "process-closed"),
                    result = processClosedResult(row.ticket, row.receipt.calls),
                ) else row
                old.recoveries + AlarmRecovery(
                    ticket = checkNotNull(old.ticket), phase = checkNotNull(old.phase),
                    updated = old.updated, result = old.result, process = old.process,
                    receipt = old.receipt, openSettings = old.openSettings,
                )
            } else row.recoveries
            write(db, AlarmSlot(row.permit, ticket = ticket, phase = AlarmPhase.Claimed, updated = now,
                process = process, result = result,
                receipt = row.successorReceipt.copy(claimedAt = now, offline = false, claimEventId = eventId),
                recoveries = prior))
        }
        // The owner still holds the run slot and the reply transaction.
        fun completeReply(db: SQLiteDatabase, ticket: AlarmTicket, wake: AgentMessage, reply: AgentMessage?,
                          distanceFromTail: Int) {
            if (ticket.probe || reply == null || reply.role != AgentRole.Assistant || reply.interrupted ||
                reply.text.isBlank() || reply.toolCalls.isNotEmpty()) return
            val row = slot(db, ticket.session)
            if (row?.ticket != ticket || row.phase != AlarmPhase.Claimed || row.receipt.responseAt == null ||
                !matches(db, ticket.permit)) return
            val claimId = row.receipt.claimEventId ?: return
            val replyId = db.rawQuery(
                "SELECT reply.id FROM events wake JOIN events reply ON reply.session_id=wake.session_id " +
                    "WHERE wake.session_id=? AND wake.id=? AND wake.payload=? AND reply.id>wake.id " +
                    "AND wake.id=(SELECT id FROM events WHERE session_id=wake.session_id ORDER BY id DESC LIMIT 1 OFFSET ?) " +
                    "AND reply.id=(SELECT MAX(id) FROM events WHERE session_id=wake.session_id) AND reply.payload=?",
                arrayOf(ticket.session, claimId.toString(), Json.encodeToString(AgentMessage.serializer(), wake),
                    distanceFromTail.toString(), Json.encodeToString(AgentMessage.serializer(), reply)),
            ).use { if (it.moveToFirst()) it.getLong(0) else return }
            val now = System.currentTimeMillis()
            write(db, row.copy(phase = AlarmPhase.Completed, result = "Resumed and saved the reply.", updated = now,
                receipt = row.receipt.copy(replyAt = now, replyEventId = replyId)))
        }
    }

    suspend fun read(session: String) = sessions.readAlarmDatabase { slot(it, session) }

    // Foreground Resume can reclaim the very same unfinished turn, never queue a fresh alarm.
    suspend fun reclaim(expected: AlarmSlot, messages: List<AgentMessage>): Boolean =
        sessions.withAlarmDatabase { db ->
            val ticket = expected.ticket ?: return@withAlarmDatabase false
            val eventId = expected.receipt.claimEventId ?: return@withAlarmDatabase false
            val index = messages.indexOfLast { it.role == AgentRole.User || it.internalContext?.kind == ALARM_CONTEXT }
            val wake = messages.getOrNull(index) ?: return@withAlarmDatabase false
            if (ticket.probe || expected.phase != AlarmPhase.Unknown || expected.receipt.replyEventId != null ||
                slot(db, ticket.session) != expected || !matches(db, ticket.permit) ||
                wake.validatedContext()?.kind != ALARM_CONTEXT ||
                messages.drop(index + 1).any { it.role == AgentRole.Assistant && !it.interrupted &&
                    it.toolCalls.isEmpty() && it.text.isNotBlank() }) return@withAlarmDatabase false
            val matchesTail = db.rawQuery(
                "SELECT 1 FROM events WHERE session_id=? AND id=? AND payload=? " +
                    "AND id=(SELECT id FROM events WHERE session_id=? ORDER BY id DESC LIMIT 1 OFFSET ?) " +
                    "AND NOT EXISTS (SELECT 1 FROM composer_inbox WHERE session_id=?)",
                arrayOf(ticket.session, eventId.toString(), Json.encodeToString(AgentMessage.serializer(), wake),
                    ticket.session, (messages.lastIndex - index).toString(), ticket.session),
            ).use { it.moveToFirst() }
            if (!matchesTail) return@withAlarmDatabase false
            val retry = expected.retry
            write(db, expected.copy(phase = AlarmPhase.Claimed, updated = System.currentTimeMillis(),
                process = process, result = "Resumed from chat.", openSettings = false,
                receipt = expected.receipt.copy(stop = null, stopSdk = null),
                retry = null, retryReceipt = AlarmReceipt()))
            if (retry != null) scheduler.cancel(retry)
            true
        }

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

    // Armed successors are pending alarms for lookup and reporting, but the slot's
    // primary ticket keeps the unresolved wake recovery record intact.
    private fun pending(db: SQLiteDatabase) = slots(db).flatMap { listOfNotNull(it.pending, it.successor) }

    suspend fun pending() = sessions.withAlarmDatabase { pending(it) }

    // A cold offline check should not scan every chat's alarm history. Never use
    // the receiver path for a network wake, even if its token looks plausible.
    suspend fun pendingWake(token: String, jobId: Int, fromTimer: Boolean) =
        sessions.withAlarmDatabase { db ->
            fun matches(t: AlarmTicket) = t.id == token && t.jobId == jobId
            val probe = get(db, TRIAL)?.let { id -> runCatching { slot(db, id) }.getOrNull() }
                ?.pending?.takeIf { it.probe && matches(it) }
            if (probe != null || fromTimer) probe
            else slots(db).flatMap { listOfNotNull(it.pending, it.successor, it.retry) }
                .singleOrNull { !it.probe && matches(it) }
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
        if (row?.live == true || row?.successor != null) return@withAlarmDatabase "An alarm is already active."
        val now = System.currentTimeMillis()
        if (ticket.due !in (now + 1)..(now + 30 * DAY)) return@withAlarmDatabase "Choose a future time."
        val active = slots(db).flatMap { listOfNotNull(it.pending, it.successor, it.retry) }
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
        val oldRetry = row?.retry
        val signal = scheduler.register(ticket) ?: return@withAlarmDatabase "Android didn't accept this alarm."
        if (!ticket.probe) put(db, THROTTLE, (recent + "$now:$scope").joinToString(","))
        // Only an accepted alarm pins a default route. A normal chat keeps following the default.
        if (canPin) db.execSQL("UPDATE sessions SET provider_id=?,model_id=? WHERE id=?",
            arrayOf(permit.route.providerId, permit.route.modelId, ticket.session))
        write(db, AlarmSlot(permit, ticket = ticket, phase = AlarmPhase.Pending, updated = now,
            result = "Waiting", receipt = AlarmReceipt(signal)))
        if (oldRetry != null) scheduler.cancel(oldRetry)
        null
    }

    // Deposit the next ticket durably and arm it with Android immediately. The claimed
    // wake remains the primary slot record, so its banner and Resume survive an interruption.
    suspend fun stageSuccessor(wake: AlarmTicket, next: AlarmTicket): String? =
        sessions.withAlarmDatabase { db ->
            val row = slot(db, wake.session)
            if (wake.probe || next.probe || row?.ticket != wake || row.phase != AlarmPhase.Claimed ||
                row.receipt.claimEventId == null || row.process != process ||
                next.permit != wake.permit || !matches(db, wake.permit)) {
                return@withAlarmDatabase "This alarm wake is no longer active."
            }
            if (row.successor != null) return@withAlarmDatabase "This wake already saved its next alarm."
            val now = System.currentTimeMillis()
            if (next.due !in (now + 1)..(now + 30 * DAY)) return@withAlarmDatabase "Choose a future time."
            val active = slots(db).flatMap { listOfNotNull(it.pending, it.successor, it.retry) }
            if (active.count { !it.probe } >= 8 || active.any { it.jobId == next.jobId } ||
                wake.jobId == next.jobId) return@withAlarmDatabase "Too many pending AI alarms."
            val recent = get(db, THROTTLE).orEmpty().split(',').filter {
                it.substringBefore(':').toLongOrNull()?.let { at -> now - at < DAY } == true
            }
            val scope = UUID.nameUUIDFromBytes(next.session.toByteArray()).toString()
            if (recent.size >= 16 || recent.count { it.substringAfter(':') == scope } >= 4) {
                return@withAlarmDatabase "24-hour alarm limit reached (4 per chat, 16 total)."
            }
            // Arm the same durable ticket now. A later promotion re-registers the same
            // identity, which replaces Android's job/PendingIntent instead of duplicating it.
            val signal = scheduler.register(next)
                ?: return@withAlarmDatabase "Android didn't accept this alarm."
            put(db, THROTTLE, (recent + "$now:$scope").joinToString(","))
            write(db, row.copy(successor = next, successorReceipt = AlarmReceipt(signal)))
            null
        }

    private fun promoteSuccessor(db: SQLiteDatabase, row: AlarmSlot): Boolean {
        val next = row.successor ?: return false
        if (row.phase != AlarmPhase.Completed || row.receipt.replyEventId == null ||
            !matches(db, next.permit)) return false
        // Use the durable ticket ID even after a crash in Android registration.
        // Android PendingIntent/JobScheduler identities then replace, not duplicate.
        val signal = scheduler.register(next) ?: return false
        row.retry?.let(scheduler::cancel)
        write(db, AlarmSlot(next.permit, ticket = next, phase = AlarmPhase.Pending,
            updated = System.currentTimeMillis(), result = "Waiting",
            receipt = row.successorReceipt.copy(signal = signal), recoveries = row.recoveries))
        return true
    }

    private fun armRetry(db: SQLiteDatabase, row: AlarmSlot, now: Long): AlarmSlot {
        if (row.phase != AlarmPhase.Unknown || row.retry != null || row.retryCount >= MAX_WAKE_RETRIES) return row
        val ticket = row.ticket ?: return row
        if (ticket.probe || row.receipt.stop == "user-stop" || !matches(db, row.permit)) return row
        val attempt = row.retryCount + 1
        val retry = ticket.copy(
            id = UUID.randomUUID().toString(),
            due = now + WAKE_RETRY_DELAY_MS * attempt,
            retryOf = ticket.retryOf ?: ticket.id,
            retryAttempt = attempt,
        )
        val signal = scheduler.register(retry) ?: return row
        return row.copy(retry = retry, retryReceipt = AlarmReceipt(signal), retryCount = attempt)
    }

    suspend fun promoteSuccessor(wake: AlarmTicket) {
        sessions.withAlarmDatabase { db ->
            val row = slot(db, wake.session) ?: return@withAlarmDatabase
            if (row.ticket == wake) promoteSuccessor(db, row)
        }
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
            else if (row.successor == ticket) write(db, row.copy(
                successorReceipt = change(row.successorReceipt)))
            else if (row.retry == ticket) write(db, row.copy(
                retryReceipt = change(row.retryReceipt)))
        }
    }

    suspend fun settleStop(
        ticket: AlarmTicket,
        result: String,
        stop: String?,
        openSettings: Boolean,
        expectedUnclaimedResume: AlarmSlot? = null,
    ): Boolean = sessions.withAlarmDatabase { db ->
        val row = slot(db, ticket.session) ?: return@withAlarmDatabase false
        if (row.ticket != ticket || ticket.probe || row.receipt.claimEventId == null ||
            (row.phase != AlarmPhase.Claimed && (row.phase != AlarmPhase.Unknown || row != expectedUnclaimedResume))) {
            return@withAlarmDatabase false
        }
        val now = System.currentTimeMillis()
        val stopped = row.copy(phase = AlarmPhase.Unknown, result = result, updated = now,
            openSettings = openSettings, receipt = if (stop == null) row.receipt else row.receipt.copy(
                stop = stop, stopSdk = Build.VERSION.SDK_INT.takeIf { stop == "android" || stop.startsWith("android-") }))
        write(db, armRetry(db, stopped, now))
        true
    }

    suspend fun discardWake(session: String, ticketId: String, eventId: Long): Boolean =
        sessions.withAlarmDatabase { db ->
            val row = slot(db, session) ?: return@withAlarmDatabase false
            val ticket = row.ticket ?: return@withAlarmDatabase false
            if (row.phase != AlarmPhase.Unknown || ticket.id != ticketId || ticket.probe ||
                row.receipt.claimEventId != eventId || row.receipt.replyEventId != null) return@withAlarmDatabase false
            db.execSQL("UPDATE sessions SET interrupted=0 WHERE id=?", arrayOf(session))
            val next = row.successor
            val retry = row.retry
            write(db, row.copy(phase = AlarmPhase.Cancelled, result = "Discarded by user.",
                updated = System.currentTimeMillis(), openSettings = false, successor = null,
                successorReceipt = AlarmReceipt(), recoveries = emptyList(),
                retry = null, retryReceipt = AlarmReceipt()))
            if (next != null) scheduler.cancel(next)
            if (retry != null) scheduler.cancel(retry)
            true
        }

    suspend fun finish(
        ticket: AlarmTicket, phase: AlarmPhase, result: String, pendingOnly: Boolean = false,
    ): Boolean = sessions.withAlarmDatabase { db ->
        val row = slot(db, ticket.session)
        if (row?.successor == ticket && pendingOnly) {
            write(db, row.copy(successor = null, successorReceipt = AlarmReceipt()))
            return@withAlarmDatabase true
        }
        if (row?.retry == ticket && pendingOnly) {
            write(db, row.copy(retry = null, retryReceipt = AlarmReceipt()))
            scheduler.cancel(ticket)
            return@withAlarmDatabase true
        }
        if (row?.ticket != ticket || !row.live || pendingOnly && row.pending == null) return@withAlarmDatabase false
        val now = System.currentTimeMillis()
        val missing = phase == AlarmPhase.Completed && !ticket.probe
        write(db, row.copy(
            phase = if (missing) AlarmPhase.Unknown else phase,
            result = if (missing) "No saved reply confirmed. No automatic retry." else result,
            updated = now,
        ))
        true
    }

    suspend fun running(ticket: AlarmTicket): Boolean = sessions.withAlarmDatabase { db ->
        val row = slot(db, ticket.session)
        row?.phase == AlarmPhase.Claimed && row.ticket == ticket && matches(db, ticket.permit)
    }

    suspend fun reconcile(clockChanged: Boolean = false) =
        reconcile(replaceJobs = clockChanged, restoreDueSignal = true)

    suspend fun reconcile(replaceJobs: Boolean, restoreDueSignal: Boolean) {
        sessions.withAlarmDatabase { db ->
            for (row in slots(db)) {
                if (promoteSuccessor(db, row)) continue
                var current = row
                if (current.phase == AlarmPhase.Claimed && current.process != process) {
                    val now = System.currentTimeMillis()
                    val stopped = current.copy(phase = AlarmPhase.Unknown, updated = now,
                        receipt = if (current.ticket?.probe == true) current.receipt
                            else current.receipt.copy(stop = "process-closed"),
                        result = processClosedResult(current.ticket, current.receipt.calls))
                    current = armRetry(db, stopped, now)
                    write(db, current)
                }
                current.retry?.let { retry ->
                    if (current.phase == AlarmPhase.Unknown && matches(db, retry.permit)) {
                        val beforeDue = System.currentTimeMillis() < retry.due
                        val signal = scheduler.refreshSignal(retry, replaceJobs,
                            restoreDueSignal && !retry.probe && (replaceJobs || current.retryReceipt.timerAt == null))
                        if (beforeDue && signal != null && signal != current.retryReceipt.signal &&
                            System.currentTimeMillis() < retry.due) {
                            current = current.copy(retryReceipt = current.retryReceipt.copy(signal = signal))
                            write(db, current)
                        }
                    } else {
                        current = current.copy(retry = null, retryReceipt = AlarmReceipt())
                        write(db, current)
                        scheduler.cancel(retry)
                    }
                }
                // Keep an armed successor scheduled even while the earlier wake is still
                // unresolved, and across package replacement/clock changes.
                current.successor?.let { next ->
                    if (matches(db, next.permit)) {
                        val now = System.currentTimeMillis()
                        val beforeDue = now < next.due
                        val signal = scheduler.refreshSignal(next, replaceJobs,
                            restoreDueSignal && !next.probe &&
                                (replaceJobs || current.successorReceipt.timerAt == null))
                        if (beforeDue && signal != null && signal != current.successorReceipt.signal &&
                            System.currentTimeMillis() < next.due) {
                            current = current.copy(
                                successorReceipt = current.successorReceipt.copy(signal = signal))
                            write(db, current)
                        }
                    } else {
                        current = current.copy(successor = null, successorReceipt = AlarmReceipt())
                        write(db, current)
                        scheduler.cancel(next)
                    }
                }
                val ticket = current.pending ?: continue
                if (matches(db, ticket.permit)) {
                    val beforeDue = System.currentTimeMillis() < ticket.due
                    val signal = scheduler.refreshSignal(ticket, replaceJobs,
                        restoreDueSignal && !ticket.probe && (replaceJobs || current.receipt.timerAt == null))
                    if (beforeDue && signal != null && signal != current.receipt.signal && System.currentTimeMillis() < ticket.due) {
                        current = current.copy(receipt = current.receipt.copy(signal = signal))
                        write(db, current)
                    }
                } else {
                    revoke(db, ticket.session)
                    scheduler.cancel(ticket)
                }
            }
        }
    }
}
