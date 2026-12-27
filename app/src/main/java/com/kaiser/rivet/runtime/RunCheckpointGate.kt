package com.kaiser.rivet.runtime

import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.ApprovalPolicy
import com.kaiser.rivet.agent.BasicAutonomyRisk
import com.kaiser.rivet.subagent.ChangedFile
import com.kaiser.rivet.subagent.FileChangeKind
import com.kaiser.rivet.subagent.FileScopeRegistry
import com.kaiser.rivet.subagent.WorkerDiff
import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspacePath
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal suspend fun <T> optionalRunCheckpoint(block: suspend () -> T): T? = withTimeoutOrNull(1_500) {
    try { block() }
    catch (e: CancellationException) { throw e }
    catch (_: Throwable) { null }
}

interface CheckpointBackend {
    val usesScopedCheckpoints: Boolean get() = false
    suspend fun captureMutation(workspaceId: String, id: String?, runId: String?, sessionId: String?,
                                sequence: Int, runSummary: String?, paths: Set<String>,
                                absent: Set<String>): Pair<String, String?> =
        error("Scoped checkpoints unavailable")
    suspend fun readBeforeManifest(workspaceId: String, id: String): Map<String, CheckpointEntry>? =
        readManifest(workspaceId, id, scanLive = false)
    suspend fun beginCheckpoint(workspaceId: String, runId: String?, sessionId: String?): String
    suspend fun beginMutationCheckpoints(workspaceId: String, runId: String?, sessionId: String?,
                                         sequence: Int, runSummary: String?): Pair<String, String?> {
        val turn = beginCheckpoint(workspaceId, runId, sessionId)
        val run = if (runId == null || runSummary == null) null else
            optionalRunCheckpoint { beginRunCheckpoint(workspaceId, runId, sequence, runSummary) }
        return turn to run
    }
    suspend fun finishCheckpoint(workspaceId: String, id: String): Boolean
    suspend fun markCheckpointDesynced(workspaceId: String, id: String) = Unit
    suspend fun markRunCheckpointDesynced(workspaceId: String, id: String) = Unit
    suspend fun recordCheckpointPost(workspaceId: String, id: String)
    suspend fun recordCheckpointPost(workspaceId: String, id: String, touched: Set<String>?) =
        recordCheckpointPost(workspaceId, id)
    suspend fun recordSyncedCommandPost(workspaceId: String, id: String) = recordCheckpointPost(workspaceId, id)
    suspend fun checkpointMatchesPost(workspaceId: String, id: String): Boolean
    suspend fun beginRunCheckpoint(
        workspaceId: String,
        runId: String,
        sequence: Int,
        summary: String,
        allowDirty: Boolean = false,
    ): String?
    suspend fun finishRunCheckpoint(workspaceId: String, id: String)
    suspend fun readManifest(
        workspaceId: String,
        id: String,
        scanLive: Boolean = false,
    ): Map<String, CheckpointEntry>? = null
    suspend fun readFileBytes(
        workspaceId: String,
        path: String,
        maxBytes: Int = RunCheckpointGate.MAX_DIFF_SOURCE_BYTES,
    ): ByteArray? = null
}

