package com.kaiser.rivet.storage

import com.kaiser.rivet.alarm.ALARM_CONTEXT
import com.kaiser.rivet.alarm.AlarmStore
import com.kaiser.rivet.alarm.AlarmTicket
import com.kaiser.rivet.agent.CompactionNotice
import com.kaiser.rivet.agent.PRESET_SELECTED_KIND
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.agent.resourceDigest
import com.kaiser.rivet.agent.canonicalAppend
import com.kaiser.rivet.agent.canonicalToolRows
import com.kaiser.rivet.agent.recordedPresentationsAt
import com.kaiser.rivet.agent.isHumanUserTurn
import com.kaiser.rivet.agent.isTranscriptEvent
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import com.kaiser.rivet.agent.AgentContext
import com.kaiser.rivet.agent.ArchiveRecall
import com.kaiser.rivet.agent.ArchiveWindow
import com.kaiser.rivet.agent.TaskCheckpoint
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.ContextBudget
import com.kaiser.rivet.agent.validatedContext
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.agent.ProjectInstructionFile
import com.kaiser.rivet.agent.MovedProjectHistory
import com.kaiser.rivet.agent.ProjectContext
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolError
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.agent.StarterBrief
import com.kaiser.rivet.workspace.WorkspaceSelection
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.CacheObservation
import com.kaiser.rivet.provider.PlanReceipt
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.contextInputTokens
import com.kaiser.rivet.provider.recordedCacheInput
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class CodingSessionHeader(
    val id: String,
    val title: String,
    val workspaceId: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val interrupted: Boolean,
    val pinned: Boolean,
    val hasMessages: Boolean = true,
)

data class SessionUsage(
    val reportedInputTokens: Long?,
    val reportedOutputTokens: Long?,
    val reportedRequests: Int,
    val unknownRequests: Int,
    val latestInputTokens: Long?,
    val latestSource: String?,
    val cacheReadTokens: Long? = null,
    val cacheCreationTokens: Long? = null,
    val reasoningTokens: Long? = null,
    val contextInputTokens: Long? = null,
    val totalTokens: Long? = null,
    val compaction: AgentUsage? = null,
    val compactionRequests: Int = 0,
    val compactionUnknownRequests: Int = 0,
    val latestUsage: AgentUsage? = null,
    val latestIsCompaction: Boolean = false,
    val titleRequests: Int = 0,
    val latestIsTitle: Boolean = false,
    val plan: PlanUsage? = null,
) {
    internal var turns: List<TurnCacheAudit> = emptyList()
}

data class ContextEstimate(val tokens: Long?, val source: String)

data class ContextAttempt(
    val reason: String,
    val estimateSource: String,
    val beforeTokens: Long,
    val afterTokens: Long?,
    val providerId: String,
    val model: String,
    val failure: String? = null,
)

/** Provider-neutral event rows. The old DataStore value is retained after migration. */
internal data class ComposerInboxItem(val id: Long, val message: AgentMessage)