class RuntimeControllerCheckpointBackend(
    private val runtime: RuntimeController,
) : CheckpointBackend {
    override val usesScopedCheckpoints get() = true

    override suspend fun captureMutation(workspaceId: String, id: String?, runId: String?, sessionId: String?,
                                        sequence: Int, runSummary: String?, paths: Set<String>, absent: Set<String>) =
        runtime.captureMutation(workspaceId, id, runId, sessionId, sequence, runSummary, paths, absent)

    override suspend fun readBeforeManifest(workspaceId: String, id: String) =
        runtime.checkpointBeforeManifest(workspaceId, id)
    override suspend fun beginCheckpoint(workspaceId: String, runId: String?, sessionId: String?): String =
        runtime.beginCheckpoint(workspaceId, runId, sessionId)

    override suspend fun beginMutationCheckpoints(workspaceId: String, runId: String?, sessionId: String?,
                                                  sequence: Int, runSummary: String?): Pair<String, String?> =
        runtime.beginMutationCheckpoints(workspaceId, runId, sessionId, sequence, runSummary)

    override suspend fun finishCheckpoint(workspaceId: String, id: String): Boolean =
        runtime.finishCheckpoint(workspaceId, id)

    override suspend fun markCheckpointDesynced(workspaceId: String, id: String) =
        runtime.markCheckpointDesynced(workspaceId, id)

    override suspend fun markRunCheckpointDesynced(workspaceId: String, id: String) =
        runtime.markRunCheckpointDesynced(workspaceId, id)

    override suspend fun recordCheckpointPost(workspaceId: String, id: String) =
        runtime.recordCheckpointPost(workspaceId, id)

    override suspend fun recordCheckpointPost(workspaceId: String, id: String, touched: Set<String>?) =
        runtime.recordCheckpointPost(workspaceId, id, touched)

    override suspend fun recordSyncedCommandPost(workspaceId: String, id: String) =
        runtime.recordSyncedCommandPost(workspaceId, id)

    override suspend fun checkpointMatchesPost(workspaceId: String, id: String): Boolean =
        runtime.checkpointMatchesPost(workspaceId, id)

    override suspend fun beginRunCheckpoint(
        workspaceId: String,
        runId: String,
        sequence: Int,
        summary: String,
        allowDirty: Boolean,
    ): String? = runtime.beginRunCheckpoint(workspaceId, runId, sequence, summary, allowDirty)

    override suspend fun finishRunCheckpoint(workspaceId: String, id: String) =
        runtime.finishRunCheckpoint(workspaceId, id)

    override suspend fun readManifest(
        workspaceId: String,
        id: String,
        scanLive: Boolean,
    ): Map<String, CheckpointEntry>? = runtime.checkpointManifest(workspaceId, id, scanLive)

    override suspend fun readFileBytes(
        workspaceId: String,
        path: String,
        maxBytes: Int,
    ): ByteArray? = runtime.readWorktreeFileBytes(workspaceId, path, maxBytes)
}

sealed interface TurnCheckpointOutcome {
    data object None : TurnCheckpointOutcome
    data class Finished(val id: String, val hasChanges: Boolean) : TurnCheckpointOutcome
    data object Broken : TurnCheckpointOutcome
}

data class WriterAttribution(
    val files: List<ChangedFile> = emptyList(),
    val outOfScopeChanges: List<String> = emptyList(),
    val diff: WorkerDiff? = null,
)

/**
 * Coordinates the run-wide write lease, shared TurnCheckpoint manifest chain,
 * FileScopeRegistry enforcement, per-writer byte/manifest attribution, and
 * RunCheckpoint boundaries across the coordinator and sibling writers.
 */