internal class CodingSessions(
    private val context: Context,
    onNotice: (String) -> Unit = {},
) : AgentSessionPersistence, ContextStore {
    private val onNotice: (String) -> Unit = onNotice
    private val database = SessionDatabase(context)
    private val databaseFile = context.getDatabasePath("coding-sessions.db")
    internal var maxEventsPerSession = 2_000
    internal var maxDatabaseBytes = 512L * 1024 * 1024
    private val mutableStorageAdvisory = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    internal val storageAdvisory = mutableStorageAdvisory.asStateFlow()
    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private var initialized = false

    override suspend fun load(): AgentSession = loadSelected(null)

    suspend fun loadSelected(liveSessionId: String?): AgentSession =
        loadSelected { it == liveSessionId }

    internal suspend fun loadSelected(isLive: (String) -> Boolean): AgentSession = onDatabase { db ->
        val id = activeId(db)
        load(db, id, recover = !isLive(id))
    }

    internal suspend fun <T> readAlarmDatabase(block: (SQLiteDatabase) -> T): T = onDatabase { block(it) }

    internal suspend fun <T> withAlarmDatabase(block: (SQLiteDatabase) -> T): T = onDatabase { db ->
        db.beginTransaction()
        try {
            block(db).also { db.setTransactionSuccessful() }
        } finally { db.endTransaction() }
    }

    internal fun revokeAlarmNow(id: String, keepUnfinished: Boolean = false): AlarmTicket? {
        val db = database.writableDatabase
        db.beginTransaction()
        try {
            return AlarmStore.revoke(db, id, keepUnfinished).also { db.setTransactionSuccessful() }
        } finally { db.endTransaction() }
    }

    private fun discardAlarmTrial(db: SQLiteDatabase) {
        val id = meta(db, AlarmStore.TRIAL) ?: return
        // The fixture has no real provider and cannot be selected as the active chat.
        check(id != activeId(db))
        AlarmStore.revoke(db, id)
        db.delete("metadata", "key=?", arrayOf(AlarmStore.TRIAL))
        db.delete("metadata", "key=?", arrayOf(turnMetricsKey(id)))
        db.delete("sessions", "id=? AND provider_id='rivet-alarm-check'", arrayOf(id))
    }

    internal suspend fun discardAlarmTrial(id: String) = withAlarmDatabase { db ->
        if (meta(db, AlarmStore.TRIAL) == id) discardAlarmTrial(db)
    }

    internal suspend fun createAlarmTrial(config: com.kaiser.rivet.provider.ProviderConfig) =
        withAlarmDatabase { db ->
            discardAlarmTrial(db)
            val id = UUID.randomUUID().toString()
            insertSession(db, id, "AI alarm · local test", null, false)
            db.execSQL("UPDATE sessions SET provider_id=?, model_id=? WHERE id=?",
                arrayOf(config.id, config.model, id))
            putMeta(db, AlarmStore.TRIAL, id)
            id
        }

    internal suspend fun loadForAlarm(id: String) = onDatabase { db -> load(db, id, recover = false) }

    suspend fun load(sessionId: String): AgentSession = onDatabase { db -> load(db, sessionId) }

    private fun load(db: SQLiteDatabase, id: String, recover: Boolean = true): AgentSession {
        // Different CodingSessions instances have different mutexes. Inspect
        // and close the pending batch in the same SQLite transaction.
        db.beginTransaction()
        try {
            val header = header(db, id)
            validateProjection(db, id)
            trimCompactedHistory(db, id)
            val summary = summary(db, id)
            val stored = activeMessages(db, id)
            val active = canonicalToolRows(stored, recoverMissing = InterruptedTurnRecovery::pendingResult)
            if (active !== stored) replaceProjection(db, id, stored.size, active, summary)
            val interrupted = hasPendingToolCall(active.lastOrNull()) ||
                (header.interrupted && hasUnfinishedTurn(active))
            val messages = if (recover) recoverInterrupted(db, id, interrupted, active) else active
            val session = AgentSession(messages, interrupted, id, header.title, header.workspaceId,
                summary, modelSelection(db, id))
            db.setTransactionSuccessful()
            return session
        } finally { db.endTransaction() }
    }

    suspend fun modelSelection(id: String): SessionModelSelection? = onDatabase { modelSelection(it, id) }

    private fun modelSelection(db: SQLiteDatabase, id: String): SessionModelSelection? =
        db.rawQuery("SELECT provider_id, model_id FROM sessions WHERE id=?", arrayOf(id)).use {
            if (it.moveToFirst() && !it.isNull(0) && !it.isNull(1)) {
                SessionModelSelection(it.getString(0), it.getString(1))
            } else null
        }

    suspend fun userPrompt(id: String): UserPromptChoice = onDatabase { db ->
        check(header(db, id).id == id)
        userPrompt(db, id)
    }

    suspend fun promptForAdmission(id: String): PromptAdmission = onDatabase { db ->
        header(db, id)
        PromptAdmission(userPrompt(db, id), !presetLocked(db, id))
    }

    suspend fun promptPresetSession(id: String): PromptPresetSession = onDatabase { db ->
        header(db, id)
        PromptPresetSession(preset(db, id), presetLocked(db, id))
    }

    suspend fun selectPromptPreset(id: String, selection: PromptPreset?): Boolean = onDatabase { db ->
        header(db, id)
        if (selection != null && selection.id.startsWith("builtin-")) return@onDatabase false
        db.beginTransaction()
        try {
            val queued = db.rawQuery("SELECT 1 FROM composer_inbox WHERE session_id=? LIMIT 1", arrayOf(id))
                .use { it.moveToFirst() }
            if (presetLocked(db, id) || queued) return@onDatabase false
            if (preset(db, id) == selection) return@onDatabase true
            if (selection == null) db.delete("metadata", "key=?", arrayOf("prompt-preset/$id"))
            else {
                selection.choice()
                putMeta(db, "prompt-preset/$id", selection.encode())
            }
            putMeta(db, "prompt-preset-open/$id", "1")
            val note = buildJsonObject {
                put("id", JsonPrimitive(selection?.id ?: "default"))
                selection?.let { put("revision", JsonPrimitive(it.revision())) }
            }.toString()
            insertTranscriptNotice(db, id, InternalContext(
                kind = PRESET_SELECTED_KIND, content = note, digest = InternalContext.digest(note),
            ).event())
            AlarmStore.revoke(db, id)
            db.setTransactionSuccessful()
            true
        } finally { db.endTransaction() }
    }

    // Lock the snapshot after verifying the request was built from the committed selection.
    suspend fun lockPromptPresetForRequest(id: String, expected: UserPromptChoice) = onDatabase { db ->
        header(db, id)
        db.beginTransaction()
        try {
            check(userPrompt(db, id) == expected) { "The session prompt changed before the request." }
            if (meta(db, "prompt-preset-lock/$id") == null) {
                putMeta(db, "prompt-preset-lock/$id", preset(db, id)?.revision() ?: "default")
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun preset(db: SQLiteDatabase, id: String) = meta(db, "prompt-preset/$id")?.let(PromptPreset::decode)

    private fun presetLocked(db: SQLiteDatabase, id: String): Boolean {
        if (meta(db, "prompt-preset-lock/$id") != null) return true
        if (meta(db, "prompt-preset-open/$id") != null) return false
        // No preset metadata exists on previous versions. Any old active history stays on Default.
        return db.rawQuery("SELECT 1 FROM active_events WHERE session_id=? LIMIT 1", arrayOf(id))
            .use { it.moveToFirst() }
    }

    private fun userPrompt(db: SQLiteDatabase, id: String): UserPromptChoice {
        val preset = preset(db, id)
        val locked = meta(db, "prompt-preset-lock/$id")
        if (locked != null && (locked != "default" || preset != null)) {
            check(preset?.revision() == locked) { "The preset revision could not be verified." }
        }
        if (preset != null) return preset.choice()
        val revision = meta(db, "user-prompt-session/$id") ?: return UserPromptChoice.Defaults
        val choice = UserPromptChoice.decode(checkNotNull(meta(db, "user-prompt-revision/$revision")))
        check(choice.revision() == revision)
        return choice
    }

    private fun discardUnusedUserPrompt(db: SQLiteDatabase, revision: String?) {
        if (revision != null) db.delete("metadata",
            "key=? AND NOT EXISTS (SELECT 1 FROM metadata WHERE key LIKE 'user-prompt-session/%' AND value=?)",
            arrayOf("user-prompt-revision/$revision", revision))
    }

    override suspend fun save(messages: List<AgentMessage>, interrupted: Boolean) =
        save(messages, interrupted, expectedSessionId = null)

    suspend fun setWorkspace(id: String, workspaceId: String) = onDatabase { db ->
        db.beginTransaction()
        try {
            val old = header(db, id).workspaceId
            if (old != workspaceId) {
                AlarmStore.revoke(db, id)
                db.delete("metadata", "key=?", arrayOf("picker-route/$id"))
            }
            val values = ContentValues().apply { put("workspace_id", workspaceId) }
            check(db.update("sessions", values, "id=?", arrayOf(id)) == 1) { "Unknown conversation" }
            // A future checkpoint for the new folder cannot justify trimming the old folder.
            if (!com.kaiser.rivet.workspace.sameWorkspaceTree(old, workspaceId)) {
                // Pre-Batch-A user messages need not have a workspace tag. Persist
                // the move itself, not a guess about the provenance of old rows.
                db.execSQL("INSERT OR REPLACE INTO metadata(key,value) SELECT ?, '1' " +
                    "WHERE EXISTS(SELECT 1 FROM events WHERE session_id=?)", arrayOf(movedKey(id), id))
                db.execSQL("UPDATE events SET summary_covered=0 WHERE session_id=? AND summary_covered=1", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    suspend fun hasMovedHistory(id: String): Boolean = onDatabase { db -> meta(db, movedKey(id)) != null }

    private fun projectAccessKey(id: String, project: String) = "return-access/$id/" + hash(project)

    internal suspend fun projectAccess(id: String, project: String): String = onDatabase { db ->
        meta(db, projectAccessKey(id, project)) ?: project
    }

    // Never point a chat at a new access pin without fencing off the old prompts in the same transaction.
    internal suspend fun confirmProjectAccess(
        id: String, project: String, expected: List<AgentMessage>, prior: String, fresh: String,
    ): AgentMessage = onDatabase { db ->
        db.beginTransaction()
        try {
            val key = projectAccessKey(id, project)
            check(header(db, id).workspaceId == project)
            check((meta(db, key) ?: project) == prior && activeMessages(db, id) == expected)
            check(!db.rawQuery("SELECT 1 FROM composer_inbox WHERE session_id=? LIMIT 1",
                arrayOf(id)).use { it.moveToFirst() })
            check(!hasPendingToolCall(expected.lastOrNull()))
            val fence = MovedProjectHistory(project).fence()
            val payload = json.encodeToString(AgentMessage.serializer(), fence)
            db.insertOrThrow("events", null, ContentValues().apply {
                put("session_id", id); put("payload", payload); put("created_at", System.currentTimeMillis())
            })
            db.insertOrThrow("active_events", null, ContentValues().apply {
                put("session_id", id); put("payload", payload)
            })
            AlarmStore.revoke(db, id)
            putMeta(db, movedKey(id), "1")
            putMeta(db, key, fresh)
            db.execSQL("UPDATE sessions SET interrupted=0, active_generation=active_generation+1 WHERE id=?", arrayOf(id))
            db.setTransactionSuccessful()
            fence
        } finally { db.endTransaction() }
    }

    suspend fun pickedRecipient(id: String, route: ComposerRoutePin): Boolean = onDatabase { db ->
        modelSelection(db, id) == SessionModelSelection(route.providerId, route.modelId) &&
            meta(db, "picker-route/$id") == route.resourceDigest()
    }

    suspend fun setModelSelection(id: String, selection: SessionModelSelection) =
        setModelSelection(id, selection, null)

    suspend fun setModelSelection(
        id: String, selection: SessionModelSelection, picked: ComposerRoutePin?,
    ) = withAlarmDatabase { db -> writeModelSelection(db, id, selection, picked) }

    internal suspend fun restoreModelSelection(
        id: String, previous: SessionModelSelection?, restored: SessionModelSelection,
    ): SessionModelSelection? = withAlarmDatabase { db ->
        val stored = modelSelection(db, id)
        if (stored != previous) stored else {
            writeModelSelection(db, id, restored, null)
            restored
        }
    }

    private fun writeModelSelection(
        db: SQLiteDatabase, id: String, selection: SessionModelSelection, picked: ComposerRoutePin?,
    ) {
        if (modelSelection(db, id) != selection) AlarmStore.revoke(db, id, keepUnfinished = true)
        if (picked == null) db.delete("metadata", "key=?", arrayOf("picker-route/$id"))
        else {
            require(selection == SessionModelSelection(picked.providerId, picked.modelId))
            putMeta(db, "picker-route/$id", picked.resourceDigest())
        }
        val values = ContentValues().apply {
            put("provider_id", selection.providerId)
            put("model_id", selection.modelId)
        }
        check(db.update("sessions", values, "id=?", arrayOf(id)) == 1) { "Unknown conversation" }
    }

    suspend fun save(
        messages: List<AgentMessage>, interrupted: Boolean, expectedSessionId: String?,
        inboxItemId: Long? = null, alarm: AlarmTicket? = null,
    ) = saveTurn(messages, interrupted, expectedSessionId, inboxItemId, alarm)

    internal suspend fun completeAlarmTurn(messages: List<AgentMessage>, ticket: AlarmTicket, wake: AgentMessage) =
        saveTurn(messages, false, ticket.session, completion = AlarmCompletion(ticket, wake))

    private data class AlarmCompletion(val ticket: AlarmTicket, val wake: AgentMessage)

    private suspend fun saveTurn(
        messages: List<AgentMessage>, interrupted: Boolean, expectedSessionId: String?,
        inboxItemId: Long? = null, alarm: AlarmTicket? = null,
        completion: AlarmCompletion? = null,
    ) = onDatabase { db ->
        val id = expectedSessionId ?: activeId(db)
        db.beginTransaction()
        try {
            if (alarm != null) {
                check(id == alarm.session && userPrompt(db, id).revision() == alarm.permit.prompt)
                check(messages.lastOrNull()?.validatedContext()?.kind == ALARM_CONTEXT)
            }
            val count = db.rawQuery("SELECT COUNT(*) FROM active_events WHERE session_id=?", arrayOf(id)).use {
                it.moveToFirst(); it.getInt(0)
            }
            val tail = db.rawQuery("SELECT id,payload FROM active_events WHERE session_id=? ORDER BY id DESC LIMIT 2", arrayOf(id)).use {
                buildList { while (it.moveToNext()) add(it.getLong(0) to decode(it.getString(1))) }
            }
            val last = tail.firstOrNull()?.second
            val rows = canonicalAppend(messages, count, last)
            if (alarm != null) check(rows.size > count)
            val retractEmpty = rows.size == count - 1 && last?.role == AgentRole.Assistant &&
                last.text.isBlank() && last.toolCalls.isEmpty() &&
                (count == 1 || rows.lastOrNull() == tail.getOrNull(1)?.second)
            if (!retractEmpty && (rows.size < count || (count > 0 && rows[count - 1] != last))) {
                throw IllegalStateException("Session event prefix changed")
            }
            if (retractEmpty) {
                db.delete("active_events", "id=?", arrayOf(tail.first().first.toString()))
                db.execSQL("DELETE FROM events WHERE id=(SELECT MAX(id) FROM events WHERE session_id=?)", arrayOf(id))
            }
            var eventId = 0L
            for (index in count until rows.size) {
                val message = rows[index]
                recordPresentedFiles(db, id, rows, index)
                val payload = json.encodeToString(AgentMessage.serializer(), message)
                eventId = db.insertOrThrow("events", null, ContentValues().apply {
                    put("session_id", id)
                    put("payload", payload)
                    put("created_at", System.currentTimeMillis())
                })
                db.insertOrThrow("active_events", null, ContentValues().apply {
                    put("session_id", id); put("payload", payload)
                })
            }
            if (alarm != null) AlarmStore.claim(db, alarm, System.currentTimeMillis(), eventId)
            trimCompactedHistory(db, id)
            val unfinished = interrupted || hasPendingToolCall(rows.lastOrNull())
            db.execSQL("UPDATE sessions SET interrupted=?, updated_at=? WHERE id=?",
                arrayOf(if (unfinished) 1 else 0, System.currentTimeMillis(), id))
            if (!unfinished && completion != null) {
                val wake = rows.indexOfLast { it.role == AgentRole.User || it.validatedContext()?.kind == ALARM_CONTEXT }
                if (rows.getOrNull(wake) === completion.wake) {
                    AlarmStore.completeReply(db, completion.ticket, completion.wake, rows.lastOrNull(), rows.lastIndex - wake)
                }
            }
            if (inboxItemId != null) {
                check(db.delete("composer_inbox", "session_id=? AND id=?",
                    arrayOf(id, inboxItemId.toString())) == 1) { "Queued message changed" }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    internal suspend fun enqueueComposerMessage(sessionId: String, message: AgentMessage) = onDatabase { db ->
        require(message.isHumanUserTurn)
        db.insertOrThrow("composer_inbox", null, ContentValues().apply {
            put("session_id", sessionId)
            put("payload", json.encodeToString(AgentMessage.serializer(), message))
        })
    }

    internal suspend fun composerInboxCount(sessionId: String): Int = onDatabase { db ->
        db.rawQuery("SELECT COUNT(*) FROM composer_inbox WHERE session_id=?", arrayOf(sessionId)).use {
            it.moveToFirst()
            it.getInt(0)
        }
    }

    internal suspend fun composerInbox(sessionId: String): List<ComposerInboxItem> = onDatabase { db ->
        db.rawQuery("SELECT id,payload FROM composer_inbox WHERE session_id=? ORDER BY id",
            arrayOf(sessionId)).use {
            buildList { while (it.moveToNext()) add(ComposerInboxItem(it.getLong(0), decode(it.getString(1)))) }
        }
    }

    internal suspend fun appendCommandReply(id: String, message: AgentMessage) = onDatabase { db ->
        require(message.validatedContext()?.kind == CompactionNotice.COMMAND_KIND)
        insertTranscriptNotice(db, id, message)
        trimCompactedHistory(db, id)
    }

    internal suspend fun appendGoalNotice(id: String, message: AgentMessage) = onDatabase { db ->
        require(message.validatedContext()?.kind == CompactionNotice.GOAL_UPDATE_KIND)
        insertTranscriptNotice(db, id, message)
        trimCompactedHistory(db, id)
    }

    private fun insertTranscriptNotice(db: SQLiteDatabase, id: String, message: AgentMessage) {
        db.insertOrThrow("events", null, ContentValues().apply {
            put("session_id", id)
            put("payload", json.encodeToString(AgentMessage.serializer(), message))
            put("created_at", System.currentTimeMillis())
        })
    }

    /** Stop already knows this turn is ending, so clear the durable marker immediately. */
    internal fun clearInterruptedNow(sessionId: String?) {
        val id = sessionId ?: return
        runCatching {
            database.writableDatabase.execSQL(
                "UPDATE sessions SET interrupted=0 WHERE id=?", arrayOf(id))
        }
    }

    override suspend fun markInterrupted(interrupted: Boolean) =
        markInterrupted(interrupted, expectedSessionId = null)

    suspend fun markInterrupted(interrupted: Boolean, expectedSessionId: String?) = onDatabase { db ->
        val id = expectedSessionId ?: activeId(db)
        header(db, id)
        if (!interrupted) {
            val last = db.rawQuery("SELECT payload FROM active_events WHERE session_id=? ORDER BY id DESC LIMIT 1",
                arrayOf(id)).use { cursor ->
                if (cursor.moveToFirst()) decode(cursor.getString(0)) else null
            }
            if (hasPendingToolCall(last)) return@onDatabase
        }
        db.execSQL("UPDATE sessions SET interrupted=? WHERE id=?",
            arrayOf(if (interrupted) 1 else 0, id))
    }

    override suspend fun clear() = clear(null)

    suspend fun clear(sessionId: String?) = onDatabase { db ->
        val id = sessionId ?: activeId(db)
        header(db, id)
        val oldGap = runCatching { coverageGaps.marker(id) }.getOrNull()
        db.beginTransaction()
        try {
            AlarmStore.revoke(db, id)
            db.delete("events", "session_id=?", arrayOf(id))
            db.delete("active_events", "session_id=?", arrayOf(id))
            db.delete("compactions", "session_id=?", arrayOf(id))
            db.delete("archive_pins", "session_id=?", arrayOf(id))
            db.delete("context_attempts", "session_id=?", arrayOf(id))
            db.delete("usage", "session_id=?", arrayOf(id))
            db.delete("metadata", "key LIKE ?", arrayOf("presentation-$id/%"))
            db.delete("metadata", "key=?", arrayOf(turnMetricsKey(id)))
            db.delete("metadata", "key=?", arrayOf("plan-posts-$id"))
            db.delete("metadata", "key=?", arrayOf(coverageKey(id)))
            db.delete("metadata", "key=?", arrayOf(prefixAuditKey(id)))
            startCoverage(db, id)
            db.delete("metadata", "key=?", arrayOf(movedKey(id)))
            db.delete("metadata", "key=?", arrayOf("picker-route/$id"))
            db.delete("metadata", "key LIKE ?", arrayOf("return-access/$id/%"))
            db.delete("metadata", "key=?", arrayOf("transcript-anchor-$id"))
            db.delete("metadata", "key=?", arrayOf(trimmedPrefixKey(id)))
            db.execSQL("UPDATE sessions SET interrupted=0, summary='', active_generation=active_generation+1, updated_at=? WHERE id=?",
                arrayOf(System.currentTimeMillis(), id))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        coverageGaps.retire(id, oldGap)
        coverageRevision.update { it + 1 }
    }

    /**
     * Completed-turn durations live in the session metadata so reopening a stored
     * conversation keeps the row's "Completed in ..." label. Older entries without a
     * duration fall back to their recorded wall-clock start/end; absent both, the
     * row stays "Completed" rather than inventing a number.
     */
    suspend fun recordTurnMetric(
        sessionId: String,
        turnIndex: Int,
        durationMs: Long?,
        startedAt: Long?,
        endedAt: Long?,
    ) = onDatabase { db ->
        val key = turnMetricsKey(sessionId)
        val current = decodeTurnMetrics(meta(db, key))
        val next = (current + (turnIndex to StoredTurnMetric(durationMs, startedAt, endedAt)))
            .entries.associate { it.key.toString() to it.value }
        putMeta(db, key, json.encodeToString(TurnMetrics.serializer(), TurnMetrics(next)))
    }

    suspend fun turnDurations(sessionId: String): Map<Int, Long> = onDatabase { db ->
        decodeTurnMetrics(meta(db, turnMetricsKey(sessionId))).mapNotNull { (index, metric) ->
            val duration = metric.durationMs?.takeIf { it > 0 } ?: metric.startedAt?.let { start ->
                metric.endedAt?.let { end -> (end - start).takeIf { it > 0 } }
            }
            duration?.let { index to it }
        }.toMap()
    }

    suspend fun list(): List<CodingSessionHeader> = onDatabase { db ->
        db.rawQuery(
            """
            SELECT id,title,workspace_id,created_at,updated_at,interrupted,pinned,
                EXISTS(SELECT 1 FROM events WHERE session_id=sessions.id
                    AND payload NOT GLOB '{"role":"context"*')
            FROM sessions WHERE NOT EXISTS (
                SELECT 1 FROM metadata WHERE key='model-alarm-trial' AND value=sessions.id
            ) ORDER BY pinned DESC, updated_at DESC
            """.trimIndent(),
            null,
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.header().copy(hasMessages = cursor.getInt(7) != 0))
            }
        }
    }

    suspend fun create(
        workspaceId: String?, starterTitle: String? = null, starterBrief: AgentMessage? = null,
        reuseEmpty: Boolean = false,
    ): AgentSession = onDatabase { db ->
        require((starterTitle == null) == (starterBrief == null))
        if (starterBrief != null) {
            val row = starterBrief.validatedContext()
            require(row != null && row.kind == StarterBrief.KIND && row.workspaceId == workspaceId)
        }
        val title = starterTitle ?: "New session"
        if (reuseEmpty && starterBrief == null) {
            val binding = if (workspaceId == null) "workspace_id IS NULL" else "workspace_id=?"
            val empty = db.rawQuery(
                "SELECT id FROM sessions WHERE $binding AND title='New session' " +
                    "AND NOT EXISTS(SELECT 1 FROM events WHERE session_id=sessions.id) " +
                    "AND NOT EXISTS(SELECT 1 FROM composer_inbox WHERE session_id=sessions.id) " +
                    "ORDER BY updated_at DESC, rowid DESC LIMIT 1",
                workspaceId?.let { arrayOf(it) },
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            if (empty != null && !presetLocked(db, empty) && preset(db, empty) == null &&
                runCatching { userPrompt(db, empty) }.getOrNull() == UserPromptChoice.Defaults) {
                AlarmStore.revoke(db, empty)
                setActive(db, empty)
                return@onDatabase AgentSession(emptyList(), id = empty, title = title, workspaceId = workspaceId)
            }
        }
        val id = UUID.randomUUID().toString()
        db.beginTransaction()
        try {
            insertSession(db, id, title, workspaceId, false)
            startCoverage(db, id)
            putMeta(db, "prompt-preset-open/$id", "1")
            if (starterBrief == null) {
                putMeta(db, "auto_title-$id", "eligible")
            } else {
                val payload = json.encodeToString(AgentMessage.serializer(), starterBrief)
                for (table in listOf("events", "active_events")) {
                    db.insertOrThrow(table, null, ContentValues().apply {
                        put("session_id", id); put("payload", payload)
                    })
                }
            }
            setActive(db, id)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        AgentSession(messages = listOfNotNull(starterBrief), id = id, title = title, workspaceId = workspaceId)
    }

    /**
     * Promotes a worker transcript into a normal conversation without selecting it.
     * Callers must switch through `changeSession` themselves, so opening a worker
     * sheet never moves the active session.
     */
    suspend fun importSession(
        workspaceId: String?,
        title: String,
        events: List<AgentMessage>,
        active: List<AgentMessage>,
        summary: String = "",
    ): String = onDatabase { db ->
        require(title.isNotBlank())
        require(summary.toByteArray(Charsets.UTF_8).size <= MAX_SUMMARY_BYTES)
        val history = canonicalToolRows(events, recoverMissing = InterruptedTurnRecovery::pendingResult)
        val projected = canonicalToolRows(active)
        require(projected.isEmpty() || AgentContext.validGroups(projected))
        val id = UUID.randomUUID().toString()
        val cleanTitle = title.trim().take(80)
        db.beginTransaction()
        try {
            insertSession(db, id, cleanTitle, workspaceId, false)
            startCoverage(db, id, legacy = true)
            history.forEachIndexed { index, message ->
                recordPresentedFiles(db, id, history, index)
                db.insertOrThrow("events", null, ContentValues().apply {
                    put("session_id", id)
                    put("payload", json.encodeToString(AgentMessage.serializer(), message))
                })
            }
            projected.forEach { message ->
                db.insertOrThrow("active_events", null, ContentValues().apply {
                    put("session_id", id)
                    put("payload", json.encodeToString(AgentMessage.serializer(), message))
                })
            }
            db.execSQL("UPDATE sessions SET summary=? WHERE id=?", arrayOf(summary, id))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        id
    }

    suspend fun select(id: String): AgentSession = select(id, recover = true)

    suspend fun select(id: String, recover: Boolean): AgentSession = onDatabase { db ->
        require(id != meta(db, AlarmStore.TRIAL))
        val selected = load(db, id, recover)
        setActive(db, id)
        selected
    }

    suspend fun rename(id: String, title: String) = onDatabase { db ->
        val clean = title.trim().take(80)
        require(clean.isNotEmpty())
        db.beginTransaction()
        try {
            if (db.update("sessions", ContentValues().apply { put("title", clean) },
                    "id=?", arrayOf(id)) != 1) throw IllegalArgumentException("Unknown session")
            db.delete("metadata", "key=?", arrayOf("auto_title-$id"))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    // Only newly created sessions are enrolled. Consuming this marker before
    // the first user event prevents retries or upgrades from spending title tokens.
    suspend fun claimAutoTitle(id: String): Boolean = onDatabase { db ->
        db.beginTransaction()
        try {
            val claimed = db.delete("metadata", "key=? AND value=?", arrayOf("auto_title-$id", "eligible")) == 1
            val eligible = claimed && header(db, id).title == "New session" &&
                db.rawQuery("SELECT 1 FROM active_events WHERE session_id=? LIMIT 1", arrayOf(id)).use { !it.moveToFirst() }
            if (eligible) putMeta(db, "auto_title-$id", "pending")
            db.setTransactionSuccessful()
            eligible
        } finally { db.endTransaction() }
    }

    suspend fun hasPendingAutoTitle(id: String): Boolean = onDatabase { db ->
        header(db, id).title == "New session" && meta(db, "auto_title-$id") == "pending"
    }

    suspend fun rearmAutoTitleAfterStop(id: String) = onDatabase { db ->
        db.update("metadata", ContentValues().apply { put("value", "pending") },
            "key=? AND value='eligible'", arrayOf("auto_title-$id"))
    }

    suspend fun clearAutoTitle(id: String) = onDatabase { db ->
        db.delete("metadata", "key=?", arrayOf("auto_title-$id"))
    }

    suspend fun renameIfCurrentTitle(id: String, expected: String, title: String): Boolean = onDatabase { db ->
        require(title.isNotBlank() && title.length <= 80 && title.toByteArray(Charsets.UTF_8).size <= 80)
        db.beginTransaction()
        try {
            val changed = db.update("sessions", ContentValues().apply { put("title", title) },
                "id=? AND title=? AND EXISTS (SELECT 1 FROM metadata WHERE key=? AND value='pending')",
                arrayOf(id, expected, "auto_title-$id")) == 1
            db.delete("metadata", "key=?", arrayOf("auto_title-$id"))
            db.setTransactionSuccessful()
            changed
        } finally { db.endTransaction() }
    }

    suspend fun setPinned(id: String, pinned: Boolean) = onDatabase { db ->
        if (db.update("sessions", ContentValues().apply { put("pinned", if (pinned) 1 else 0) },
                "id=?", arrayOf(id)) != 1) throw IllegalArgumentException("Unknown session")
    }

    internal data class DeletedSessionResult(
        val nextSession: AgentSession,
        val revokedAlarm: AlarmTicket?,
        val deletedMediaPaths: Set<String>,
        val survivingMediaPaths: Set<String>,
    )

    suspend fun delete(id: String): AgentSession = delete(id, liveSessionId = null)

    suspend fun delete(id: String, liveSessionId: String?): AgentSession =
        deleteForCleanup(id) { it == liveSessionId }.nextSession

    internal suspend fun deleteForCleanup(
        id: String,
        isLive: (String) -> Boolean,
    ): DeletedSessionResult = onDatabase { db ->
        val oldGap = runCatching { coverageGaps.marker(id) }.getOrNull()
        var revokedAlarm: AlarmTicket? = null
        var deletedMediaPaths: Set<String> = emptySet()
        var survivingMediaPaths: Set<String> = emptySet()
        db.beginTransaction()
        try {
            deletedMediaPaths = collectSessionMediaPaths(db, id)
            revokedAlarm = AlarmStore.revoke(db, id)
            db.delete("metadata", "key=?", arrayOf("auto_title-$id"))
            db.delete("metadata", "key LIKE ?", arrayOf("presentation-$id/%"))
            db.delete("metadata", "key=?", arrayOf(turnMetricsKey(id)))
            db.delete("metadata", "key=?", arrayOf("plan-posts-$id"))
            db.delete("metadata", "key=?", arrayOf(coverageKey(id)))
            db.delete("metadata", "key=?", arrayOf(prefixAuditKey(id)))
            db.delete("metadata", "key=?", arrayOf(movedKey(id)))
            db.delete("metadata", "key=?", arrayOf("picker-route/$id"))
            db.delete("metadata", "key LIKE ?", arrayOf("return-access/$id/%"))
            db.delete("metadata", "key=?", arrayOf("transcript-anchor-$id"))
            db.delete("metadata", "key=?", arrayOf(trimmedPrefixKey(id)))
            val promptKey = "user-prompt-session/$id"
            val oldPrompt = meta(db, promptKey)
            db.delete("metadata", "key IN (?, ?, ?)",
                arrayOf("prompt-preset/$id", "prompt-preset-open/$id", "prompt-preset-lock/$id"))
            db.delete("metadata", "key=?", arrayOf(promptKey))
            discardUnusedUserPrompt(db, oldPrompt)
            if (db.delete("sessions", "id=?", arrayOf(id)) != 1) throw IllegalArgumentException("Unknown session")
            val next = db.rawQuery("SELECT id FROM sessions WHERE NOT EXISTS " +
                "(SELECT 1 FROM metadata WHERE key=? AND value=sessions.id) ORDER BY updated_at DESC LIMIT 1",
                arrayOf(AlarmStore.TRIAL)).use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: UUID.randomUUID().toString().also {
                insertSession(db, it, "New session", null, false)
                startCoverage(db, it)
                putMeta(db, "prompt-preset-open/$it", "1")
                putMeta(db, "auto_title-$it", "eligible")
            }
            if (activeId(db) == id) setActive(db, next)
            survivingMediaPaths = collectAllSurvivingMediaPaths(db)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        coverageGaps.retire(id, oldGap)
        coverageRevision.update { it + 1 }
        val active = activeId(db)
        DeletedSessionResult(
            nextSession = load(db, active, recover = !isLive(active)),
            revokedAlarm = revokedAlarm,
            deletedMediaPaths = deletedMediaPaths,
            survivingMediaPaths = survivingMediaPaths,
        )
    }

    private fun collectSessionMediaPaths(db: SQLiteDatabase, sessionId: String): Set<String> = buildSet {
        for (table in listOf("events", "active_events", "composer_inbox")) {
            db.rawQuery("SELECT payload FROM $table WHERE session_id=?", arrayOf(sessionId)).use { cursor ->
                while (cursor.moveToNext()) {
                    runCatching { decode(cursor.getString(0)) }.getOrNull()?.let { msg ->
                        addAll(com.kaiser.rivet.chat.SessionMediaCleanup.collectMediaPaths(listOf(msg)))
                    }
                }
            }
        }
    }

    private fun collectAllSurvivingMediaPaths(db: SQLiteDatabase): Set<String> = buildSet {
        for (table in listOf("events", "active_events", "composer_inbox")) {
            db.rawQuery("SELECT payload FROM $table", null).use { cursor ->
                while (cursor.moveToNext()) {
                    runCatching { decode(cursor.getString(0)) }.getOrNull()?.let { msg ->
                        addAll(com.kaiser.rivet.chat.SessionMediaCleanup.collectMediaPaths(listOf(msg)))
                    }
                }
            }
        }
    }

    private fun archiveSessionTerm(id: String): String? {
        if (id.length < 2 || id.any { !it.isLetterOrDigit() && it != '-' }) return null
        val token = id.split('-').filter { part ->
            part.length >= 3 && part.lowercase() !in setOf("and", "or", "not")
        }.maxByOrNull { it.length } ?: return null
        return "session_id:$token"
    }

    suspend fun hasArchiveHistory(id: String, excludeLastUser: Boolean): Boolean = onDatabase { db ->
        indexArchive(db, id)
        val term = archiveSessionTerm(id)
        val query = if (term == null) {
            "SELECT COUNT(DISTINCT CAST(turn AS INTEGER)) FROM archive_fts " +
                "WHERE session_id=? AND source IN ('You','Rivet')"
        } else {
            "SELECT COUNT(DISTINCT CAST(turn AS INTEGER)) FROM archive_fts " +
                "WHERE archive_fts MATCH ? AND session_id=? AND source IN ('You','Rivet')"
        }
        val args = if (term == null) arrayOf(id) else arrayOf(term, id)
        db.rawQuery(query, args).use { it.moveToFirst(); it.getInt(0) > if (excludeLastUser) 1 else 0 }
    }

    suspend fun searchArchive(id: String, queries: List<String>, excludeLastUser: Boolean = false):
        List<ArchiveWindow> = onDatabase { db ->
        val term = archiveSessionTerm(id)
        val expressions = if (term == null) ArchiveRecall.matchQueries(queries)
            else ArchiveRecall.bodyMatchQueries(queries)
        if (expressions.isEmpty()) return@onDatabase emptyList()
        indexArchive(db, id)
        val lastTurn = if (!excludeLastUser) Int.MAX_VALUE else {
            val query = if (term == null) {
                "SELECT COALESCE(MAX(CAST(turn AS INTEGER)),0) FROM archive_fts WHERE session_id=? AND source='You'"
            } else {
                "SELECT COALESCE(MAX(CAST(turn AS INTEGER)),0) FROM archive_fts " +
                    "WHERE archive_fts MATCH ? AND session_id=? AND source='You'"
            }
            val args = if (term == null) arrayOf(id) else arrayOf(term, id)
            db.rawQuery(query, args).use { it.moveToFirst(); it.getInt(0) - 1 }
        }
        data class Hit(val source: String, val sourceId: Long, val turn: Int, val at: Long, val text: String)
        val byPhrase = expressions.map { expression ->
            val query = if (term == null) {
                "SELECT source,CAST(source_id AS INTEGER),CAST(turn AS INTEGER),CAST(happened_at AS INTEGER),body " +
                    "FROM archive_fts WHERE body MATCH ? AND session_id=? AND CAST(turn AS INTEGER)<=? " +
                    "ORDER BY CASE source WHEN 'You' THEN 0 WHEN 'Checkpoint' THEN 2 ELSE 1 END, CAST(turn AS INTEGER) DESC, " +
                    "CAST(happened_at AS INTEGER) DESC, CAST(source_id AS INTEGER) DESC LIMIT 3"
            } else {
                "SELECT source,CAST(source_id AS INTEGER),CAST(turn AS INTEGER),CAST(happened_at AS INTEGER),body " +
                    "FROM archive_fts WHERE archive_fts MATCH ? AND session_id=? AND CAST(turn AS INTEGER)<=? " +
                    "ORDER BY CASE source WHEN 'You' THEN 0 WHEN 'Checkpoint' THEN 2 ELSE 1 END, CAST(turn AS INTEGER) DESC, " +
                    "CAST(happened_at AS INTEGER) DESC, CAST(source_id AS INTEGER) DESC LIMIT 3"
            }
            val matchArg = if (term == null) expression else "$expression $term"
            db.rawQuery(query, arrayOf(matchArg, id, lastTurn.toString())).use { cursor -> buildList {
                while (cursor.moveToNext()) {
                    add(Hit(cursor.getString(0), cursor.getLong(1), cursor.getInt(2), cursor.getLong(3), cursor.getString(4)))
                }
            } }
        }
        val hits = (byPhrase.mapNotNull { it.firstOrNull() } + byPhrase.flatten())
            .distinctBy { it.source to it.sourceId }.take(4)
            .sortedWith(compareBy<Hit> { when (it.source) { "You" -> 0; "Checkpoint" -> 2; else -> 1 } }
                .thenByDescending { it.turn }
                .thenByDescending { it.at }.thenByDescending { it.sourceId })
        hits.map { hit ->
            val query = if (term == null) {
                "SELECT CAST(turn AS INTEGER),source,body,happened_at FROM archive_fts WHERE session_id=? " +
                    "AND source IN ('You','Rivet') AND CAST(turn AS INTEGER) BETWEEN ? AND ? " +
                    "ORDER BY CAST(turn AS INTEGER), CAST(source_id AS INTEGER) LIMIT 20"
            } else {
                "SELECT CAST(turn AS INTEGER),source,body,happened_at FROM archive_fts " +
                    "WHERE archive_fts MATCH ? AND session_id=? AND source IN ('You','Rivet') " +
                    "AND CAST(turn AS INTEGER) BETWEEN ? AND ? " +
                    "ORDER BY CAST(turn AS INTEGER), CAST(source_id AS INTEGER) LIMIT 20"
            }
            val args = if (term == null) {
                arrayOf(id, (hit.turn - 2).toString(), minOf(hit.turn + 2, lastTurn).toString())
            } else {
                arrayOf(term, id, (hit.turn - 2).toString(), minOf(hit.turn + 2, lastTurn).toString())
            }
            val nearby = db.rawQuery(query, args).use { cursor -> buildList {
                while (cursor.moveToNext()) {
                    add(ArchiveRecall.excerpt(cursor.getString(1), cursor.getInt(0),
                        cursor.getLong(3), ArchiveRecall.clip(cursor.getString(2), 260, " …[excerpt clipped]")))
                }
            } }
            ArchiveWindow(hit.source, hit.turn, hit.at, ArchiveRecall.sentence(hit.text, queries), nearby)
        }
    }

    private fun indexArchive(db: SQLiteDatabase, id: String) {
        db.beginTransaction()
        try {
            val term = archiveSessionTerm(id)
            val last = if (term == null) {
                db.rawQuery(
                    "SELECT COALESCE(MAX(CAST(source_id AS INTEGER)),0),COALESCE(MAX(CAST(turn AS INTEGER)),0) " +
                        "FROM archive_fts WHERE session_id=? AND source IN ('You','Rivet','Tool')", arrayOf(id),
                ).use { it.moveToFirst(); it.getLong(0) to it.getInt(1) }
            } else {
                db.rawQuery(
                    "SELECT COALESCE(MAX(CAST(source_id AS INTEGER)),0),COALESCE(MAX(CAST(turn AS INTEGER)),0) " +
                        "FROM archive_fts WHERE archive_fts MATCH ? AND session_id=? " +
                        "AND source IN ('You','Rivet','Tool')", arrayOf(term, id),
                ).use { it.moveToFirst(); it.getLong(0) to it.getInt(1) }
            }
            var turn = last.second
            db.rawQuery("SELECT id,payload,created_at FROM events WHERE session_id=? AND id>? ORDER BY id",
                arrayOf(id, last.first.toString())).use { cursor ->
                while (cursor.moveToNext()) {
                    val message = decode(cursor.getString(1))
                    if (message.internalContext != null) continue
                    val (source, body) = when (message.role) {
                        AgentRole.User -> {
                            if (!message.isHumanUserTurn) continue
                            turn++
                            "You" to message.text
                        }
                        AgentRole.Assistant -> "Rivet" to message.text
                        AgentRole.Tool -> "Tool" to message.toolResults.joinToString("\n") {
                            AgentContext.redact("${it.name}: ${it.content}")
                        }
                        AgentRole.Context -> continue
                    }
                    if (body.isNotBlank()) insertArchive(db, id, source, cursor.getLong(0), turn, cursor.getLong(2), body)
                }
            }
            val compactions = if (term == null) {
                db.rawQuery("SELECT id,through_event_id,summary,created_at FROM compactions WHERE session_id=? " +
                    "AND id > COALESCE((SELECT MAX(CAST(source_id AS INTEGER)) FROM archive_fts " +
                    "WHERE session_id=? AND source='Checkpoint'),0) ORDER BY id", arrayOf(id, id))
            } else {
                db.rawQuery("SELECT id,through_event_id,summary,created_at FROM compactions WHERE session_id=? " +
                    "AND id > COALESCE((SELECT MAX(CAST(source_id AS INTEGER)) FROM archive_fts " +
                    "WHERE archive_fts MATCH ? AND session_id=? AND source='Checkpoint'),0) ORDER BY id",
                    arrayOf(id, term, id))
            }
            compactions.use { cursor ->
                while (cursor.moveToNext()) {
                    val through = cursor.getLong(1)
                    val endTurn = if (term == null) {
                        db.rawQuery(
                            "SELECT COALESCE(MAX(CAST(turn AS INTEGER)),0) FROM archive_fts WHERE session_id=? " +
                                "AND source='You' AND CAST(source_id AS INTEGER)<=?",
                            arrayOf(id, through.toString()),
                        ).use { it.moveToFirst(); it.getInt(0) }
                    } else {
                        db.rawQuery(
                            "SELECT COALESCE(MAX(CAST(turn AS INTEGER)),0) FROM archive_fts " +
                                "WHERE archive_fts MATCH ? AND session_id=? " +
                                "AND source='You' AND CAST(source_id AS INTEGER)<=?",
                            arrayOf(term, id, through.toString()),
                        ).use { it.moveToFirst(); it.getInt(0) }
                    }
                    val summary = cursor.getString(2)
                    insertArchive(db, id, "Checkpoint", cursor.getLong(0), endTurn, cursor.getLong(3),
                        TaskCheckpoint.parse(summary)?.modelText() ?: summary)
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun insertArchive(db: SQLiteDatabase, id: String, source: String, sourceId: Long,
                              turn: Int, at: Long, body: String) {
        db.execSQL("INSERT INTO archive_fts(session_id,source,source_id,turn,happened_at,body) VALUES(?,?,?,?,?,?)",
            arrayOf(id, source, sourceId, turn, at, body))
    }

    suspend fun archiveTail(id: String): String = onDatabase { db ->
        db.rawQuery("SELECT excerpt FROM archive_pins WHERE session_id=? ORDER BY id DESC LIMIT 8", arrayOf(id))
            .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
            .asReversed().joinToString("\n").let { if (it.isBlank()) "" else ArchiveRecall.historical(it) }
    }

    suspend fun pinArchive(id: String, windows: List<ArchiveWindow>) = onDatabase { db ->
        windows.forEach { window ->
            val line = ArchiveRecall.excerpt(window.source, window.turn, window.atMillis, window.match)
            if (window.match.isNotBlank()) db.execSQL(
                "INSERT OR IGNORE INTO archive_pins(session_id,excerpt) VALUES(?,?)", arrayOf(id, line))
        }
    }

    internal suspend fun presentedHash(id: String, path: String): String? =
        onDatabase { db -> meta(db, "presentation-$id/$path") }

    private fun recordPresentedFiles(db: SQLiteDatabase, id: String, messages: List<AgentMessage>, index: Int) {
        for (file in messages.recordedPresentationsAt(index)) {
            val key = "presentation-$id/${file.path}"
            if (file.sha256 != null) putMeta(db, key, file.sha256)
            else db.delete("metadata", "key=?", arrayOf(key))
        }
    }

    suspend fun recent(id: String, limit: Int = TRANSCRIPT_PAGE_SIZE): List<AgentMessage> = onDatabase { db ->
        require(limit in 1..500)
        buildList {
            scanTranscript(db, id, Long.MAX_VALUE) { _, message ->
                add(message)
                size < limit
            }
            reverse()
        }
    }

    internal suspend fun transcriptBefore(id: String, cursor: Long = Long.MAX_VALUE): TranscriptPage = onDatabase { db ->
        var older: Long? = null
        var latest = 0L
        var first = 0L
        var atBoundary = false
        val messages = buildList {
            scanTranscript(db, id, cursor) { eventId, message ->
                if (atBoundary) {
                    older = first
                    false
                } else {
                    if (isEmpty()) latest = eventId
                    first = eventId
                    add(message)
                    // Never orphan a turn's tools or separate a pinned prompt from its own history.
                    atBoundary = size >= TRANSCRIPT_PAGE_SIZE && message.isComposerPrompt()
                    true
                }
            }
            reverse()
        }
        val beforeOpen = if (cursor == Long.MAX_VALUE && older != null) {
            // Session events are written by AgentMessage's serializer (role is the leading field).
            db.rawQuery("SELECT COUNT(*) FROM events WHERE session_id=? AND id<? " +
                "AND payload GLOB '{\"role\":\"user\"*' AND instr(payload, '\"internalContext\":')=0",
                arrayOf(id, first.toString())).use { it.moveToFirst(); it.getInt(0) }
        } else 0
        TranscriptPage(messages, older, latest, beforeOpen)
    }

    internal suspend fun compactionNoticesSince(id: String, after: Long): List<Pair<Long, AgentMessage>> = onDatabase { db ->
        db.rawQuery("SELECT id,payload FROM events WHERE session_id=? AND id>? " +
            "AND payload GLOB '{\"role\":\"context\"*' ORDER BY id", arrayOf(id, after.toString())).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val message = decode(cursor.getString(1))
                    if (message.internalContext?.kind == CompactionNotice.KIND && message.isTranscriptEvent())
                        add(cursor.getLong(0) to message)
                }
            }
        }
    }

    private inline fun scanTranscript(
        db: SQLiteDatabase, id: String, before: Long, next: (Long, AgentMessage) -> Boolean,
    ) {
        var boundary = before
        while (true) {
            var count = 0
            db.rawQuery("SELECT id,payload FROM events WHERE session_id=? AND id<? ORDER BY id DESC LIMIT 64",
                arrayOf(id, boundary.toString())).use { cursor ->
                while (cursor.moveToNext()) {
                    count++
                    boundary = cursor.getLong(0)
                    val message = decode(cursor.getString(1))
                    if (message.isTranscriptEvent() && !next(boundary, message)) return
                }
            }
            if (count < 64) return
        }
    }

    override suspend fun compact(expected: List<AgentMessage>, retained: List<AgentMessage>, summary: String,
                        attempt: ContextAttempt?,
                        expectedSessionId: String?, summaryCoversRemoved: Boolean): List<AgentMessage> = onDatabase { db ->
        val id = expectedSessionId ?: activeId(db)
        val target = header(db, id)
        val bytes = summary.toByteArray(Charsets.UTF_8).size
        require(bytes <= MAX_SUMMARY_BYTES)
        val oldSummary = this.summary(db, id)
        require(retained != expected || summary != oldSummary)
        // Validate and hash against the *whole* active generation, but never rebuild a
        // scoped projection from the old project's snapshots or the chat-wide summary.
        val moved = target.workspaceId?.takeIf {
            MovedProjectHistory.boundary(expected, it) >= 0 || meta(db, movedKey(id)) != null
        }?.let(::MovedProjectHistory)
        val source = moved?.view(expected) ?: expected
        if (moved != null) require(source.isNotEmpty())
        require(validProjection(source, retained))
        val next = ProjectContext.projection(source, retained, summary, target.workspaceId)
        val projected = if (moved == null) next else listOf(moved.fence()) + next
        require(AgentContext.validGroups(projected))
        val activeHash = hashMessages(projected)
        val summaryHash = hash(summary)
        db.beginTransaction()
        try {
            if (activeMessages(db, id) != expected) throw IllegalStateException("Active context changed")
            val through = db.rawQuery("SELECT MAX(id) FROM events WHERE session_id=?", arrayOf(id)).use {
                it.moveToFirst(); if (it.isNull(0)) 0L else it.getLong(0)
            }
            // The mixed archive is not available to the model. Keep its rows for
            // the user; a summary of one segment is not a summary of a chat prefix.
            if (moved == null && summaryCoversRemoved && summary.isNotBlank() && summary != oldSummary) {
                markSummarizedPrefix(db, id, expected, retained)
            }
            val prefixHash = canonicalPrefixHash(db, id, through)
            val compactionId = db.insertOrThrow("compactions", null, ContentValues().apply {
                put("session_id", id); put("through_event_id", through)
                put("summary", summary); put("before_count", expected.size)
                put("after_count", projected.size); put("created_at", System.currentTimeMillis())
                put("prefix_hash", prefixHash); put("active_hash", activeHash)
                put("summary_hash", summaryHash)
            })
            attempt?.afterTokens?.let {
                insertTranscriptNotice(db, id, InternalContext.compactionNotice(header(db, id).workspaceId, it))
            }
            db.delete("active_events", "session_id=?", arrayOf(id))
            projected.forEach { message ->
                db.insertOrThrow("active_events", null, ContentValues().apply {
                    put("session_id", id)
                    put("payload", json.encodeToString(AgentMessage.serializer(), message))
                })
            }
            db.execSQL("UPDATE sessions SET summary=?, active_generation=active_generation+1 WHERE id=?", arrayOf(summary, id))
            db.delete("metadata", "key=?", arrayOf(trimmedPrefixKey(id)))
            trimCompactedHistory(db, id)
            if (attempt != null) insertContextAttempt(db, id, through, compactionId, attempt,
                AgentContext.serializedBytes(expected), AgentContext.serializedBytes(projected),
                summary.toByteArray(Charsets.UTF_8).size)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        projected
    }

    override suspend fun recordContextFailure(sessionId: String, attempt: ContextAttempt) {
        onDatabase { db ->
            require(attempt.failure != null)
            val through = db.rawQuery("SELECT MAX(id) FROM events WHERE session_id=?", arrayOf(sessionId)).use {
                it.moveToFirst(); if (it.isNull(0)) 0L else it.getLong(0)
            }
            db.beginTransaction()
            try {
                insertContextAttempt(db, sessionId, through, null, attempt, null, null, null)
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

    private fun insertContextAttempt(db: SQLiteDatabase, sessionId: String, through: Long,
                                     compactionId: Long?, attempt: ContextAttempt,
                                     beforeBytes: Int?, afterBytes: Int?, summaryBytes: Int?) {
        db.insertOrThrow("context_attempts", null, ContentValues().apply {
            put("session_id", sessionId); put("through_event_id", through)
            put("compaction_id", compactionId); put("reason", attempt.reason.take(40))
            put("estimate_source", attempt.estimateSource.take(20))
            put("before_tokens", attempt.beforeTokens); put("after_tokens", attempt.afterTokens)
            put("before_bytes", beforeBytes); put("after_bytes", afterBytes)
            put("summary_bytes", summaryBytes); put("provider_id", attempt.providerId.take(100))
            put("model", attempt.model.take(200))
            put("outcome", if (attempt.failure == null) "compacted" else "failed")
            put("failure_code", attempt.failure?.take(80))
            put("created_at", System.currentTimeMillis())
        })
        db.execSQL("DELETE FROM context_attempts WHERE session_id=? AND id NOT IN " +
            "(SELECT id FROM context_attempts WHERE session_id=? ORDER BY id DESC LIMIT 64)",
            arrayOf(sessionId, sessionId))
    }

    suspend fun fullEventCount(id: String): Int = onDatabase { db ->
        db.rawQuery("SELECT COUNT(*) FROM events WHERE session_id=?", arrayOf(id)).use {
            it.moveToFirst(); it.getInt(0)
        }
    }

    override suspend fun recordUsage(sessionId: String, turnId: String, providerId: String, model: String,
                            usage: AgentUsage?, requestMessages: List<AgentMessage>,
                            system: String, tools: List<AgentToolDefinition>,
                            endpoint: String, providerType: ProviderType?,
                            reasoning: ReasoningLevel) = recordUsageRow(
        sessionId, turnId, providerId, model, usage, requestMessages, system, tools, endpoint,
        providerType, reasoning, replayReasoning = true, keepAnchor = true)

    /** The main chat estimates from the live request; nothing reads its stored anchor fields. */
    internal suspend fun recordUsageWithoutAnchor(sessionId: String, turnId: String, providerId: String,
                            model: String, usage: AgentUsage?, requestMessages: List<AgentMessage>,
                            system: String, tools: List<AgentToolDefinition>,
                            endpoint: String, providerType: ProviderType?,
                            reasoning: ReasoningLevel, replayReasoning: Boolean = true) = recordUsageRow(
        sessionId, turnId, providerId, model, usage, requestMessages, system, tools, endpoint,
        providerType, reasoning, replayReasoning, keepAnchor = false)

    private fun isConversationTurn(turnId: String): Boolean =
        !turnId.startsWith("title-") && !turnId.startsWith("worker-") &&
            !turnId.startsWith("archive-") && !turnId.startsWith("compaction-") &&
            !turnId.startsWith("lessons-consolidation-")

    private fun prefixAuditKey(id: String) = "prefix-audit-$id"

    private suspend fun recordUsageRow(sessionId: String, turnId: String, providerId: String, model: String,
                            usage: AgentUsage?, requestMessages: List<AgentMessage>,
                            system: String, tools: List<AgentToolDefinition>,
                            endpoint: String, providerType: ProviderType?,
                            reasoning: ReasoningLevel, replayReasoning: Boolean = true,
                            keepAnchor: Boolean) {
        onDatabase { db ->
            val generation = db.rawQuery("SELECT active_generation FROM sessions WHERE id=?", arrayOf(sessionId)).use {
                if (!it.moveToFirst()) throw IllegalArgumentException("Unknown session")
                it.getInt(0)
            }
            val contextInput = usage?.let { if (providerType == null) it.inputTokens else it.contextInputTokens(providerType) }
            val cacheRead = usage?.cacheReadTokens
            val uncached = if (contextInput != null && cacheRead != null && cacheRead in 0..contextInput) {
                contextInput - cacheRead
            } else null
            val audit = if (isConversationTurn(turnId)) {
                val key = prefixAuditKey(sessionId)
                val previous = PrefixAudit.decode(meta(db, key))
                val (result, state) = PrefixAudit.evaluate(previous, providerId, model, requestMessages,
                    system, tools, endpoint, reasoning, replayReasoning)
                putMeta(db, key, PrefixAudit.encode(state))
                result
            } else null
            db.insertOrThrow("usage", null, ContentValues().apply {
                put("session_id", sessionId); put("turn_id", turnId)
                put("provider_id", providerId); put("model", model)
                put("source", if (contextInput != null) "reported" else "unknown")
                put("input_tokens", usage?.inputTokens); put("output_tokens", usage?.outputTokens)
                put("cache_read_tokens", usage?.cacheReadTokens)
                put("cache_creation_tokens", usage?.cacheCreationTokens)
                put("context_input_tokens", contextInput)
                // NULL identifies rows predating this column. A new unpaired response is not legacy evidence.
                put("recorded_cache_input", usage?.recordedCacheInput(providerType) ?: -1L)
                put("reasoning_tokens", usage?.reasoningTokens)
                put("total_tokens", usage?.totalTokens)
                put("uncached_input_tokens", uncached)
                put("request_prefix_hash", audit?.hash)
                put("prefix_changed", audit?.let { if (it.changed) 1 else 0 })
                put("prefix_change", audit?.change)
                put("base_count", requestMessages.size)
                if (keepAnchor) {
                    put("base_prefix_hash", hashMessages(requestMessages))
                    if (contextInput != null && !turnId.startsWith("title-") && !turnId.startsWith("compaction-")) {
                        put("base_estimated_tokens", ContextBudget.estimateRequestTokens(
                            AgentRequest(model, requestMessages, system, reasoning, tools)))
                    }
                    put("system_hash", requestEnvironmentHash(endpoint, system, tools, reasoning))
                }
                put("active_generation", generation)
                put("created_at", System.currentTimeMillis())
            })
        }
        coverageRevision.update { it + 1 }
    }

    private data class UsageAnchor(val input: Long, val count: Int, val prefixHash: String?,
                                   val environmentHash: String, val generation: Int)

    override suspend fun contextEstimate(sessionId: String, providerId: String, model: String,
                                messages: List<AgentMessage>, system: String,
                                tools: List<AgentToolDefinition>,
                                endpoint: String, reasoning: ReasoningLevel): ContextEstimate = onDatabase { db ->
        val generation = db.rawQuery("SELECT active_generation FROM sessions WHERE id=?", arrayOf(sessionId)).use {
            if (!it.moveToFirst()) throw IllegalArgumentException("Unknown session")
            it.getInt(0)
        }
        val request = AgentRequest(model, messages, system, reasoning, tools)
        val estimated = ContextBudget.estimateRequestTokens(request)
        val anchor = db.rawQuery("SELECT context_input_tokens,base_count,base_prefix_hash,system_hash,active_generation " +
            "FROM usage WHERE session_id=? AND provider_id=? AND model=? AND source='reported' " +
            "AND context_input_tokens > 0 AND turn_id NOT LIKE 'compaction-%' AND turn_id NOT LIKE 'title-%' " +
            "AND turn_id NOT LIKE 'worker-%' AND turn_id NOT LIKE 'lessons-consolidation-%' " +
            "ORDER BY id DESC LIMIT 1", arrayOf(sessionId, providerId, model)).use { cursor ->
            if (!cursor.moveToFirst()) null else UsageAnchor(cursor.getLong(0), cursor.getInt(1),
                if (cursor.isNull(2)) null else cursor.getString(2), cursor.getString(3), cursor.getInt(4))
        }
        if (anchor != null) {
            if (anchor.generation == generation &&
                anchor.environmentHash == requestEnvironmentHash(endpoint, system, tools, reasoning) &&
                anchor.count in 1..messages.size &&
                anchor.prefixHash == hashMessages(messages.take(anchor.count))) {
                if (anchor.count == messages.size) return@onDatabase ContextEstimate(anchor.input, "reported")
                val base = ContextBudget.estimateRequestTokens(request.copy(messages = messages.take(anchor.count)))
                val delta = (estimated - base).coerceAtLeast(0)
                if (anchor.input <= Long.MAX_VALUE - delta) {
                    return@onDatabase ContextEstimate(anchor.input + delta, "estimated")
                }
            }
        }
        ContextEstimate(estimated, "estimated")
    }

    suspend fun contextMeterTokens(sessionId: String, providerId: String, endpoint: String,
                                   request: AgentRequest): Long = onDatabase { db ->
        val estimated = ContextBudget.estimateRequestTokens(request)
        val environment = requestEnvironmentHash(endpoint, request.system, request.tools, request.reasoning)
        db.rawQuery(
            """
            SELECT context_input_tokens,base_estimated_tokens FROM usage
            WHERE session_id=? AND provider_id=? AND model=? AND system_hash=? AND source='reported'
              AND context_input_tokens > 0 AND base_estimated_tokens IS NOT NULL
              AND turn_id NOT LIKE 'compaction-%' AND turn_id NOT LIKE 'title-%' AND turn_id NOT LIKE 'worker-%'
            ORDER BY id DESC LIMIT 1
            """.trimIndent(),
            arrayOf(sessionId, providerId, request.model, environment),
        ).use { cursor ->
            if (cursor.moveToFirst()) repriceContextUsage(cursor.getLong(0), cursor.getLong(1), estimated)
            else estimated
        }
    }

    // Invalidate, don't cache a previous chat’s percentage. The foreground chat and
    // background workers share the registry's store. Only an active collector does a
    // local read. A pending or unsupported attempt invalidates the whole-session claim.
    private val coverageRevision = MutableStateFlow(0L)

    private fun reading(db: SQLiteDatabase, id: String): ChatCacheReading? {
        val receipt = coverage(db, id)
        val gap = coverageGaps.marker(id) != null
        val pending = (receipt?.pendingCount ?: 0) != 0
        val pair = (receipt?.readInputPair ?: receipt?.takeIf { pending }?.settledReadInputPair)
            ?.takeUnless { gap }
        pair?.let { (read, input) ->
            cachePercent(read, input)?.let { return ChatCacheReading(it, recordedOnly = false) }
        }
        if (receipt == null && meta(db, coverageKey(id)) != null) return null
        // Missing or invalid provider cache data makes the latest ratio unknown. A failed
        // connection or an undocumented route cannot certify a live ratio, but it also did
        // not report missing cache data: keep the recorded history visible and labelled.
        if (receipt?.gaps == 0L && ((receipt.missing > 0) || (receipt.invalid > 0))) return null
        // A pending attempt must not blank a previously recorded ratio either.
        return db.recordedCachePair(id)?.let { (read, input) ->
            cachePercent(read, input)?.let { ChatCacheReading(it, recordedOnly = true) }
        }
    }

    internal fun cacheReading(id: String) = coverageRevision.map {
        usageRead { reading(it, id) }
    }.distinctUntilChanged()

    internal fun cacheDisplay(id: String) = coverageRevision.map {
        usageRead {
            val session = reading(it, id)
            val history = it.reportedChatUsage(id, earlierMissing = false)
            ChatCacheDisplay(session, history.lastTurnCachePercent)
        } ?: ChatCacheDisplay(null)
    }.distinctUntilChanged()

    internal fun chatUsage(id: String) = coverageRevision.map {
        usageRead {
            val receipt = coverage(it, id)
            it.reportedChatUsage(id, earlierMissing = receipt == null || receipt.gaps != 0L ||
                coverageGaps.marker(id) != null)
        }
    }.distinctUntilChanged()

    private suspend fun <T> usageRead(block: (SQLiteDatabase) -> T): T? = try {
        onDatabase { block(it) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun coverageKey(id: String) = "cache-posts-$id"

    private fun startCoverage(db: SQLiteDatabase, id: String, legacy: Boolean = false) {
        val initial = SessionCacheCoverage(gaps = if (legacy) 1 else 0)
        putMeta(db, coverageKey(id), initial.encode(id))
    }

    private fun coverage(db: SQLiteDatabase, id: String): SessionCacheCoverage? =
        db.rawQuery("SELECT m.value FROM metadata m JOIN sessions s ON s.id=? WHERE m.key=?",
            arrayOf(id, coverageKey(id))).use { cursor ->
            if (cursor.moveToFirst()) SessionCacheCoverage.decode(id, cursor.getString(0)) else null
        }

    private suspend fun <T> changeCoverage(
        id: String, change: (SessionCacheCoverage) -> Pair<SessionCacheCoverage, T>,
    ): T? = onDatabase { db ->
        db.beginTransaction()
        try {
            val current = coverage(db, id) ?: return@onDatabase null
            val (next, result) = change(current)
            if (next !== current) {
                val values = ContentValues().apply { put("value", next.encode(id)) }
                check(db.update("metadata", values, "key=?", arrayOf(coverageKey(id))) == 1)
            }
            db.setTransactionSuccessful()
            result
        } finally {
            db.endTransaction()
        }
    }

    private val coverageGaps = CacheGapMarkers(context)

    internal suspend fun beginCacheAttempt(sessionId: String): CacheAttemptToken? = try {
        changeCoverage(sessionId) { it.begin(sessionId) }
    } catch (failure: Exception) {
        coverageGaps.mark(sessionId)
        if (failure is CancellationException) throw failure
        null
    } finally {
        coverageRevision.update { it + 1 }
    }

    internal suspend fun finishCacheAttempt(
        token: CacheAttemptToken, posts: Int, status: Int?, observation: CacheObservation?,
    ) {
        try {
            changeCoverage(token.sessionId) { it.finish(token, posts, status, observation) to Unit }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The pending attempt still blocks proof if completion didn't commit.
        } finally {
            coverageRevision.update { it + 1 }
        }
    }

    internal suspend fun cacheCoverage(sessionId: String): SessionCacheCoverage? = try {
        onDatabase { db ->
            if (coverageGaps.marker(sessionId) != null) null else coverage(db, sessionId)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun planUsage(db: SQLiteDatabase, id: String): PlanUsage? =
        meta(db, "plan-posts-$id")?.let { json.decodeFromString(PlanUsage.serializer(), it) }

    internal suspend fun recordPlanReceipt(id: String, receipt: PlanReceipt, worker: Boolean) = onDatabase { db ->
        db.beginTransaction()
        try {
            header(db, id)
            val next = (planUsage(db, id) ?: PlanUsage()).add(receipt, worker)
            putMeta(db, "plan-posts-$id", json.encodeToString(PlanUsage.serializer(), next))
            db.setTransactionSuccessful()
            next
        } finally {
            db.endTransaction()
        }
    }

    suspend fun usage(sessionId: String): SessionUsage = onDatabase { db ->
        val sums = usageSums(db, sessionId)
        val latest = db.rawQuery("SELECT $usageFields,source,turn_id FROM usage WHERE session_id=? " +
            "AND turn_id NOT LIKE 'worker-%' AND turn_id NOT LIKE 'lessons-consolidation-%' ORDER BY id DESC LIMIT 1",
            arrayOf(sessionId)).use { cursor ->
            if (cursor.moveToFirst()) Triple(usageFrom { cursor.longOrNull(it) }, cursor.getString(6), cursor.getString(7))
            else Triple(null, null, null)
        }
        SessionUsage(
            reportedInputTokens = sums[0],
            reportedOutputTokens = sums[1],
            cacheReadTokens = sums[2],
            cacheCreationTokens = sums[3],
            reasoningTokens = sums[4],
            totalTokens = sums[5],
            contextInputTokens = sums[6],
            reportedRequests = sums.countAt(7),
            unknownRequests = sums.countAt(8),
            titleRequests = sums.countAt(9),
            compactionRequests = sums.countAt(10),
            compactionUnknownRequests = sums.countAt(11),
            compaction = usageFrom { sums[12 + it] },
            latestUsage = latest.first,
            latestInputTokens = latest.first?.inputTokens,
            latestSource = latest.second,
            latestIsCompaction = latest.third?.startsWith("compaction-") == true,
            latestIsTitle = latest.third?.startsWith("title-") == true,
            plan = runCatching { planUsage(db, sessionId) }.getOrNull(),
        ).also { it.turns = db.turnCacheAudits(sessionId) }
    }

    private suspend fun <T> onDatabase(block: suspend (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
        lock.withLock {
            val db = database.writableDatabase
            if (!initialized) {
                migrate(db)
                initialized = true
            }
            val result = block(db)
            runCatching { warnAboutStorage(db) }
            result
        }
    }

    private suspend fun migrate(db: SQLiteDatabase) {
        if (meta(db, "legacy_migrated") != null) return
        val legacy = AgentSessionStore(context).load()
        val workspaceId = WorkspaceSelection(context).currentIdentity()
        val id = UUID.randomUUID().toString()
        db.beginTransaction()
        try {
            if (meta(db, "legacy_migrated") == null) {
                insertSession(db, id, "Previous conversation", workspaceId, legacy.interrupted)
                startCoverage(db, id, legacy = legacy.messages.isNotEmpty() || legacy.interrupted)
                canonicalToolRows(legacy.messages, recoverMissing = InterruptedTurnRecovery::pendingResult).forEach { message ->
                    val payload = json.encodeToString(AgentMessage.serializer(), message)
                    db.insertOrThrow("events", null, ContentValues().apply {
                        put("session_id", id)
                        put("payload", payload)
                    })
                    db.insertOrThrow("active_events", null, ContentValues().apply {
                        put("session_id", id); put("payload", payload)
                    })
                }
                putMeta(db, "active_session", id)
                putMeta(db, "legacy_migrated", "1")
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun activeId(db: SQLiteDatabase): String =
        meta(db, "active_session") ?: throw IllegalStateException("No active session")

    private fun activeMessages(db: SQLiteDatabase, id: String): List<AgentMessage> =
        db.rawQuery("SELECT payload FROM active_events WHERE session_id=? ORDER BY id", arrayOf(id)).use { cursor ->
            buildList { while (cursor.moveToNext()) add(decode(cursor.getString(0))) }
        }

    private fun hasPendingToolCall(last: AgentMessage?): Boolean =
        InterruptedTurnRecovery.hasPendingToolCall(last)

    private fun hasUnfinishedTurn(messages: List<AgentMessage>): Boolean =
        InterruptedTurnRecovery.hasUnfinishedTurn(messages)

    private fun recoverInterrupted(db: SQLiteDatabase, id: String, interrupted: Boolean,
                                   active: List<AgentMessage>): List<AgentMessage> {
        if (!interrupted) {
            db.execSQL("UPDATE sessions SET interrupted=0 WHERE id=? AND interrupted!=0", arrayOf(id))
            return active
        }
        val result = InterruptedTurnRecovery.pendingResult(active) ?: run {
            db.execSQL("UPDATE sessions SET interrupted=1 WHERE id=? AND interrupted!=1", arrayOf(id))
            return active
        }
        val payload = json.encodeToString(AgentMessage.serializer(), result)
        db.insertOrThrow("events", null, ContentValues().apply {
            put("session_id", id); put("payload", payload)
        })
        db.insertOrThrow("active_events", null, ContentValues().apply {
            put("session_id", id); put("payload", payload)
        })
        db.execSQL("UPDATE sessions SET interrupted=1, active_generation=active_generation+1, updated_at=? WHERE id=?",
            arrayOf(System.currentTimeMillis(), id))
        return active + result
    }

    private fun summary(db: SQLiteDatabase, id: String): String =
        db.rawQuery("SELECT summary FROM sessions WHERE id=?", arrayOf(id)).use {
            if (!it.moveToFirst()) throw IllegalArgumentException("Unknown session")
            it.getString(0)
        }

    private fun decode(payload: String): AgentMessage =
        json.decodeFromString(AgentMessage.serializer(), payload)

    private fun requestEnvironmentHash(endpoint: String, system: String,
                                       tools: List<AgentToolDefinition>, reasoning: ReasoningLevel): String = hash(buildString {
        fun part(value: String) { append(value.length).append(':').append(value) }
        part(endpoint)
        part(reasoning.name)
        part(system)
        append(tools.size).append(':')
        tools.forEach { tool ->
            part(tool.name)
            part(tool.description)
            part(tool.parameters.toString())
        }
    })

    private fun hashMessages(messages: List<AgentMessage>): String =
        hash(json.encodeToString(ListSerializer(AgentMessage.serializer()), messages))

    private fun canonicalPrefixHash(db: SQLiteDatabase, id: String, through: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
        db.rawQuery("SELECT id,payload FROM events WHERE session_id=? AND id<=? ORDER BY id",
            arrayOf(id, through.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                val payload = cursor.getString(1).toByteArray(Charsets.UTF_8)
                digest.update(ByteBuffer.allocate(12).putLong(cursor.getLong(0)).putInt(payload.size).array())
                digest.update(payload)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private data class Boundary(
        val rowId: Long,
        val through: Long,
        val afterCount: Int,
        val summary: String,
        val prefixHash: String?,
        val activeHash: String?,
        val summaryHash: String?,
    )

    private fun markSummarizedPrefix(
        db: SQLiteDatabase, id: String, expected: List<AgentMessage>, retained: List<AgentMessage>,
    ) {
        val source = expected.filter { it.role != AgentRole.Context }
        val firstKept = retained.firstOrNull { it.role != AgentRole.Context }
        val currentTurn = source.indexOfLast { it.isHumanUserTurn }
        val end = minOf(currentTurn, if (firstKept == null) source.size else
            source.indexOfFirst { InterruptedTurnRecovery.sameOrPruned(it, firstKept) })
        if (end <= 0 || source.take(end).none { it.role == AgentRole.Assistant || it.role == AgentRole.Tool }) return

        // Active history can be an edited subsequence of the transcript. Equal payloads are not row IDs.
        fun match(backwards: Boolean): LongArray? {
            val rows = LongArray(source.size)
            var i = if (backwards) source.lastIndex else 0
            val order = if (backwards) "DESC" else "ASC"
            db.rawQuery("SELECT id,payload FROM events WHERE session_id=? ORDER BY id $order", arrayOf(id)).use { c ->
                while (i in source.indices && c.moveToNext()) {
                    val raw = decode(c.getString(1))
                    if (!InterruptedTurnRecovery.sameOrPruned(raw, source[i])) continue
                    // A summary of a pruned tool result does not cover its original body.
                    if (i < end && raw != source[i]) return null
                    rows[i] = c.getLong(0)
                    i += if (backwards) -1 else 1
                }
            }
            return rows.takeUnless { i in source.indices }
        }

        val first = match(backwards = false) ?: return
        val last = match(backwards = true) ?: return
        if (!first.contentEquals(last)) return
        db.compileStatement("UPDATE events SET summary_covered=1 WHERE id=?").use { mark ->
            for (i in 0 until end) {
                if (source[i].role != AgentRole.Assistant && source[i].role != AgentRole.Tool) continue
                mark.bindLong(1, first[i])
                mark.executeUpdateDelete()
            }
        }
    }

    private fun trimCompactedHistory(db: SQLiteDatabase, id: String) {
        if (maxEventsPerSession <= 0) return
        val pending = db.rawQuery("SELECT 1 FROM events WHERE session_id=? AND summary_covered=1 LIMIT 1",
            arrayOf(id)).use { it.moveToFirst() }
        if (!pending) return
        val total = db.rawQuery("SELECT COUNT(*) FROM events WHERE session_id=?", arrayOf(id)).use {
            it.moveToFirst(); it.getInt(0)
        }
        if (total <= maxEventsPerSession) return

        db.beginTransaction()
        try {
            val through = db.rawQuery("SELECT through_event_id FROM compactions WHERE session_id=? ORDER BY id DESC LIMIT 1",
                arrayOf(id)).use { if (it.moveToFirst()) it.getLong(0) else null }
            if (through != null && db.delete("events", "session_id=? AND summary_covered=1 AND id<=?",
                    arrayOf(id, through.toString())) > 0) {
                // Replay still starts at the checkpoint, not at the last row we could discard.
                db.execSQL("UPDATE compactions SET prefix_hash=? WHERE id=(SELECT MAX(id) FROM compactions WHERE session_id=?)",
                    arrayOf(canonicalPrefixHash(db, id, through), id))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun warnAboutStorage(db: SQLiteDatabase) {
        if (maxDatabaseBytes <= 0L || databaseFile.length() <= maxDatabaseBytes) {
            mutableStorageAdvisory.value = null
            return
        }
        fun pages(pragma: String) = db.rawQuery(pragma, null).use {
            it.moveToFirst()
            it.getLong(0)
        }
        val usedBytes = (pages("PRAGMA page_count") - pages("PRAGMA freelist_count")) *
            pages("PRAGMA page_size")
        val warning = if (usedBytes > maxDatabaseBytes)
            "Conversation storage is large. Delete conversations you no longer need in History." else null
        val previous = mutableStorageAdvisory.value
        mutableStorageAdvisory.value = warning
        if (warning != null && warning != previous) onNotice(warning)
    }

    private fun validateProjection(db: SQLiteDatabase, id: String) {
        val boundary = db.rawQuery("SELECT id,through_event_id,after_count,summary,prefix_hash," +
            "active_hash,summary_hash FROM compactions WHERE session_id=? ORDER BY id DESC LIMIT 1",
            arrayOf(id)).use { cursor ->
            if (!cursor.moveToFirst()) null else Boundary(cursor.getLong(0), cursor.getLong(1),
                cursor.getInt(2), cursor.getString(3),
                if (cursor.isNull(4)) null else cursor.getString(4),
                if (cursor.isNull(5)) null else cursor.getString(5),
                if (cursor.isNull(6)) null else cursor.getString(6))
        } ?: return
        val active = activeMessages(db, id)
        val currentSummary = summary(db, id)
        val oldestEvent = db.rawQuery("SELECT MIN(id) FROM events WHERE session_id=?", arrayOf(id)).use {
            it.moveToFirst(); if (it.isNull(0)) null else it.getLong(0)
        }
        val trimmedPrefix = meta(db, trimmedPrefixKey(id)) != null ||
            (oldestEvent != null && oldestEvent > boundary.through)
        val shapeValid = boundary.afterCount in 0..active.size &&
            canonicalSuffixMatches(db, id, boundary.through, active.drop(boundary.afterCount)) &&
            currentSummary == boundary.summary
        val prefix = if (shapeValid && !trimmedPrefix) canonicalPrefixHash(db, id, boundary.through) else ""
        val valid = shapeValid && when {
            trimmedPrefix ->
                (boundary.activeHash == null || hashMessages(active.take(boundary.afterCount)) == boundary.activeHash) &&
                    (boundary.summaryHash == null || hash(currentSummary) == boundary.summaryHash)
            boundary.prefixHash != null && boundary.activeHash != null && boundary.summaryHash != null ->
                prefix == boundary.prefixHash &&
                    hashMessages(active.take(boundary.afterCount)) == boundary.activeHash &&
                    hash(currentSummary) == boundary.summaryHash
            else -> canonicalSubsequence(db, id, boundary.through, active.take(boundary.afterCount))
        }
        if (valid) {
            if (boundary.prefixHash == null && !trimmedPrefix) db.execSQL(
                "UPDATE compactions SET prefix_hash=?,active_hash=?,summary_hash=? WHERE id=?",
                arrayOf(prefix, hashMessages(active.take(boundary.afterCount)), hash(currentSummary), boundary.rowId))
            return
        }
        rebuildProjection(db, id, active.size)
    }

    private fun canonicalSubsequence(db: SQLiteDatabase, id: String, through: Long,
                                     retained: List<AgentMessage>): Boolean {
        var index = 0
        db.rawQuery("SELECT payload FROM events WHERE session_id=? AND id<=? ORDER BY id",
            arrayOf(id, through.toString())).use { cursor ->
            while (cursor.moveToNext() && index < retained.size) {
                if (decode(cursor.getString(0)) == retained[index]) index++
            }
        }
        return index == retained.size
    }

    private fun canonicalSuffixMatches(db: SQLiteDatabase, id: String, through: Long,
                                       activeSuffix: List<AgentMessage>): Boolean {
        var index = 0
        db.rawQuery("SELECT payload FROM events WHERE session_id=? AND id>? ORDER BY id",
            arrayOf(id, through.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                val message = decode(cursor.getString(0))
                val kind = message.internalContext?.kind
                if (CompactionNotice.isTranscriptOnly(kind) ||
                    kind == CompactionNotice.KIND && activeSuffix.getOrNull(index) != message) continue
                if (index >= activeSuffix.size || message != activeSuffix[index]) return false
                index++
            }
        }
        return index == activeSuffix.size
    }

    private fun rebuildProjection(db: SQLiteDatabase, id: String, oldCount: Int) {
        val recent = db.rawQuery("SELECT payload FROM events WHERE session_id=? ORDER BY id DESC LIMIT 256",
            arrayOf(id)).use { cursor ->
            buildList {
                var bytes = 0
                while (cursor.moveToNext()) {
                    val payload = cursor.getString(0)
                    val size = payload.toByteArray(Charsets.UTF_8).size
                    if (isNotEmpty() && bytes + size > 1024 * 1024) break
                    val message = decode(payload)
                    if (CompactionNotice.isTranscriptOnly(message.internalContext?.kind)) continue
                    add(message)
                    bytes += size
                }
            }.asReversed()
        }
        val clean = canonicalToolRows(recent, recoverMissing = InterruptedTurnRecovery::pendingResult)
        val pending = clean.lastOrNull()?.takeIf { it.role == AgentRole.Assistant && it.toolCalls.isNotEmpty() }
        val tail = clean.dropLast(if (pending == null) 0 else 1).toMutableList()
        fun dropFirstGroup() {
            if (tail.isEmpty()) return
            val paired = tail.first().role == AgentRole.Assistant && tail.first().toolCalls.isNotEmpty() &&
                tail.getOrNull(1)?.role == AgentRole.Tool
            tail.removeAt(0)
            if (paired) tail.removeAt(0)
            while (tail.firstOrNull()?.role == AgentRole.Tool) tail.removeAt(0)
        }
        while (tail.firstOrNull()?.role == AgentRole.Tool) tail.removeAt(0)
        while (tail.isNotEmpty() && (!AgentSessionCodec.fits(tail + listOfNotNull(pending)) ||
                !AgentContext.validGroups(tail))) dropFirstGroup()
        val remembered = canonicalProjectState(db, id)
        while (tail.isNotEmpty() && !AgentSessionCodec.fits(ProjectContext.projection(remembered,
                tail + listOfNotNull(pending), ""))) dropFirstGroup()
        val recovered = ProjectContext.projection(remembered, tail + listOfNotNull(pending), "")
        db.execSQL("UPDATE events SET summary_covered=0 WHERE session_id=? AND summary_covered=1", arrayOf(id))
        replaceProjection(db, id, oldCount, recovered, "")
    }

    // A legacy duplicate can be below a compaction boundary. Correct the active
    // projection, retaining the original event log and its paging cursors.
    private fun replaceProjection(db: SQLiteDatabase, id: String, oldCount: Int,
                                  recovered: List<AgentMessage>, summary: String) {
        val through = db.rawQuery("SELECT MAX(id) FROM events WHERE session_id=?", arrayOf(id)).use {
            it.moveToFirst(); if (it.isNull(0)) 0L else it.getLong(0)
        }
        val prefix = canonicalPrefixHash(db, id, through)
        db.delete("active_events", "session_id=?", arrayOf(id))
        recovered.forEach { message ->
            db.insertOrThrow("active_events", null, ContentValues().apply {
                put("session_id", id); put("payload", json.encodeToString(AgentMessage.serializer(), message))
            })
        }
        db.execSQL("UPDATE sessions SET summary=?,active_generation=active_generation+1 WHERE id=?", arrayOf(summary, id))
        db.insertOrThrow("compactions", null, ContentValues().apply {
            put("session_id", id); put("through_event_id", through); put("summary", summary)
            put("before_count", oldCount); put("after_count", recovered.size)
            put("created_at", System.currentTimeMillis())
            put("prefix_hash", prefix); put("active_hash", hashMessages(recovered))
            put("summary_hash", hash(summary))
        })
    }

    private fun canonicalProjectState(db: SQLiteDatabase, id: String): List<AgentMessage> {
        val workspace = header(db, id).workspaceId ?: return emptyList()
        val files = linkedMapOf<String, InternalContext>()
        var notice: AgentMessage? = null
        db.rawQuery("SELECT payload FROM events WHERE session_id=? AND payload LIKE ? ORDER BY id",
            arrayOf(id, "%\"role\":\"context\"%")).use { cursor ->
            while (cursor.moveToNext()) {
                val message = decode(cursor.getString(0))
                val context = message.validatedContext()?.takeIf { it.workspaceId == workspace } ?: continue
                when (context.kind) {
                    "project_snapshot" -> {
                        files.clear()
                        context.projectFiles.forEach { file -> files[file.path] = InternalContext(kind = "project",
                            workspaceId = workspace, scope = file.path, content = file.content,
                            digest = InternalContext.digest(file.content), order = file.order) }
                    }
                    "project" -> if (context.removed) files.remove(context.scope) else files[context.scope] = context
                    "project_notice" -> notice = message
                }
            }
        }
        val entries = files.values.sortedWith(compareBy<InternalContext> { it.order }.thenBy { it.scope })
            .map { ProjectInstructionFile(it.scope, it.content, it.order) }
        return listOf(InternalContext.snapshot(entries, workspace)) + listOfNotNull(notice)
    }

    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun validProjection(expected: List<AgentMessage>, retained: List<AgentMessage>): Boolean =
        InterruptedTurnRecovery.validProjection(expected, retained)

    private fun header(db: SQLiteDatabase, id: String): CodingSessionHeader =
        db.rawQuery("SELECT id,title,workspace_id,created_at,updated_at,interrupted,pinned " +
            "FROM sessions WHERE id=?", arrayOf(id))
            .use { cursor ->
                if (!cursor.moveToFirst()) throw IllegalArgumentException("Unknown session")
                cursor.header()
            }

    private fun Cursor.header() = CodingSessionHeader(getString(0), getString(1),
        if (isNull(2)) null else getString(2), getLong(3), getLong(4), getInt(5) != 0, getInt(6) != 0)

    private fun insertSession(db: SQLiteDatabase, id: String, title: String, workspaceId: String?, interrupted: Boolean) {
        val now = System.currentTimeMillis()
        db.insertOrThrow("sessions", null, ContentValues().apply {
            put("id", id); put("title", title); put("workspace_id", workspaceId)
            put("created_at", now); put("updated_at", now); put("interrupted", if (interrupted) 1 else 0)
        })
    }

    private fun turnMetricsKey(sessionId: String) = "turn-metrics-$sessionId"
    private fun trimmedPrefixKey(sessionId: String) = "trimmed-prefix-$sessionId"
    private fun movedKey(sessionId: String) = "moved-history-$sessionId"

    private fun decodeTurnMetrics(raw: String?): Map<Int, StoredTurnMetric> = try {
        raw?.let { json.decodeFromString(TurnMetrics.serializer(), it).entries }
            ?.mapKeys { it.key.toInt() }
            ?: emptyMap()
    } catch (_: Exception) {
        emptyMap()
    }

    @Serializable
    private data class StoredTurnMetric(
        val durationMs: Long? = null,
        val startedAt: Long? = null,
        val endedAt: Long? = null,
    )

    @Serializable
    private data class TurnMetrics(val entries: Map<String, StoredTurnMetric> = emptyMap())

    companion object { const val MAX_SUMMARY_BYTES = 16 * 1024 }

    private fun setActive(db: SQLiteDatabase, id: String) {
        putMeta(db, "active_session", id)
    }

    private fun meta(db: SQLiteDatabase, key: String): String? =
        db.rawQuery("SELECT value FROM metadata WHERE key=?", arrayOf(key)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    private fun putMeta(db: SQLiteDatabase, key: String, value: String) {
        db.insertWithOnConflict("metadata", null, ContentValues().apply {
            put("key", key); put("value", value)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }
}

private const val usageFields =
    "input_tokens,output_tokens,cache_read_tokens,cache_creation_tokens,reasoning_tokens,total_tokens"
private val allRequests = usageFields.split(',') +
    listOf("context_input_tokens", "source='reported'", "source='unknown'", "turn_id LIKE 'title-%'")
private val compactRequests = listOf("1", "source='unknown'") + usageFields.split(',')
private const val compactFilter = "turn_id LIKE 'compaction-%'"

private fun aggregateSql(fields: List<String>) =
    "SELECT " + fields.joinToString { "SUM($it)" } +
        " FROM usage WHERE session_id=? AND turn_id NOT LIKE 'lessons-consolidation-%'"

// Keep both one-row aggregates on one snapshot without testing the compaction pattern for each token column.
private val usageAggregates = "SELECT * FROM (${aggregateSql(allRequests)}) " +
    "CROSS JOIN (${aggregateSql(compactRequests)} AND $compactFilter)"

private fun Cursor.longOrNull(column: Int) = if (isNull(column)) null else getLong(column)
private fun List<Long?>.countAt(column: Int) = (this[column] ?: 0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

private inline fun usageFrom(field: (Int) -> Long?) = AgentUsage(
    inputTokens = field(0), outputTokens = field(1), cacheReadTokens = field(2),
    cacheCreationTokens = field(3), reasoningTokens = field(4), totalTokens = field(5),
)

private fun usageSums(db: SQLiteDatabase, id: String): List<Long?> {
    try {
        return db.rawQuery(usageAggregates, arrayOf(id, id)).use { cursor ->
            cursor.moveToFirst()
            List(cursor.columnCount) { cursor.longOrNull(it) }
        }
    } catch (failure: SQLiteException) {
        if (failure.message?.contains("integer overflow", ignoreCase = true) != true) throw failure
    }
    // SQLite aborts the entire SELECT on a single SUM overflow. Keep the other totals exact.
    val fields = allRequests + compactRequests.map { "CASE WHEN $compactFilter THEN $it END" }
    return db.rawQuery("SELECT ${fields.joinToString()} FROM usage WHERE session_id=? " +
        "AND turn_id NOT LIKE 'lessons-consolidation-%'", arrayOf(id)).use { cursor ->
        val sums = MutableList<Long?>(cursor.columnCount) { null }
        val overflowed = BooleanArray(sums.size)
        while (cursor.moveToNext()) {
            for (column in sums.indices) {
                if (overflowed[column]) continue
                val next = cursor.longOrNull(column) ?: continue
                sums[column] = try {
                    Math.addExact(sums[column] ?: 0L, next)
                } catch (_: ArithmeticException) {
                    overflowed[column] = true
                    null
                }
            }
        }
        sums
    }
}

internal object InterruptedTurnRecovery {
    private val json = Json { ignoreUnknownKeys = true }

    fun hasPendingToolCall(last: AgentMessage?): Boolean =
        last?.role == AgentRole.Assistant && last.toolCalls.isNotEmpty()

    fun hasUnfinishedTurn(messages: List<AgentMessage>): Boolean {
        val last = messages.lastOrNull { it.role != AgentRole.Context && it.internalContext == null }
            ?: return false
        return last.role != AgentRole.Assistant || last.toolCalls.isNotEmpty() || last.text.isBlank()
    }

    fun pendingResult(active: List<AgentMessage>): AgentMessage? {
        val pending = active.lastOrNull()?.takeIf(::hasPendingToolCall) ?: return null
        val turn = active.drop(active.indexOfLast { it.role == AgentRole.User } + 1)
        val launchedWorkers = turn.flatMap { it.toolResults }.filter { it.name == "spawn_subagent" && !it.error }
            .mapNotNull { result ->
                runCatching { Json.parseToJsonElement(result.content).jsonObject["worker_id"]?.jsonPrimitive?.content }
                    .getOrNull()
            }.distinct()
        return AgentMessage.tools(pending.toolCalls.map { call ->
            val workerCall = call.name == "spawn_subagent" || call.name == "await_subagents"
            val content = if (workerCall) buildJsonObject {
                put("error", JsonPrimitive("worker_lost"))
                put("reason", JsonPrimitive("Rivet closed before this worker returned a result."))
                if (call.name == "await_subagents") {
                    val args = runCatching { Json.parseToJsonElement(call.arguments).jsonObject }.getOrNull()
                    if (args?.get("ids") == null && args?.get("worker_ids") == null) {
                        put("worker_ids", JsonArray(launchedWorkers.map { JsonPrimitive(it) }))
                    }
                }
            }.toString() else AgentToolError.content("interrupted")
            AgentToolResult(
                call.id,
                call.name,
                content,
                true,
                "Interrupted  ${call.name}".take(256),
            )
        })
    }

    fun validProjection(expected: List<AgentMessage>, retained: List<AgentMessage>): Boolean {
        var original = 0
        for (message in retained) {
            while (original < expected.size && !sameOrPruned(expected[original], message)) original++
            if (original == expected.size) return false
            original++
        }
        for (index in retained.indices) {
            val message = retained[index]
            if (message.role == AgentRole.Assistant && message.toolCalls.isNotEmpty()) {
                val results = retained.getOrNull(index + 1)?.takeIf { it.role == AgentRole.Tool }?.toolResults
                    ?: return false
                if (results.map { it.callId to it.name } != message.toolCalls.map { it.id to it.name }) return false
            }
            if (message.role == AgentRole.Tool) {
                val calls = retained.getOrNull(index - 1)?.takeIf { it.role == AgentRole.Assistant }?.toolCalls
                    ?: return false
                if (calls.map { it.id } != message.toolResults.map { it.callId }) return false
            }
        }
        return true
    }

    fun sameOrPruned(original: AgentMessage, projected: AgentMessage): Boolean {
        if (original == projected) return true
        if (original.role == AgentRole.Assistant && projected.role == AgentRole.Assistant) {
            if (original.toolCalls.size != projected.toolCalls.size ||
                original.copy(toolCalls = projected.toolCalls, reasoning = projected.reasoning) != projected)
                return false
            return original.toolCalls.zip(projected.toolCalls).all { (before, after) ->
                if (before == after) true else {
                    val marker = try {
                        json.parseToJsonElement(after.arguments).jsonObject["arguments_pruned"]
                            ?.jsonPrimitive?.booleanOrNull == true
                    } catch (_: IllegalArgumentException) {
                        false
                    }
                    marker && after.arguments.toByteArray(Charsets.UTF_8).size <
                        before.arguments.toByteArray(Charsets.UTF_8).size &&
                        before.copy(arguments = after.arguments) == after
                }
            }
        }
        if (original.role != AgentRole.Tool || projected.role != AgentRole.Tool ||
            original.toolResults.size != projected.toolResults.size ||
            original.copy(toolResults = projected.toolResults) != projected) return false
        return original.toolResults.zip(projected.toolResults).all { (before, after) ->
            if (before == after) true else {
                val marker = try {
                    json.parseToJsonElement(after.content).jsonObject["output_pruned"]
                        ?.jsonPrimitive?.booleanOrNull == true
                } catch (_: IllegalArgumentException) {
                    false
                }
                !before.error && marker && after.content.toByteArray(Charsets.UTF_8).size <
                    before.content.toByteArray(Charsets.UTF_8).size &&
                    before.copy(content = after.content) == after
            }
        }
    }
}

private const val SESSION_SCHEMA_VERSION = 13

private class SessionDatabase(context: Context) :
    SQLiteOpenHelper(context, "coding-sessions.db", null, SESSION_SCHEMA_VERSION) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE sessions (id TEXT PRIMARY KEY, title TEXT NOT NULL, workspace_id TEXT, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, interrupted INTEGER NOT NULL DEFAULT 0, summary TEXT NOT NULL DEFAULT '', active_generation INTEGER NOT NULL DEFAULT 0, pinned INTEGER NOT NULL DEFAULT 0, provider_id TEXT, model_id TEXT)")
        db.execSQL("CREATE TABLE events (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE, payload TEXT NOT NULL)")
        db.execSQL("CREATE INDEX events_session_id ON events(session_id,id)")
        db.execSQL("CREATE TABLE metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        createUsage(db)
        addContextUsageColumns(db)
        addMeterUsageColumn(db)
        addRecordedCacheInput(db)
        createCompaction(db)
        addProjectionHashes(db)
        createContextAttempts(db)
        createArchive(db)
        createComposerInbox(db)
        addTrimEvidence(db)
        addTurnAuditColumns(db)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 1 || newVersion != SESSION_SCHEMA_VERSION) {
            throw IllegalStateException("Unsupported session database upgrade $oldVersion to $newVersion")
        }
        if (oldVersion == 1) createUsage(db)
        if (oldVersion <= 2) {
            db.execSQL("ALTER TABLE sessions ADD COLUMN summary TEXT NOT NULL DEFAULT ''")
            createCompaction(db)
            db.execSQL("INSERT INTO active_events(session_id,payload) SELECT session_id,payload FROM events ORDER BY id")
        }
        if (oldVersion <= 3) {
            db.execSQL("ALTER TABLE sessions ADD COLUMN active_generation INTEGER NOT NULL DEFAULT 0")
            if (oldVersion >= 2) {
                db.execSQL("ALTER TABLE usage ADD COLUMN base_count INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE usage ADD COLUMN base_last_hash TEXT")
                db.execSQL("ALTER TABLE usage ADD COLUMN system_hash TEXT")
                db.execSQL("ALTER TABLE usage ADD COLUMN active_generation INTEGER NOT NULL DEFAULT 0")
            }
        }
        if (oldVersion <= 4) {
            addContextUsageColumns(db)
            addProjectionHashes(db)
            createContextAttempts(db)
        }
        if (oldVersion <= 5) db.execSQL("ALTER TABLE sessions ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
        if (oldVersion <= 6) addMeterUsageColumn(db)
        if (oldVersion <= 7) createArchive(db)
        if (oldVersion <= 8) createComposerInbox(db)
        if (oldVersion <= 9) {
            db.execSQL("ALTER TABLE sessions ADD COLUMN provider_id TEXT")
            db.execSQL("ALTER TABLE sessions ADD COLUMN model_id TEXT")
        }
        if (oldVersion <= 10) addTrimEvidence(db)
        if (oldVersion <= 11) addRecordedCacheInput(db)
        if (oldVersion <= 12) addTurnAuditColumns(db)
    }

    private fun addTrimEvidence(db: SQLiteDatabase) {
        // Older checkpoints recorded only the replay boundary, not which rows the summary covered.
        db.execSQL("ALTER TABLE events ADD COLUMN summary_covered INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX events_trim_ready ON events(session_id) WHERE summary_covered=1")
    }

    private fun createComposerInbox(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE composer_inbox (id INTEGER PRIMARY KEY AUTOINCREMENT, " +
            "session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE, payload TEXT NOT NULL)")
        db.execSQL("CREATE INDEX composer_inbox_session ON composer_inbox(session_id,id)")
    }

    private fun createArchive(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE events ADD COLUMN created_at INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE VIRTUAL TABLE archive_fts USING fts4(session_id,source,source_id,turn,happened_at,body,tokenize=unicode61)")
        db.execSQL("CREATE TABLE archive_pins (id INTEGER PRIMARY KEY AUTOINCREMENT, " +
            "session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE, " +
            "excerpt TEXT NOT NULL, UNIQUE(session_id,excerpt))")
        db.execSQL("CREATE TRIGGER unindex_event AFTER DELETE ON events BEGIN " +
            "DELETE FROM archive_fts WHERE session_id=OLD.session_id AND source IN ('You','Rivet','Tool') " +
            "AND CAST(source_id AS INTEGER)=OLD.id; END")
        db.execSQL("CREATE TRIGGER unindex_checkpoint AFTER DELETE ON compactions BEGIN " +
            "DELETE FROM archive_fts WHERE session_id=OLD.session_id AND source='Checkpoint' " +
            "AND CAST(source_id AS INTEGER)=OLD.id; END")
    }

    private fun createUsage(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE usage (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE, turn_id TEXT NOT NULL, provider_id TEXT NOT NULL, model TEXT NOT NULL, source TEXT NOT NULL, input_tokens INTEGER, output_tokens INTEGER, cache_read_tokens INTEGER, reasoning_tokens INTEGER, total_tokens INTEGER, created_at INTEGER NOT NULL, base_count INTEGER NOT NULL DEFAULT 0, base_last_hash TEXT, system_hash TEXT, active_generation INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE INDEX usage_session_id ON usage(session_id,id)")
    }

    private fun addContextUsageColumns(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE usage ADD COLUMN cache_creation_tokens INTEGER")
        db.execSQL("ALTER TABLE usage ADD COLUMN context_input_tokens INTEGER")
        db.execSQL("ALTER TABLE usage ADD COLUMN base_prefix_hash TEXT")
    }

    private fun addMeterUsageColumn(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE usage ADD COLUMN base_estimated_tokens INTEGER")
    }

    private fun addRecordedCacheInput(db: SQLiteDatabase) =
        db.execSQL("ALTER TABLE usage ADD COLUMN recorded_cache_input INTEGER")

    private fun addTurnAuditColumns(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE usage ADD COLUMN uncached_input_tokens INTEGER")
        db.execSQL("ALTER TABLE usage ADD COLUMN request_prefix_hash TEXT")
        db.execSQL("ALTER TABLE usage ADD COLUMN prefix_changed INTEGER")
        db.execSQL("ALTER TABLE usage ADD COLUMN prefix_change TEXT")
    }

    private fun createCompaction(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE active_events (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE, payload TEXT NOT NULL)")
        db.execSQL("CREATE INDEX active_events_session_id ON active_events(session_id,id)")
        db.execSQL("CREATE TABLE compactions (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE, through_event_id INTEGER NOT NULL, summary TEXT NOT NULL, before_count INTEGER NOT NULL, after_count INTEGER NOT NULL, created_at INTEGER NOT NULL)")
    }

    private fun addProjectionHashes(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE compactions ADD COLUMN prefix_hash TEXT")
        db.execSQL("ALTER TABLE compactions ADD COLUMN active_hash TEXT")
        db.execSQL("ALTER TABLE compactions ADD COLUMN summary_hash TEXT")
    }

    private fun createContextAttempts(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE context_attempts (id INTEGER PRIMARY KEY AUTOINCREMENT, " +
            "session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE, " +
            "through_event_id INTEGER NOT NULL, compaction_id INTEGER, reason TEXT NOT NULL, " +
            "estimate_source TEXT NOT NULL, before_tokens INTEGER NOT NULL, after_tokens INTEGER, " +
            "before_bytes INTEGER, after_bytes INTEGER, summary_bytes INTEGER, " +
            "provider_id TEXT NOT NULL, model TEXT NOT NULL, outcome TEXT NOT NULL, " +
            "failure_code TEXT, created_at INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX context_attempts_session_id ON context_attempts(session_id,id)")
    }
}