class RunCheckpointGate(
    private val backend: CheckpointBackend,
    val scopeRegistry: FileScopeRegistry = FileScopeRegistry(),
    private val onBoundaryChanged: suspend () -> Unit = {},
    private val writeLease: Mutex = Mutex(),
) {
    constructor(
        runtime: RuntimeController,
        writeLease: Mutex = Mutex(),
        onBoundaryChanged: suspend () -> Unit = {},
    ) : this(RuntimeControllerCheckpointBackend(runtime), FileScopeRegistry(), onBoundaryChanged, writeLease)

    constructor(
        backend: CheckpointBackend,
        writeLease: Mutex = Mutex(),
        onBoundaryChanged: suspend () -> Unit,
    ) : this(backend, FileScopeRegistry(), onBoundaryChanged, writeLease)

    private class AttributedFileState(
        val existedBefore: Boolean,
        val firstBeforeEntry: CheckpointEntry?,
        var firstBeforeBytes: ByteArray?,
        var existsAfter: Boolean,
        var latestAfterEntry: CheckpointEntry?,
        var latestAfterBytes: ByteArray?,
        var touchedByFileTool: Boolean,
    )

    private class WriterState {
        val files = linkedMapOf<String, AttributedFileState>()
        val outOfScopeChanges = linkedSetOf<String>()
    }

    // Construction shares this lease across runs in the same project.
    private val attributionLock = Any()
    private val writerStates = linkedMapOf<String, WriterState>()
    @Volatile private var turnBeforeManifest: Map<String, CheckpointEntry>? = null
    private var activePreManifest: Map<String, CheckpointEntry>? = null
    private var workspaceId: String? = null
    private var runId: String? = null
    private var sessionId: String? = null
    private var turnCheckpointId: String? = null
    @Volatile var checkpointBroken: Boolean = false
        private set
    @Volatile var undoDegraded: Boolean = false
        private set
    private val bypassedCalls = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var needsPostCheck: Boolean = false
    private var runCheckpointId: String? = null
    private var pendingRunSummary: String? = null
    private var runCheckpointSequence: Int = 0
    private var mutationCount: Int = 0
    private var boundaryRefreshPending: Boolean = false

    suspend fun startRun(
        workspaceId: String,
        runId: String,
        title: String,
        resuming: Boolean,
        deferCheckpoint: Boolean = false,
    ) {
        val summary = if (resuming) "Resumed run" else "Before: ${title.take(120)}"
        val sequence = writeLease.withLock {
            this.workspaceId = workspaceId
            this.runId = runId
            runCheckpointId = null
            pendingRunSummary = summary.takeIf { deferCheckpoint }
            if (!resuming) {
                mutationCount = 0
                runCheckpointSequence = 0
                undoDegraded = false
                bypassedCalls.clear()
                synchronized(attributionLock) {
                    writerStates.clear()
                }
            } else {
                runCheckpointSequence += 1
            }
            runCheckpointSequence
        }
        if (deferCheckpoint) return
        val id = optionalCheckpoint { backend.beginRunCheckpoint(workspaceId, runId, sequence, summary) }
        writeLease.withLock {
            currentCoroutineContext().ensureActive()
            if (this.runId == runId && runCheckpointSequence == sequence) runCheckpointId = id
        }
        notifyBoundaryChanged()
    }

    fun beginTurn(workspaceId: String?, runId: String?, sessionId: String?) {
        this.workspaceId = workspaceId
        this.runId = runId
        this.sessionId = sessionId
        turnCheckpointId = null
        turnBeforeManifest = null
        checkpointBroken = false
        undoDegraded = false
        bypassedCalls.clear()
        needsPostCheck = false
        boundaryRefreshPending = false
        activePreManifest = null
    }

    private fun isRivetIgnoreWrite(call: AgentToolCall): Boolean =
        call.name in setOf("write_file", "apply_patch", "create_file") &&
            FileScopeRegistry.mutationPaths(call).any { it.value == ".rivetignore" }

    private fun isReadOnlyCommand(call: AgentToolCall): Boolean {
        if (call.name != "run_command") return false
        val command = runCatching {
            (Json.parseToJsonElement(call.arguments) as? JsonObject)?.get("command") as? JsonPrimitive
        }.getOrNull()?.takeIf { it.isString }?.content ?: return false
        return ApprovalPolicy.basicCommandRisk(command) == BasicAutonomyRisk.Routine
    }

    suspend fun beginRunBoundary(summary: String, allowDirty: Boolean = true) {
        val changed = writeLease.withLock {
            beginRunBoundaryLocked(summary, allowDirty)
        }
        if (changed) notifyBoundaryChanged()
    }

    suspend fun finishRunCheckpoint(overrideWorkspaceId: String? = null) {
        val (ws, id) = writeLease.withLock {
            val current = runCheckpointId ?: return@withLock null to null
            val targetWorkspace = overrideWorkspaceId ?: workspaceId ?: return@withLock null to null
            targetWorkspace to current
        }
        if (id == null || ws == null) return
        optionalCheckpoint { backend.finishRunCheckpoint(ws, id) }
        writeLease.withLock { if (runCheckpointId == id) runCheckpointId = null }
        notifyBoundaryChanged()
    }

    internal fun detachRunSeal(overrideWorkspaceId: String?): (suspend () -> Unit)? {
        if (!writeLease.tryLock()) return null
        try {
            val ws = overrideWorkspaceId ?: workspaceId ?: return null
            val id = runCheckpointId ?: return null
            runCheckpointId = null
            return {
                backend.finishRunCheckpoint(ws, id)
                notifyBoundaryChanged()
            }
        } finally {
            writeLease.unlock()
        }
    }

    suspend fun abandonCheckpoints() {
        val (ws, turn, run) = writeLease.withLock {
            Triple(workspaceId, turnCheckpointId, runCheckpointId).also {
                turnCheckpointId = null
                runCheckpointId = null
            }
        }
        if (ws == null) return
        if (turn != null) optionalCheckpoint { backend.markCheckpointDesynced(ws, turn) }
        if (run != null) optionalCheckpoint { backend.markRunCheckpointDesynced(ws, run) }
    }

    /**
     * The structural scope refusal on its own, so a worker loop can refuse a write
     * before it builds any user approval. No lease, no mutation counting.
     */
    fun scopeBlocker(writer: String, call: AgentToolCall): String? =
        synchronized(attributionLock) { scopeRegistry.checkWrite(writer, call) }

    suspend fun beforeMutation(writer: String = COORDINATOR, call: AgentToolCall): String? {
        var locked = false
        writeLease.lock()
        locked = true
        try {
            // Scope check happens first: release the lease without incrementing mutationCount.
            val scopeBlocker = synchronized(attributionLock) {
                scopeRegistry.checkWrite(writer, call)
            }
            if (scopeBlocker != null) {
                writeLease.unlock()
                locked = false
                return scopeBlocker
            }

            val ws = workspaceId
            if (ws == null) {
                writeLease.unlock()
                locked = false
                return "workspace_unavailable"
            }
            if (undoDegraded || isRivetIgnoreWrite(call) || isReadOnlyCommand(call)) {
                bypassedCalls += call.id
                return null
            }

            mutationCount += 1
            val rId = runId
            if (mutationCount > 0 && mutationCount % 10 == 0 && rId != null) {
                if (beginRunBoundaryLocked("Every 10 file edits", allowDirty = true)) {
                    boundaryRefreshPending = true
                }
            }
            if (checkpointBroken) {
                val refresh = boundaryRefreshPending
                boundaryRefreshPending = false
                writeLease.unlock()
                locked = false
                if (refresh) notifyBoundaryChanged()
                return "checkpoint_unavailable"
            }
            val startingCheckpoint = turnCheckpointId == null
            try {
                val id = turnCheckpointId
                if (backend.usesScopedCheckpoints) {
                    val paths = checkpointPaths(call)
                    val absent = when (call.name) {
                        "create_file", "create_directory" -> paths.toSet()
                        "rename_path", "move_path" -> paths.drop(1).toSet()
                        else -> emptySet()
                    }
                    val (turn, run) = backend.captureMutation(ws, id, rId, sessionId, runCheckpointSequence,
                        pendingRunSummary, paths.toSet(), absent)
                    pendingRunSummary = null
                    turnCheckpointId = turn
                    if (run != null) runCheckpointId = run
                    needsPostCheck = false
                } else if (id == null) {
                    val summary = pendingRunSummary
                    pendingRunSummary = null
                    val (turn, run) = backend.beginMutationCheckpoints(ws, rId, sessionId, runCheckpointSequence, summary)
                    turnCheckpointId = turn
                    if (run != null) {
                        runCheckpointId = run
                        boundaryRefreshPending = true
                    }
                } else if (needsPostCheck) {
                    if (!backend.checkpointMatchesPost(ws, id)) {
                        checkpointBroken = true
                    } else {
                        needsPostCheck = false
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (failure: Throwable) {
                val code = when (failure) {
                    is CheckpointFailure -> failure.code
                    is MirrorFailure -> failure.code
                    is com.kaiser.rivet.workspace.WorkspaceFailure -> failure.reason.name.lowercase()
                    else -> "checkpoint_unavailable"
                }
                if (code == "checkpoint_limit") {
                    // Limits degrade Undo only: the tool still runs and the lease is
                    // released by afterMutation using the bypassed call id.
                    undoDegraded = true
                    bypassedCalls += call.id
                    return null
                }
                writeLease.unlock()
                locked = false
                return code
            }
            if (checkpointBroken) {
                writeLease.unlock()
                locked = false
                return "undo_conflict"
            }

            val currentCheckpointId = turnCheckpointId
            val preManifest = currentCheckpointId?.let {
                optionalCheckpoint { backend.readManifest(ws, it, scanLive = false) }
            }
            if (backend.usesScopedCheckpoints && currentCheckpointId != null) {
                turnBeforeManifest = optionalCheckpoint { backend.readBeforeManifest(ws, currentCheckpointId) }
            } else if (startingCheckpoint) turnBeforeManifest = preManifest
            activePreManifest = preManifest

            if (call.name != "run_command" && call.name != "create_directory") {
                for (target in FileScopeRegistry.mutationPaths(call)) {
                    if (target.isRoot) continue
                    val path = target.value
                    val preEntry = preManifest?.get(path)
                    if (preEntry?.directory == true) continue
                    val alreadyHasBytes = synchronized(attributionLock) {
                        writerStates[writer]?.files?.containsKey(path) == true
                    }
                    val beforeBytes = if (!alreadyHasBytes) {
                        optionalCheckpoint { backend.readFileBytes(ws, path, MAX_DIFF_SOURCE_BYTES) }
                    } else null
                    synchronized(attributionLock) {
                        val wState = writerStates.getOrPut(writer) { WriterState() }
                        val existing = wState.files[path]
                        if (existing == null) {
                            val existed = preEntry != null || beforeBytes != null
                            wState.files[path] = AttributedFileState(
                                existedBefore = existed,
                                firstBeforeEntry = preEntry,
                                firstBeforeBytes = beforeBytes,
                                existsAfter = existed,
                                latestAfterEntry = preEntry,
                                latestAfterBytes = beforeBytes,
                                touchedByFileTool = true,
                            )
                        } else {
                            existing.touchedByFileTool = true
                        }
                    }
                }
            }
            return null
        } catch (t: Throwable) {
            boundaryRefreshPending = false
            activePreManifest = null
            if (locked) writeLease.unlock()
            throw t
        }
    }

    internal fun canUndoDelete(path: String): Boolean =
        !checkpointBroken && !undoDegraded && turnBeforeManifest?.containsKey(path) == true

    internal fun commandCheckpointId(): String? = turnCheckpointId.takeIf { backend.usesScopedCheckpoints }

    suspend fun afterMutation(writer: String = COORDINATOR, call: AgentToolCall, result: AgentToolResult?) {
        var refresh = false
        try {
            if (bypassedCalls.remove(call.id)) return
            if ((resultFields(result)?.get("undo_warning") as? JsonPrimitive)?.content != null) {
                undoDegraded = true
            }
            val ws = workspaceId
            val id = turnCheckpointId
            var postFailed = false
            if (id != null && ws != null && !checkpointBroken && !undoDegraded) {
                try {
                    val sync = if (call.name == "run_command") {
                        (resultFields(result)?.get("sync") as? JsonPrimitive)?.content
                    } else null
                    if (sync == "ok" || sync == "no_changes") {
                        backend.recordSyncedCommandPost(ws, id)
                    } else backend.recordCheckpointPost(ws, id, touchedFiles(call, result))
                    needsPostCheck = true
                } catch (e: CancellationException) {
                    checkpointBroken = true
                    withContext(NonCancellable) {
                        optionalCheckpoint { backend.markCheckpointDesynced(ws, id) }
                    }
                    throw e
                } catch (failure: Throwable) {
                    val limit = (failure as? CheckpointFailure)?.code == "checkpoint_limit" ||
                        (failure as? MirrorFailure)?.code == "checkpoint_limit"
                    if (limit) undoDegraded = true else checkpointBroken = true
                    postFailed = true
                }
            }
            val preManifest = activePreManifest
            activePreManifest = null
            val postManifest = if (id != null && ws != null && !undoDegraded) {
                optionalCheckpoint { backend.readManifest(ws, id, scanLive = postFailed) }
            } else null

            if (ws != null && !undoDegraded) {
                attributeMutation(ws, writer, call, result, preManifest, postManifest)
            }
            refresh = boundaryRefreshPending
            boundaryRefreshPending = false
        } finally {
            writeLease.unlock()
        }
        if (refresh) {
            notifyBoundaryChanged()
        }
    }

    private suspend fun attributeMutation(
        ws: String,
        writer: String,
        call: AgentToolCall,
        result: AgentToolResult?,
        preManifest: Map<String, CheckpointEntry>?,
        postManifest: Map<String, CheckpointEntry>?,
    ) {
        val isFileTool = call.name != "run_command" && call.name != "create_directory"
        if (preManifest != null && postManifest != null) {
            val allPaths = (preManifest.keys + postManifest.keys).distinct()
            for (path in allPaths) {
                val oldEntry = preManifest[path]
                val newEntry = postManifest[path]
                if (oldEntry == newEntry) continue
                if ((oldEntry?.directory == true) && (newEntry == null || newEntry.directory)) continue
                if ((newEntry?.directory == true) && (oldEntry == null || oldEntry.directory)) continue
                val afterBytes = if (isFileTool && newEntry != null && !newEntry.directory) {
                    optionalCheckpoint { backend.readFileBytes(ws, path, MAX_DIFF_SOURCE_BYTES) }
                } else null
                synchronized(attributionLock) {
                    val wState = writerStates.getOrPut(writer) { WriterState() }
                    val existing = wState.files[path]
                    if (existing == null) {
                        wState.files[path] = AttributedFileState(
                            existedBefore = oldEntry != null,
                            firstBeforeEntry = oldEntry,
                            firstBeforeBytes = null,
                            existsAfter = newEntry != null,
                            latestAfterEntry = newEntry,
                            latestAfterBytes = afterBytes,
                            touchedByFileTool = isFileTool,
                        )
                    } else {
                        existing.existsAfter = newEntry != null
                        existing.latestAfterEntry = newEntry
                        if (isFileTool) {
                            existing.touchedByFileTool = true
                            existing.latestAfterBytes = afterBytes
                        } else {
                            // A subsequent shell write invalidates stale file-tool afterBytes unless re-read.
                            existing.latestAfterBytes = null
                        }
                    }
                    recordOutOfScopeIfApplicableLocked(writer, path, wState)
                }
            }
            return
        }

        // Fallback when the backend does not expose full manifests (e.g. unit test fakes):
        // attribute non-error file tool calls using their declared target paths and readFileBytes.
        if (isFileTool && result?.error != true) {
            val targets = FileScopeRegistry.mutationPaths(call).filterNot { it.isRoot }
            for ((index, target) in targets.withIndex()) {
                val path = target.value
                val deleted = call.name == "delete_path" ||
                    ((call.name == "move_path" || call.name == "rename_path") && index == 0 && targets.size > 1)
                val afterBytes = if (deleted) null else {
                    optionalCheckpoint { backend.readFileBytes(ws, path, MAX_DIFF_SOURCE_BYTES) }
                }
                val existsAfter = !deleted
                synchronized(attributionLock) {
                    val wState = writerStates.getOrPut(writer) { WriterState() }
                    val existing = wState.files[path]
                    if (existing != null) {
                        existing.existsAfter = existsAfter
                        existing.latestAfterBytes = afterBytes
                        existing.touchedByFileTool = true
                    } else {
                        wState.files[path] = AttributedFileState(
                            existedBefore = deleted,
                            firstBeforeEntry = null,
                            firstBeforeBytes = null,
                            existsAfter = existsAfter,
                            latestAfterEntry = null,
                            latestAfterBytes = afterBytes,
                            touchedByFileTool = true,
                        )
                    }
                    recordOutOfScopeIfApplicableLocked(writer, path, wState)
                }
            }
        }
    }

    private fun recordOutOfScopeIfApplicableLocked(writer: String, path: String, wState: WriterState) {
        if (writer == COORDINATOR) return
        val parsed = try {
            WorkspacePath.parse(path)
        } catch (_: WorkspaceFailure) {
            return
        }
        val ownScope = scopeRegistry.scopeOf(writer)?.paths.orEmpty()
        if (ownScope.none { parsed.isWithin(it) }) {
            wState.outOfScopeChanges += path
        }
    }

    fun writerAttribution(
        writer: String,
        maxDiffBytes: Int = WorkerDiff.MAX_BYTES,
    ): WriterAttribution = synchronized(attributionLock) {
        val wState = writerStates[writer] ?: return WriterAttribution()
        val changedFiles = mutableListOf<ChangedFile>()
        val diffBuilder = StringBuilder()
        var remainingDiffBytes = maxDiffBytes.coerceAtLeast(0)
        var totalAdditions = 0
        var totalDeletions = 0
        var anyTruncated = false
        var firstDiffPath: String? = null

        for ((path, state) in wState.files.entries.sortedBy { it.key }) {
            if (!state.existedBefore && !state.existsAfter) continue
            if (state.existedBefore && state.existsAfter) {
                if (state.firstBeforeEntry != null && state.latestAfterEntry != null &&
                    state.firstBeforeEntry == state.latestAfterEntry) {
                    continue
                }
                if (state.firstBeforeEntry == null && state.latestAfterEntry == null &&
                    state.firstBeforeBytes != null && state.latestAfterBytes != null &&
                    state.firstBeforeBytes.contentEquals(state.latestAfterBytes)) {
                    continue
                }
            }
            val kind = when {
                !state.existedBefore && state.existsAfter -> FileChangeKind.Added
                state.existedBefore && !state.existsAfter -> FileChangeKind.Deleted
                else -> FileChangeKind.Modified
            }
            val beforeBytes = if (!state.existedBefore) ByteArray(0) else state.firstBeforeBytes
            val afterBytes = if (!state.existsAfter) ByteArray(0) else state.latestAfterBytes
            val canDiff = state.touchedByFileTool &&
                beforeBytes != null &&
                afterBytes != null &&
                !isBinary(beforeBytes) &&
                !isBinary(afterBytes)

            if (canDiff) {
                val singleDiff = WorkerDiff.diff(
                    path = path,
                    before = beforeBytes!!,
                    after = afterBytes!!,
                    maxBytes = remainingDiffBytes,
                )
                changedFiles += ChangedFile(
                    path = path,
                    kind = kind,
                    additions = singleDiff.additions,
                    deletions = singleDiff.deletions,
                )
                totalAdditions += singleDiff.additions
                totalDeletions += singleDiff.deletions
                if (firstDiffPath == null) firstDiffPath = path
                if (singleDiff.text.isNotEmpty()) {
                    diffBuilder.append(singleDiff.text)
                    val used = singleDiff.text.toByteArray(Charsets.UTF_8).size
                    remainingDiffBytes = (remainingDiffBytes - used).coerceAtLeast(0)
                }
                if (singleDiff.truncated) {
                    anyTruncated = true
                }
            } else {
                changedFiles += ChangedFile(path = path, kind = kind, additions = 0, deletions = 0)
            }
        }

        val combinedDiff = if (firstDiffPath != null && (diffBuilder.isNotEmpty() || anyTruncated)) {
            WorkerDiff(
                path = firstDiffPath,
                text = diffBuilder.toString(),
                additions = totalAdditions,
                deletions = totalDeletions,
                truncated = anyTruncated,
            )
        } else null

        WriterAttribution(
            files = changedFiles,
            outOfScopeChanges = wState.outOfScopeChanges.sorted(),
            diff = combinedDiff,
        )
    }

    private fun isBinary(bytes: ByteArray): Boolean {
        val checkLen = bytes.size.coerceAtMost(8192)
        for (i in 0 until checkLen) {
            if (bytes[i] == 0.toByte()) return true
        }
        return false
    }

    suspend fun finishTurnCheckpoint(): TurnCheckpointOutcome {
        val (ws, id, broken) = writeLease.withLock {
            Triple(workspaceId, turnCheckpointId, checkpointBroken || undoDegraded)
        }
        if (broken) return TurnCheckpointOutcome.Broken
        if (id == null || ws == null) return TurnCheckpointOutcome.None
        val hasChanges = backend.finishCheckpoint(ws, id)
        writeLease.withLock { if (turnCheckpointId == id) turnCheckpointId = null }
        return TurnCheckpointOutcome.Finished(id, hasChanges)
    }

    internal fun detachTurnSeal(): (suspend () -> TurnCheckpointOutcome)? {
        if (!writeLease.tryLock()) return null
        try {
            if (checkpointBroken || undoDegraded) return { TurnCheckpointOutcome.Broken }
            val ws = workspaceId ?: return null
            val id = turnCheckpointId ?: return null
            turnCheckpointId = null
            return { TurnCheckpointOutcome.Finished(id, backend.finishCheckpoint(ws, id)) }
        } finally {
            writeLease.unlock()
        }
    }

    private fun touchedFiles(call: AgentToolCall, result: AgentToolResult?): Set<String>? {
        val tools = if (backend.usesScopedCheckpoints) setOf("create_file", "create_directory", "write_file",
            "apply_patch", "rename_path", "move_path", "download_file") else setOf("create_file", "write_file", "apply_patch")
        if (call.name !in tools || result?.error != false) return null
        val path = (resultFields(result)?.get("path") as? JsonPrimitive)?.content ?: return null
        return setOf(path)
    }

    private fun checkpointPaths(call: AgentToolCall): List<String> {
        val paths = FileScopeRegistry.mutationPaths(call).filterNot { it.isRoot }
        if (call.name != "move_path" || paths.size < 2) return paths.map { it.value }
        val destination = (runCatching { Json.parseToJsonElement(call.arguments) as? JsonObject }
            .getOrNull()?.get("destination") as? JsonPrimitive)?.content ?: return paths.map { it.value }
        val target = WorkspacePath.parse(destination).child(paths.first().name)
        return listOf(paths.first().value, target.value).distinct()
    }

    private fun resultFields(result: AgentToolResult?): JsonObject? = result?.let {
        runCatching { Json.parseToJsonElement(it.content) as? JsonObject }.getOrNull()
    }

    private suspend fun beginRunBoundaryLocked(summary: String, allowDirty: Boolean): Boolean {
        val ws = workspaceId ?: return false
        val rId = runId ?: return false
        if (pendingRunSummary != null) {
            pendingRunSummary = summary
            return true
        }
        if (backend.usesScopedCheckpoints) return false
        val old = runCheckpointId
        if (old != null) {
            optionalCheckpoint { backend.finishRunCheckpoint(ws, old) }
        }
        runCheckpointSequence += 1
        runCheckpointId = optionalCheckpoint {
            backend.beginRunCheckpoint(ws, rId, runCheckpointSequence, summary, allowDirty = allowDirty)
        }
        return true
    }

    private suspend fun notifyBoundaryChanged() {
        optionalCheckpoint { onBoundaryChanged() }
    }

    private inline fun <T> optionalCheckpoint(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        // Snapshotting is optional, including when the runtime or Git backend throws an Error.
        null
    }

    companion object {
        const val COORDINATOR = FileScopeRegistry.COORDINATOR
        const val MAX_DIFF_SOURCE_BYTES = 1024 * 1024
    }
}
