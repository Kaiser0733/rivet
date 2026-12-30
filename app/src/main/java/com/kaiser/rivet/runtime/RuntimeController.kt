package com.kaiser.rivet.runtime

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import com.kaiser.rivet.shizuku.ShizukuShellException
import com.kaiser.rivet.shizuku.ShizukuShellExecutor
import com.kaiser.rivet.storage.GitHubTokenStore
import com.kaiser.rivet.workspace.WorkspacePath
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.io.File
import com.kaiser.rivet.agent.ActionNoLongerAuthorized
import com.kaiser.rivet.agent.actionDispatchContext
import com.kaiser.rivet.agent.builtinCommandTimeout
import com.kaiser.rivet.agent.requireCurrentAction
import com.kaiser.rivet.agent.markActionDispatched
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class RuntimeCommandResult(
    val exitCode: Int? = null,
    val stdout: String = "",
    val stderr: String = "",
    val stdoutTruncated: Boolean = false,
    val stderrTruncated: Boolean = false,
    val timedOut: Boolean = false,
    val cwd: String = "",
    val sync: String,
    val syncPath: String? = null,
    val syncSkipped: List<String> = emptyList(),
    val syncConflicts: List<String> = emptyList(),
    val vcsNote: String? = null,
    val error: String? = null,
    val tooManyChildren: Boolean = false,
    val memoryLimit: Boolean = false,
    val stderrPresent: Boolean = false,
    val outputId: String? = null,
    val toolchainWarning: String? = null,
    val processId: String? = null,
    val outputWarning: String? = null,
    val undoWarning: String? = null,
)

data class PreviewLaunch(
    val processId: String,
    val url: String,
    val entry: String,
    val reused: Boolean = false,
)

data class BackgroundLaunch(
    val processId: String,
    val status: String,
    val stdout: String,
    val stderr: String,
    val stderrPresent: Boolean,
    val readyMatched: Boolean?,
    val exitCode: Int?,
    val toolchainWarning: String? = null,
    val stdoutTruncated: Boolean = false,
    val stderrTruncated: Boolean = false,
    val stdoutEarliestByte: Long = 0L,
    val stderrEarliestByte: Long = 0L,
)

data class ProcessOutputSnapshot(
    val processId: String,
    val status: String,
    val exitCode: Int?,
    val stdout: String,
    val stderr: String,
    val stderrPresent: Boolean,
    val stdoutStart: Long = 0,
    val stderrStart: Long = 0,
    val stdoutEnd: Long? = null,
    val stderrEnd: Long? = null,
    val sync: MirrorSyncResult? = null,
    val outputId: String? = null,
)

/** A project sync is a UI-blocking prerequisite for the terminal; it must never hold
 * the pane forever. On expiry the existing worktree is used and the terminal starts. */
internal const val WORKSPACE_SYNC_TIMEOUT_MS = 15_000L
private const val COMMAND_LOCK_TIMEOUT_MS = 15_000L
private const val COMMAND_COMPLETION_GRACE_MS = 45_000L

private data class BackgroundPlan(
    val identity: String,
    val directory: String,
    val environment: Array<String>,
    val command: String,
    val toolchainWarning: String?,
)

private data class ForegroundPlan(
    val mirror: WorkspaceMirror,
    val identity: String,
    val directory: File,
    val environment: Array<String>,
    val memoryCap: Long?,
    val toolchainWarning: String?,
    val lease: CompletableDeferred<Unit>,
    val checkpointId: String? = null,
)

private data class ScopedMutationPaths(val requested: Set<String>, val included: Set<String>)

private data class CommandRelease(val sync: MirrorSyncResult?, val undoWarning: String? = null)

private const val UNDO_LIMIT_WARNING =
    "Undo was skipped for this command because the project exceeds the 50,000 item or 500 MB checkpoint limit."

data class RunCheckpointRestoreResult(
    val restored: List<String>,
    val conflicts: List<String>,
)

class RuntimeController(
    context: Context,
    private val selection: WorkspaceSelection = WorkspaceSelection(context.applicationContext),
    private val managedProcesses: ManagedProcesses? = null,
    private val projectName: () -> String? = { null },
) {
    internal val processRegistry: ManagedProcesses? get() = managedProcesses
    private val app = context.applicationContext
    private val outputCache = CommandOutputCache(File(app.cacheDir, "command-outputs"))
    private val backgroundScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    private val worktreePreparations = java.util.concurrent.ConcurrentHashMap<String, Deferred<MirrorReady>>()
    private val backgroundRings = java.util.concurrent.ConcurrentHashMap<String, ProcessLogRing>()
    private val drainedRings = java.util.concurrent.ConcurrentHashMap<String, ProcessLogRing>()
    private val drainedOrder = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private val toolchain = Toolchain(app)
    private val terminalBridge = TerminalBridge.forApp(app)
    private val gitHub = GitHubTokenStore(app)
    private val governor = TerminalGovernor(app)
    private val operations = Mutex()
    private val gitCommands = Mutex()
    private val worktreeCommands = java.util.concurrent.ConcurrentHashMap<String, MutableSet<CompletableDeferred<Unit>>>()
    private val projectLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    private val deferredSyncs = java.util.concurrent.ConcurrentHashMap<String, Job>()
    private fun projectLock(identity: String) = projectLocks.computeIfAbsent(identity) { Mutex() }

    private suspend fun <T> withProjectLockBounded(
        identity: String,
        timeoutMs: Long = COMMAND_LOCK_TIMEOUT_MS,
        block: suspend () -> T,
    ): T? {
        val lock = projectLock(identity)
        var acquired = false
        val got = withTimeoutOrNull(timeoutMs) {
            lock.lock()
            acquired = true
            true
        }
        if (got == null) {
            // Guard against acquiring the mutex on the exact tick the timeout cancels.
            if (acquired) lock.unlock()
            return null
        }
        return try {
            block()
        } finally {
            lock.unlock()
        }
    }

    private fun scheduleDeferredSync(identity: String, active: WorkspaceMirror) {
        deferredSyncs.compute(identity) { _, existing ->
            if (existing != null && existing.isActive) return@compute existing
            backgroundScope.launch {
                try {
                    withProjectLockBounded(identity, COMMAND_LOCK_TIMEOUT_MS) {
                        if (hasCommandIn(identity)) return@withProjectLockBounded
                        active.sync(refreshWhenUnchanged = false) { }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Baseline stays at the last confirmed state so the next sync retries safely.
                } finally {
                    deferredSyncs.remove(identity, coroutineContext.job)
                }
            }
        }
    }
    private val externalRevisions = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val archiveLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    private fun archiveLock(identity: String) = archiveLocks.computeIfAbsent(identity) { Mutex() }
    private val pendingRunArchives = java.util.concurrent.ConcurrentHashMap<String, Deferred<Boolean>>()
    private val scopedRunSeals = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, String>>()
    private val pendingScopePaths = java.util.concurrent.ConcurrentHashMap<String, ScopedMutationPaths>()
    internal var commandProcess = CommandProcess()
    @Volatile private var mirror: WorkspaceMirror? = null
    private val mirrorIdentity get() = mirror?.workspaceIdentity
    private val mirrors = java.util.concurrent.ConcurrentHashMap<String, WorkspaceMirror>()

    internal fun isOperationsLocked(): Boolean = operations.isLocked

    suspend fun runCommand(command: String, cwd: String, timeoutMs: Long): RuntimeCommandResult =
        runCommand(command, cwd, timeoutMs, null)

    /**
     * The same governed run as the three-argument form. [onOutput] is a read-only
     * observation hook for surfaces that render the streams live (the user terminal); it
     * receives the same bounded snapshots the Processes registry gets and cannot change
     * the command, limits, timeout, or kill path.
     */
    suspend fun runCommand(command: String, cwd: String, timeoutMs: Long,
                           onOutput: ((String, String) -> Unit)?): RuntimeCommandResult =
        runCheckpointedCommand(command, cwd, timeoutMs, null, onOutput)

    /**
     * Runs a command as the ADB shell user through Shizuku. It deliberately stays
     * outside Rivet's app-UID mirror: the shell user can reach device storage such
     * as /sdcard/Android/data, which the private mirror cannot represent.
     */
    internal suspend fun runShellUserCommand(
        command: String,
        cwd: String,
        timeoutMs: Long,
        shell: ShizukuShellExecutor,
    ): RuntimeCommandResult {
        if (command.isBlank() || '\u0000' in command || !ShellUserDirectory.validCwd(cwd)) {
            return RuntimeCommandResult(cwd = cwd, sync = "not_started", error = "invalid_arguments")
        }
        val identity = selection.currentIdentity()
            ?: return RuntimeCommandResult(cwd = cwd, sync = "not_started", error = "workspace_unavailable")
        shell.blockReason?.let {
            return RuntimeCommandResult(cwd = cwd, sync = "not_started", error = it)
        }
        val commandTimeout = builtinCommandTimeout(timeoutMs)
        val readings = governor.readings()
        managedProcesses?.setActiveLimit(effectiveSlots(readings.thermalStatus))
        commandGate(commandTimeout, readings)?.let {
            return RuntimeCommandResult(cwd = cwd, sync = "not_started", error = it)
        }
        val selected = selection.restore()?.first
        @Suppress("DEPRECATION")
        val sharedRoot = Environment.getExternalStorageDirectory()
        val directory = ShellUserDirectory.resolve(cwd, selected?.let { shellProjectRoot(it.tree) }, sharedRoot)
            ?: return RuntimeCommandResult(cwd = cwd, sync = "not_started", error = "shizuku_cwd_unavailable")
        governor.commandStarted()
        val spool = outputCache.begin(identity)
        val registry = managedProcesses
        var processId: String? = null
        val launchSignal = CompletableDeferred<Unit>()
        val running = backgroundScope.async(actionDispatchContext()) {
            launchSignal.await()
            requireCurrentAction()
            markActionDispatched()
            shell.run(command, directory.absolutePath, commandTimeout) { isStderr, bytes, count ->
                spool.append(isStderr, bytes, count)
            }
        }
        if (registry != null) {
            processId = registry.registerCommand(command, directory.absolutePath, identity, projectName(),
                running, started = false)
            if (processId == null) {
                running.cancel()
                withContext(NonCancellable + Dispatchers.IO) { runCatching { spool.finish(keep = false) } }
                return RuntimeCommandResult(cwd = cwd, sync = "not_started", error = "process_limit")
            }
        }
        val id = processId
        fun stop() {
            if (id == null || registry?.stop(id) != true) running.cancel()
        }
        val unregister = currentCoroutineContext()[TurnRunContext]?.registerProcess(::stop)
        launchSignal.complete(Unit)
        var result: RuntimeCommandResult? = null
        try {
            val outcome = running.await()
            val keep = outcome.stdoutTruncated || outcome.stderrTruncated ||
                CommandOutputCache.worthCaching(outcome.stdout, outcome.stderr)
            val spill = runCatching { spool.finish(keep) }
            result = RuntimeCommandResult(
                exitCode = outcome.exitCode,
                stdout = outcome.stdout,
                stderr = outcome.stderr,
                stdoutTruncated = outcome.stdoutTruncated,
                stderrTruncated = outcome.stderrTruncated,
                timedOut = outcome.timedOut,
                cwd = directory.absolutePath,
                sync = "not_started",
                stderrPresent = outcome.stderr.isNotEmpty(),
                outputId = spill.getOrNull(),
                outputWarning = if (spill.isFailure && keep) "Full command output could not be saved." else null,
            )
        } catch (cancelled: CancellationException) {
            stop()
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { spool.finish(keep = false) }
                if (id != null) registry?.failCommand(id)
            }
            throw cancelled
        } catch (e: ShizukuShellException) {
            val keep = CommandOutputCache.worthCaching(e.stdout, e.stderr)
            val spill = runCatching { spool.finish(keep) }
            result = RuntimeCommandResult(
                stdout = e.stdout,
                stderr = e.stderr,
                cwd = directory.absolutePath,
                sync = "not_started",
                error = e.code,
                stderrPresent = e.stderr.isNotEmpty(),
                outputId = spill.getOrNull(),
                outputWarning = if (spill.isFailure && keep) "Full command output could not be saved." else null,
            )
        } finally {
            withContext(NonCancellable) { running.cancelAndJoin() }
            unregister?.invoke()
        }
        val finished = result ?: return RuntimeCommandResult(cwd = cwd, sync = "not_started", error = "runtime_unavailable")
        if (id != null) registry?.finishCommand(id, finished)
        return finished
    }

    /** The real on-device folder behind an external-storage SAF tree, when one exists. */
    private fun shellProjectRoot(tree: Uri): File? {
        if (tree.scheme != "content" || tree.pathSegments.size != 2 || !DocumentsContract.isTreeUri(tree) ||
            tree.encodedQuery != null || tree.encodedFragment != null) return null
        val treeId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return null
        return TermuxWorkspace.storageRoot(tree.authority, treeId) { id ->
            if (id == "primary") {
                @Suppress("DEPRECATION")
                Environment.getExternalStorageDirectory()
            } else if (Build.VERSION.SDK_INT >= 30) {
                app.getSystemService(StorageManager::class.java)?.storageVolumes
                    ?.firstOrNull { it.uuid != null && it.uuid.equals(id, ignoreCase = true) }?.directory
            } else null
        }?.directory
    }

    internal suspend fun runCheckpointedCommand(command: String, cwd: String, timeoutMs: Long,
                                                checkpointId: String?, onOutput: ((String, String) -> Unit)? = null): RuntimeCommandResult {
        val active = activeMirror() ?: return RuntimeCommandResult(cwd = cwd, sync = "not_started", error = "workspace_unavailable")
        val commandTimeout = builtinCommandTimeout(timeoutMs)
        val readings = governor.readings()
        managedProcesses?.setActiveLimit(effectiveSlots(readings.thermalStatus))
        commandGate(commandTimeout, readings)?.let {
            return RuntimeCommandResult(cwd = cwd, sync = "not_started", error = it)
        }
        val externalRevision = externalRevisions[active.workspaceIdentity]
        val ready = prepareCommandWorktree(active)
            ?: return RuntimeCommandResult(cwd = cwd, sync = "deferred", error = "sync_timeout")
        val execute: suspend () -> RuntimeCommandResult = {
            // Keep the lease in the deadline job until cancelled children finish cleanup.
            val shell = currentShell()
            if (shell != null && !shell.lease.tryLock()) {
                RuntimeCommandResult(cwd = cwd, sync = "not_started", error = "shell_busy")
            } else try {
                runForeground(active, ready, externalRevision, command, cwd, commandTimeout, checkpointId, onOutput)
            } finally {
                shell?.lease?.unlock()
            }
        }
        return if (currentCoroutineContext()[com.kaiser.rivet.agent.CommandWorktreeBudget] != null) {
            projectDeadline(COMMAND_COMPLETION_GRACE_MS + commandTimeout, execute)
        } else execute()
    }

    internal suspend fun withTermuxWorkspaces(
        identities: List<String>, run: suspend () -> TermuxRunResult,
    ): TermuxRunResult {
        val ordered = identities.distinct().sorted()
        suspend fun lock(index: Int): TermuxRunResult {
            if (index == ordered.size) return run()
            val identity = ordered[index]
            return projectLock(identity).withLock {
                if (hasCommandIn(identity) || managedProcesses?.activeForWorkspace(identity).orEmpty()
                        .any { it.kind != ManagedProcessKind.Preview }) {
                    return@withLock TermuxRunResult(error = "termux_workspace_busy")
                }
                val active = mirrorFor(identity) ?: throw MirrorFailure("workspace_unavailable")
                active.withExternalCommand {
                    externalRevisions[identity] = (externalRevisions[identity] ?: 0) + 1
                    lock(index + 1)
                }
            }
        }
        return lock(0)
    }

    private suspend fun prepareCommandWorktree(active: WorkspaceMirror): MirrorReady? {
        val identity = active.workspaceIdentity
        val preparation = withProjectLockBounded(identity) {
            if (hasCommandIn(identity)) return@withProjectLockBounded null to MirrorReady(active.worktree, dirty = false)
            (worktreePreparations[identity] ?: backgroundScope.async(start = CoroutineStart.LAZY) {
                active.prepare()
            }.also { pending ->
                worktreePreparations[identity] = pending
                pending.invokeOnCompletion { worktreePreparations.remove(identity, pending) }
            }) to null
        } ?: return active.worktree.takeIf { it.isDirectory }?.let { MirrorReady(it, dirty = true) }
        preparation.second?.let { return it }
        val pending = checkNotNull(preparation.first)
        val ready = withTimeoutOrNull(WORKSPACE_SYNC_TIMEOUT_MS) { pending.await() }
            ?: return active.worktree.takeIf { it.isDirectory }?.let { MirrorReady(it, dirty = true) }
        if (!ready.dirty) return ready
        return withProjectLockBounded(identity) { shellWorktree(active, identity, ready) }
            ?: active.worktree.takeIf { it.isDirectory }?.let { MirrorReady(it, dirty = true) }
    }

    private suspend fun runForeground(active: WorkspaceMirror, ready: MirrorReady, externalRevision: Long?, command: String, cwd: String,
                                      commandTimeout: Long, checkpointId: String?,
                                      onOutput: ((String, String) -> Unit)?): RuntimeCommandResult {
        val registry = managedProcesses
        var processId: String? = null
        var refusal = "workspace_unavailable"
        val turn = currentCoroutineContext()[TurnRunContext]
        val shell = currentShell()?.takeIf { it.workspace == active.workspaceIdentity }
        val state = shell?.state
        currentCoroutineContext()[ShellReview]?.let {
            if (it.state !== state) throw ActionNoLongerAuthorized("approval_changed")
        }
        val plan = try {
            withProjectLockBounded(active.workspaceIdentity) {
                val identity = active.workspaceIdentity
                if (currentCoroutineContext()[TurnRunContext] == null && selection.currentIdentity() != identity) {
                    refusal = "workspace_changed"
                    return@withProjectLockBounded null
                }
                val readings = governor.readings()
                registry?.setActiveLimit(effectiveSlots(readings.thermalStatus))
                commandGate(commandTimeout, readings)?.let {
                    refusal = it
                    return@withProjectLockBounded null
                }
                governor.commandStarted()
                val warning = toolchain.ensurePrepared()
                // A queued Termux writer can slip between preparation and this command's lease.
                val current = if (externalRevisions[identity] == externalRevision) ready else shellWorktree(active, identity)
                val directory = runtimeDirectory(current.worktree, cwd)
                if (state?.directoryKey != null && state.cwd == cwd && command.trim() != "rivet-reset" &&
                    worktreeCwdKey(directory.path) != state.directoryKey) {
                    refusal = "invalid_cwd"
                    return@withProjectLockBounded null
                }
                val baseEnvironment = environment(active, directory)
                val environment = (baseEnvironment.toList() + state?.exports.orEmpty().map { (k, v) -> "$k=$v" })
                    .distinctBy { it.substringBefore('=') }.toTypedArray()
                ForegroundPlan(active, identity, directory, environment, governor.memoryCapBytes(),
                    warning, CompletableDeferred(), checkpointId).also {
                    worktreeCommands.getOrPut(identity) { java.util.concurrent.ConcurrentHashMap.newKeySet() }.add(it.lease)
                }
            } ?: run {
                if (refusal == "workspace_unavailable") refusal = "project_timeout"
                null
            }
        } catch (e: CancellationException) {
            throw e
        } ?: return RuntimeCommandResult(cwd = cwd, sync = "not_started", error = refusal)

        val spool = outputCache.begin(plan.identity)
        val launchSignal = CompletableDeferred<Unit>()
        val dispatched = AtomicBoolean()
        val requested = if (shell != null && command.trim() == "rivet-session") {
            "command -p printf '%s\\n' 'Session on for this chat and project. Use history or rivet-reset.'"
        } else command
        val frame = if (requested == command) ShellFrame.forCommand(command, state) else null
        val running = backgroundScope.async(actionDispatchContext() + (frame ?: EmptyCoroutineContext)) {
            launchSignal.await()
            runShell(requested, plan.directory.absolutePath, plan.environment,
                timeoutMs = commandTimeout,
                memoryCap = plan.memoryCap,
                onOutput = { stdout, stderr ->
                    processId?.let { registry?.updateCommandOutput(it, stdout, stderr) }
                    onOutput?.invoke(stdout, stderr)
                },
                onChunk = { isStderr, bytes, count -> spool.append(isStderr, bytes, count) },
                onDispatch = { dispatched.set(true) },
                onStarted = { processId?.let { registry?.markCommandRunning(it) } },
            )
        }
        if (registry != null) {
            processId = registry.registerCommand(command, cwd, plan.identity, projectName(), running, started = false)
            if (processId == null) {
                running.cancel()
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { spool.finish(keep = false) }
                    releaseCommandWorktree(plan, sync = false)
                }
                return RuntimeCommandResult(cwd = cwd, sync = "not_started", error = "process_limit")
            }
        }
        val id = processId
        // The detached runner must still hear the owning chat's Stop. Cancelling
        // its job lets the native monitor reap the group and adopted children.
        fun stop() {
            if (id == null || registry?.stop(id) != true) running.cancel()
        }
        val unregister = currentCoroutineContext()[TurnRunContext]?.registerProcess(::stop)
        launchSignal.complete(Unit)
        var outcome: CommandOutput? = null
        var result: RuntimeCommandResult? = null
        try {
            outcome = running.await()
        } catch (cancelled: CancellationException) {
            stop()
            throw cancelled
        } finally {
            withContext(NonCancellable) {
                unregister?.invoke()
                running.cancelAndJoin()
                result = finishForeground(plan, id, cwd, outcome, spool, dispatched.get())
            }
        }
        var receipt = checkNotNull(result)
        if (shell != null && turn != null && com.kaiser.rivet.agent.actionIsCurrent()) {
            receipt = shell.complete(command, active.worktree, frame, receipt, turn.sensitive)
        }
        val pip = pipFailureHint(command, receipt)
        return if (pip != null) receipt.copy(toolchainWarning = pip) else receipt
    }

    private suspend fun shellWorktree(active: WorkspaceMirror, identity: String, prepared: MirrorReady? = null): MirrorReady {
        if (hasCommandIn(identity)) return MirrorReady(active.worktree, dirty = false)
        val ready = prepared ?: worktreePreparations[identity]?.let { pending ->
            withTimeoutOrNull(WORKSPACE_SYNC_TIMEOUT_MS) { pending.await() }
                ?: return MirrorReady(active.worktree, dirty = true)
        } ?: withTimeoutOrNull(WORKSPACE_SYNC_TIMEOUT_MS) { active.prepare() }
            ?: return MirrorReady(active.worktree, dirty = true)
        if (!ready.dirty) return ready
        val syncResult = try { boundedCommandSync(WORKSPACE_SYNC_TIMEOUT_MS) { active.sync() } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { MirrorSyncResult(MirrorSync.Failed) }
        if (syncResult.state == MirrorSync.Deferred) {
            scheduleDeferredSync(identity, active)
            return MirrorReady(active.worktree, dirty = true)
        }
        return withTimeoutOrNull(WORKSPACE_SYNC_TIMEOUT_MS) { active.prepare() }
            ?: MirrorReady(active.worktree, dirty = true)
    }

    private fun hasCommandIn(identity: String?): Boolean =
        identity != null && !worktreeCommands[identity].isNullOrEmpty()

    private suspend fun releaseCommandWorktree(plan: ForegroundPlan, sync: Boolean): CommandRelease =
        withContext(NonCancellable) {
            val locked = withProjectLockBounded(plan.identity, COMMAND_LOCK_TIMEOUT_MS) {
                var undoWarning: String? = null
                try {
                    worktreeCommands[plan.identity]?.let { leases ->
                        leases.remove(plan.lease)
                        if (leases.isEmpty()) worktreeCommands.remove(plan.identity)
                    }
                    val result = if (!sync || hasCommandIn(plan.identity)) null
                    else try {
                        boundedCommandSync(WORKSPACE_SYNC_TIMEOUT_MS) {
                            plan.mirror.sync(refreshWhenUnchanged = false) { paths ->
                                val id = plan.checkpointId ?: return@sync
                                val project = safFor(plan.identity)
                                val store = checkpoints(plan.identity)
                                val included = store.includedScope(project, paths)
                                try {
                                    store.captureScope(project, id, included, null, null)
                                    pendingScopePaths[id] = ScopedMutationPaths(paths, included)
                                } catch (e: CheckpointFailure) {
                                    if (e.code != "checkpoint_limit") throw e
                                    undoWarning = UNDO_LIMIT_WARNING
                                    pendingScopePaths.remove(id)
                                } catch (e: MirrorFailure) {
                                    if (e.code != "checkpoint_limit") throw e
                                    undoWarning = UNDO_LIMIT_WARNING
                                    pendingScopePaths.remove(id)
                                }
                            }
                        }
                    }
                    catch (e: CheckpointFailure) { MirrorSyncResult(MirrorSync.Failed, failure = e.code) }
                    catch (e: WorkspaceFailure) { MirrorSyncResult(MirrorSync.Failed, failure = e.reason.name.lowercase()) }
                    catch (e: MirrorFailure) { MirrorSyncResult(MirrorSync.Failed, e.path) }
                    catch (_: Exception) { MirrorSyncResult(MirrorSync.Failed) }
                    if (result?.state == MirrorSync.Deferred) scheduleDeferredSync(plan.identity, plan.mirror)
                    CommandRelease(result, undoWarning)
                } finally {
                    plan.lease.complete(Unit)
                }
            }
            if (locked != null) return@withContext locked
            // Another holder kept the project lock past the budget; still release the lease and defer sync.
            worktreeCommands[plan.identity]?.let { leases ->
                leases.remove(plan.lease)
                if (leases.isEmpty()) worktreeCommands.remove(plan.identity)
            }
            plan.lease.complete(Unit)
            if (sync) {
                scheduleDeferredSync(plan.identity, plan.mirror)
                CommandRelease(MirrorSyncResult(MirrorSync.Deferred, failure = "sync_timeout"))
            } else {
                CommandRelease(null)
            }
        }

    private suspend fun finishForeground(
        plan: ForegroundPlan,
        id: String?,
        cwd: String,
        output: CommandOutput?,
        spool: CommandOutputCache.Spool,
        dispatched: Boolean,
    ): RuntimeCommandResult? = withContext(NonCancellable + Dispatchers.IO) {
        val keepOutput = output != null && (output.stdoutTruncated || output.stderrTruncated ||
            CommandOutputCache.worthCaching(output.stdout, output.stderr))
        val spill = runCatching { spool.finish(keepOutput) }
        // Clear the live row before the slow mirror/checkpoint sync so a stopped or
        // timed-out command never stays listed as active while cleanup runs.
        if (output == null) {
            if (id != null) managedProcesses?.failCommand(id, stoppedBeforeStart = !dispatched)
        } else {
            val provisional = RuntimeCommandResult(output.exitCode, output.stdout, output.stderr,
                output.stdoutTruncated, output.stderrTruncated, output.timedOut, cwd,
                if (dispatched) "pending" else "not_started",
                tooManyChildren = output.tooManyChildren, memoryLimit = output.memoryLimit,
                stderrPresent = output.stderr.isNotEmpty(), outputId = spill.getOrNull())
            if (id != null) managedProcesses?.finishCommand(id, provisional)
        }
        val release = releaseCommandWorktree(plan, sync = dispatched)
        val sync = release.sync
        if (sync != null && id != null) managedProcesses?.setProjectSync(id, sync)
        if (output == null) return@withContext null
        if (output.memoryLimit) governor.recordStop("memory limit")
        else if (output.tooManyChildren) governor.recordStop("too many child processes")
        val result = RuntimeCommandResult(output.exitCode, output.stdout, output.stderr,
            output.stdoutTruncated, output.stderrTruncated, output.timedOut, cwd,
            sync?.state?.code ?: "pending", sync?.path, syncSkipped = sync?.skipped.orEmpty(),
            syncConflicts = sync?.conflicts.orEmpty(), vcsNote = worktreeVcsNote(plan.mirror.worktree),
            error = sync?.failure,
            tooManyChildren = output.tooManyChildren, memoryLimit = output.memoryLimit,
            stderrPresent = output.stderr.isNotEmpty(), outputId = spill.getOrNull(),
            outputWarning = if (spill.isFailure && keepOutput) "Full command output could not be saved." else null,
            toolchainWarning = plan.toolchainWarning, undoWarning = release.undoWarning)
        if (id != null) managedProcesses?.finishCommand(id, result)
        result
    }

    private suspend fun runShell(
        command: String,
        directory: String,
        environment: Array<String>,
        timeoutMs: Long?,
        memoryCap: Long?,
        onOutput: (String, String) -> Unit,
        onChunk: (Boolean, ByteArray, Int) -> Unit,
        onDispatch: () -> Unit,
        onStarted: () -> Unit,
    ): CommandOutput {
        suspend fun execute(effective: String) = coroutineScope {
            val env = toolchain.commandEnvironment(environment.toList(), coroutineContext.job) +
                terminalBridgeEnvironment()
            requireCurrentAction()
            markActionDispatched()
            onDispatch()
            val script = coroutineContext[ShellFrame]?.wrap(effective) ?: effective
            commandProcess.run(script, directory, env.toTypedArray(), timeoutMs, onOutput, memoryCap, onChunk, onStarted)
        }
        if (!toolchain.gitReady || !GitCommandAuth.needsAuth(command)) return execute(command)
        return gitCommands.withLock {
            requireCurrentAction()
            val credential = gitHub.refresh()
            try { execute(GitCommandAuth.authenticated(command, credential)) }
            finally { if (credential != null) gitHub.clearCredentialFile() }
        }
    }

    private fun retainBackgroundOutput(id: String, ring: ProcessLogRing) {
        drainedRings[id] = ring
        backgroundRings.remove(id)
        drainedOrder.add(id)
        while (drainedRings.size > 8) drainedOrder.poll()?.let(drainedRings::remove)
    }

    private suspend fun <T> withIdleWorktree(block: suspend () -> T): T {
        while (true) {
            val identity = selection.currentIdentity() ?: throw MirrorFailure("workspace_unavailable")
            val pending = projectLock(identity).withLock {
                if (selection.currentIdentity() != identity) return@withLock emptyList()
                val leases = worktreeCommands[identity].orEmpty()
                if (leases.isEmpty()) return block()
                leases.toList()
            }
            pending.joinAll()
        }
    }


    /** Plan §5 rule 14: the one plain terminal state sentence. */
    fun terminalStateLine(activeCount: Int): String = governor.stateLine(activeCount)

    internal fun cachedTerminalStateLine(activeCount: Int): String = governor.cachedStateLine(activeCount)

    /** One interactive shell: the command environment plus a folder-only prompt. */
    internal suspend fun openTerminal(job: Job): TerminalLaunch {
        val active = currentMirror() ?: return TerminalLaunch(error = "workspace_unavailable")
        return projectLock(active.workspaceIdentity).withLock { openTerminal(job, active) }
    }

    private suspend fun openTerminal(job: Job, active: WorkspaceMirror): TerminalLaunch = run {
        if (!TerminalStartGate.canAcceptManagedRegistration(job.isActive)) {
            return@run TerminalLaunch(error = "cancelled")
        }
        val readings = governor.readings()
        managedProcesses?.setActiveLimit(effectiveSlots(readings.thermalStatus))
        // No timeout inside the session; admission still treats it as a long-running job.
        commandGate(Long.MAX_VALUE, readings)?.let { code ->
            return@run TerminalLaunch(error = code)
        }
        governor.commandStarted()
        val readyCheck = try {
            projectDeadline(WORKSPACE_SYNC_TIMEOUT_MS) {
                val state = shellWorktree(active, active.workspaceIdentity)
                if (state.dirty) {
                    // A pending path does not make the last complete worktree
                    // unusable; open the terminal there instead of a dead end.
                    val fallback = active.worktree.takeIf { it.isDirectory }
                    if (fallback == null) null to "sync_failed"
                    else MirrorReady(fallback, dirty = false) to null
                } else state to null
            }
        } catch (_: ProjectDeadlineExceeded) {
            // The last complete worktree is still a usable terminal root. Never leave
            // the pane on a sync spinner just because SAF or the device is slow.
            val fallback = active.worktree.takeIf { it.isDirectory }
                ?: return@run TerminalLaunch(error = "sync_timeout")
            MirrorReady(fallback, dirty = false) to null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@run TerminalLaunch(error = "sync_failed")
        }
        readyCheck.second?.let { errorCode -> return@run TerminalLaunch(error = errorCode) }
        val ready = readyCheck.first ?: return@run TerminalLaunch(error = "sync_failed")
        val toolchainWarning = toolchain.ensurePrepared()
        val directory = try { runtimeDirectory(ready.worktree, "") }
        catch (_: MirrorFailure) { return@run TerminalLaunch(error = "sync_timeout") }
        val environment = terminalEnvironment(
            toolchain.commandEnvironment(environment(active, directory).toList(), job) + terminalBridgeEnvironment())
        val identity = active.workspaceIdentity
        val shell = if (toolchain.availability().busybox) {
            terminalShellPath(toolchain.binDir)
        } else SYSTEM_SHELL
        val managedId = managedProcesses?.let { registry ->
            if (!TerminalStartGate.canAcceptManagedRegistration(job.isActive)) {
                return@run TerminalLaunch(error = "cancelled")
            }
            registry.registerCommand("Terminal", "", identity, projectName(), job)
                ?: return@run TerminalLaunch(error = "process_limit")
        }
        TerminalLaunch(
            shellPath = shell,
            cwd = directory.absolutePath,
            environment = environment.toTypedArray(),
            managedId = managedId,
            workspaceIdentity = identity,
            memoryCapBytes = governor.memoryCapBytes(),
            notice = toolchainWarning,
        )
    }

    internal suspend fun syncTerminal(identity: String, turnOwned: Boolean = false): MirrorSyncResult? = projectLock(identity).withLock {
        if (!turnOwned && (mirrorIdentity != identity || selection.currentIdentity() != identity)) return@withLock null
        if (hasCommandIn(identity)) return@withLock MirrorSyncResult(MirrorSync.Conflict)
        try {
            boundedCommandSync(WORKSPACE_SYNC_TIMEOUT_MS) {
                (if (turnOwned) mirrorFor(identity) else mirror)?.sync()
                    ?: MirrorSyncResult(MirrorSync.NoChanges)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: MirrorFailure) { MirrorSyncResult(MirrorSync.Failed, e.path) }
        catch (_: Exception) { MirrorSyncResult(MirrorSync.Failed) }
    }

    private fun terminalBridgeEnvironment(): List<String> =
        terminalShimEnvironment(toolchain.terminalShimsReady) { terminalBridge.ensureStarted() }

    internal fun recordTerminalStop(reason: String) = governor.recordStop(reason)

    /** What the prompt may honestly claim about the shipped toolchain right now. */
    internal fun toolchainAvailability(): ToolchainAvailability = toolchain.availability()

    suspend fun gitStatus(): RepositoryStatus = gitInspection().status()

    suspend fun gitDiff(path: String): RepositoryDiff = gitInspection().diff(path)

    suspend fun beginCheckpoint(workspaceId: String, runId: String? = null,
                                sessionId: String? = null): String =
        beginMutationCheckpoints(workspaceId, runId, sessionId, 0, null).first

    internal suspend fun captureMutation(workspaceId: String, id: String?, runId: String?, sessionId: String?,
                                        sequence: Int, runSummary: String?, paths: Set<String>,
                                        absent: Set<String>): Pair<String, String?> =
        projectLock(workspaceId).withLock {
            val workspace = safFor(workspaceId)
            for (path in absent) {
                if (workspace.checkpointStat(WorkspacePath.parse(path)) != null) {
                    throw WorkspaceFailure(WorkspaceFailure.Reason.DUPLICATE)
                }
            }
            val store = checkpoints(workspaceId)
            val scoped = store.includedScope(workspace, paths)
            val turn = store.captureScope(workspace, id, scoped, runId, sessionId)
            pendingScopePaths[turn] = ScopedMutationPaths(paths, scoped)
            val run = if (runId != null && runSummary != null) {
                scopedRunSeals[turn] = sequence to runSummary
                turn
            } else null
            turn to run
        }

    internal suspend fun beginMutationCheckpoints(workspaceId: String, runId: String?, sessionId: String?,
                                                  sequence: Int, runSummary: String?): Pair<String, String?> =
        projectLock(workspaceId).withLock {
            val active = mirrorFor(workspaceId) ?: throw MirrorFailure("workspace_unavailable")
            val base = active.prepareCheckpoint(refreshExternal = !hasCommandIn(workspaceId))
            if (base.dirty) throw MirrorFailure("sync_required")
            val store = checkpoints(workspaceId)
            val runStore = runCheckpoints(workspaceId)
            val run = if (runSummary == null || runId == null) null else runStore.prepare(base, runId, sequence, runSummary)
            val turn = runPhase("checkpoint") { store.begin(base, runId, sessionId, run?.before.orEmpty()) }
            if (run != null) {
                val pending = backgroundScope.async(start = CoroutineStart.LAZY) {
                    try {
                        archiveLock(workspaceId).withLock { runStore.publishPrepared(run, store) }
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                }
                pendingRunArchives[run.id] = pending
                pending.start()
            }
            turn to run?.id
        }

    suspend fun finishCheckpoint(workspaceId: String, id: String): Boolean {
        val store = checkpoints(workspaceId)
        projectLock(workspaceId).withLock { store.finishRecorded(id) }?.let { return it }
        projectLock(workspaceId).withLock {
            val active = mirrorFor(workspaceId) ?: throw MirrorFailure("workspace_unavailable")
            val ready = active.prepare(refreshExternal = !hasCommandIn(workspaceId))
            if (ready.dirty) throw MirrorFailure("sync_required")
            return runPhase("checkpoint") { store.finish(id, ready.worktree) }
        }
    }

    suspend fun recordCheckpointPost(workspaceId: String, id: String, touched: Set<String>? = null) =
        projectLock(workspaceId).withLock {
            val store = checkpoints(workspaceId)
            if (store.record(id)?.scopedPaths != null) {
                val workspace = safFor(workspaceId)
                val planned = pendingScopePaths.remove(id)
                val extra = store.includedScope(workspace, touched.orEmpty() - planned?.requested.orEmpty())
                store.recordScope(id, workspace, planned?.included.orEmpty() + extra)
                return@withLock
            }
            val active = mirrorFor(workspaceId) ?: throw MirrorFailure("workspace_unavailable")
            val commandActive = hasCommandIn(workspaceId)
            val ready = if (touched == null || commandActive) active.prepare(refreshExternal = !commandActive)
                else checkpointPhase("mirror changed paths") { active.refreshTouchedFiles(touched) }
            if (ready.dirty) throw MirrorFailure("sync_required")
            runPhase("checkpoint") { store.recordPost(id, ready.worktree, touched) }
        }

    internal suspend fun recordSyncedCommandPost(workspaceId: String, id: String) {
        if (checkpoints(workspaceId).record(id)?.scopedPaths != null) {
            recordCheckpointPost(workspaceId, id)
            return
        }
        val recorded = projectLock(workspaceId).withLock {
            if (hasCommandIn(workspaceId)) return@withLock false
            val base = mirrorFor(workspaceId)?.syncedCheckpointBase() ?: return@withLock false
            runPhase("checkpoint") { checkpoints(workspaceId).recordPost(id, base) }
            true
        }
        if (!recorded) recordCheckpointPost(workspaceId, id)
    }

    suspend fun checkpointMatchesPost(workspaceId: String, id: String): Boolean = projectLock(workspaceId).withLock {
        val store = checkpoints(workspaceId)
        val record = store.record(id)
        record?.scopedPaths?.let { paths ->
            return@withLock !record.desynced && safCheckpointEntries(safFor(workspaceId), paths) == record.after
        }
        val active = mirrorFor(workspaceId) ?: throw MirrorFailure("workspace_unavailable")
        val ready = active.prepare(refreshExternal = !hasCommandIn(workspaceId))
        if (ready.dirty) throw MirrorFailure("sync_required")
        store.matchesPost(id, ready.worktree)
    }

    internal suspend fun checkpointManifest(
        workspaceId: String,
        id: String,
        scanLive: Boolean = false,
    ): Map<String, CheckpointEntry>? {
        val store = checkpoints(workspaceId)
        val record = store.record(id) ?: return null
        record.scopedPaths?.let {
            return if (scanLive) safCheckpointEntries(safFor(workspaceId), it) else record.after ?: record.before
        }
        if (scanLive) {
            val worktree = mirrorFor(workspaceId)?.worktree?.takeIf { it.isDirectory }
            if (worktree != null) {
                try {
                    return store.scanManifest(worktree)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        }
        return record.after ?: record.before
    }

    internal suspend fun checkpointBeforeManifest(workspaceId: String, id: String): Map<String, CheckpointEntry>? =
        checkpoints(workspaceId).record(id)?.before

    internal suspend fun readWorktreeFileBytes(
        workspaceId: String,
        relativePath: String,
        maxBytes: Int = 1024 * 1024,
    ): ByteArray? = withContext(Dispatchers.IO) {
        val parsed = try {
            WorkspacePath.parse(relativePath)
        } catch (_: WorkspaceFailure) {
            return@withContext null
        }
        if (parsed.isRoot) return@withContext null
        if (maxBytes > 0) {
            try {
                val project = safFor(workspaceId)
                val entry = project.stat(parsed)
                if (entry.directory || entry.size?.let { it > maxBytes } == true) return@withContext null
                val output = java.io.ByteArrayOutputStream()
                project.copyFileTo(parsed, output, maxBytes.toLong())
                return@withContext output.toByteArray()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        val root = mirrorFor(workspaceId)?.worktree?.takeIf { it.isDirectory } ?: return@withContext null
        val rootCanonical = try {
            root.canonicalFile
        } catch (_: Exception) {
            return@withContext null
        }
        val file = try {
            File(rootCanonical, parsed.value).canonicalFile
        } catch (_: Exception) {
            return@withContext null
        }
        if (!file.toPath().startsWith(rootCanonical.toPath()) || file == rootCanonical) {
            return@withContext null
        }
        if (!file.isFile || file.length() > maxBytes.toLong()) return@withContext null
        try {
            file.readBytes()
        } catch (_: Exception) {
            null
        }
    }

    suspend fun beginRunCheckpoint(workspaceId: String, runId: String, sequence: Int,
                                   summary: String, allowDirty: Boolean = false): String? {
        val (active, refresh) = projectLock(workspaceId).withLock {
            val active = mirrorFor(workspaceId) ?: throw MirrorFailure("workspace_unavailable")
            active to !hasCommandIn(workspaceId)
        }
        val ready = runPhase("mirror prepare") { active.prepare(refreshExternal = refresh) }
        if (ready.dirty && !allowDirty) throw MirrorFailure("sync_required")
        return archiveLock(workspaceId).withLock {
            projectLock(workspaceId).withLock {
                runPhase("checkpoint") { runCheckpoints(workspaceId).begin(ready.worktree, runId, sequence, summary) }
            }
        }
    }

    suspend fun finishRunCheckpoint(workspaceId: String, id: String) {
        scopedRunSeals.remove(id)?.let { (sequence, summary) ->
            val source = checkpoints(workspaceId)
            val record = source.record(id) ?: return
            archiveLock(workspaceId).withLock { runCheckpoints(workspaceId).publishScope(record, source, sequence, summary) }
            return
        }
        pendingRunArchives[id]?.let { pending ->
            val published = try { pending.await() } finally { pendingRunArchives.remove(id, pending) }
            if (!published) return
        }
        archiveLock(workspaceId).withLock {
            projectLock(workspaceId).withLock {
                val active = mirrorFor(workspaceId) ?: return
                val ready = active.prepare(refreshExternal = !hasCommandIn(workspaceId))
                runPhase("checkpoint") { runCheckpoints(workspaceId).finish(id, ready.worktree) }
            }
        }
    }

    suspend fun markCheckpointDesynced(workspaceId: String, id: String) {
        pendingScopePaths.remove(id)
        checkpoints(workspaceId).markDesynced(id)
    }

    suspend fun markRunCheckpointDesynced(workspaceId: String, id: String) {
        if (scopedRunSeals.remove(id) != null) return
        pendingRunArchives.remove(id)?.let { pending ->
            if (!pending.isCompleted) {
                pending.cancel()
                return
            }
            if (!pending.await()) return
        }
        archiveLock(workspaceId).withLock { runCheckpoints(workspaceId).markDesynced(id) }
    }

    suspend fun runCheckpointHistory(limit: Int = 100, workspaceId: String? = null): List<RunCheckpointInfo> = operations.withLock {
        val identity = workspaceId ?: selection.currentIdentity() ?: return@withLock emptyList()
        runCheckpoints(identity).history(limit)
    }

    suspend fun restoreRunCheckpoint(
        record: RunCheckpointInfo,
        undoRun: Boolean = false,
    ): RunCheckpointRestoreResult =
        withIdleWorktree {
            if (selection.currentIdentity() != record.workspace) throw MirrorFailure("workspace_changed")
            val store = runCheckpoints(record.workspace)
            if (record.scopedPaths != null) {
                val group = if (undoRun) store.forRun(record.runId).filter { it.scopedPaths != null }.ifEmpty { listOf(record) }
                    else listOf(record)
                val restored = store.restoreScopes(group, safFor(record.workspace))
                group.forEach(store::markRestored)
                return@withIdleWorktree RunCheckpointRestoreResult(restored, emptyList())
            }
            val active = currentMirror() ?: throw MirrorFailure("workspace_unavailable")
            var ready = active.prepare()
            val runRecords = if (undoRun) store.forRun(record.runId).ifEmpty { listOf(record) } else listOf(record)
            val stageOwner = runRecords.first()
            suspend fun stageTarget(worktree: File): RunCheckpointRestore =
                if (undoRun) store.stageRestoreRun(runRecords, worktree) else store.stageRestore(stageOwner, worktree)
            if (ready.dirty) {
                // Settle non-overlapping work first. If a same-path disagreement
                // remains, still run the checkpoint comparison so the panel can list
                // the files that stopped the restore instead of failing silently.
                val synced = active.sync()
                if (synced.state == MirrorSync.Conflict || synced.state == MirrorSync.Failed) {
                    val staged = stageTarget(ready.worktree)
                    if (staged.conflicts.isNotEmpty()) {
                        return@withIdleWorktree RunCheckpointRestoreResult(emptyList(), staged.conflicts)
                    }
                    store.discard(stageOwner)
                    throw MirrorFailure("sync_required", synced.path)
                }
                ready = active.prepare()
                if (ready.dirty) throw MirrorFailure("sync_required")
            }
            val staged = stageTarget(ready.worktree)
            if (staged.conflicts.isNotEmpty()) {
                return@withIdleWorktree RunCheckpointRestoreResult(emptyList(), staged.conflicts)
            }
            try {
                active.installCheckpoint(staged.stage)
                val synced = active.sync()
                if (synced.state == MirrorSync.Conflict || synced.state == MirrorSync.Failed) {
                    throw MirrorFailure("sync_failed", synced.path)
                }
                runRecords.forEach { store.markRestored(it) }
                RunCheckpointRestoreResult(staged.restored, emptyList())
            } catch (error: Exception) {
                store.discard(stageOwner)
                throw error
            }
        }

    suspend fun runCheckpointPruned(workspaceId: String? = null): Int = operations.withLock {
        val identity = workspaceId ?: selection.currentIdentity() ?: return@withLock 0
        runCheckpoints(identity).lastPruned
    }

    suspend fun checkpointHistory(limit: Int = 50): List<CheckpointRecord> = operations.withLock {
        val identity = selection.currentIdentity() ?: return@withLock emptyList()
        checkpoints(identity).history(limit)
    }

    suspend fun latestCheckpoint(workspaceId: String? = null): CheckpointRecord? = operations.withLock {
        val identity = workspaceId ?: selection.currentIdentity() ?: return@withLock null
        checkpoints(identity).latest()
    }

    suspend fun markUndoBarDismissed(id: String) = operations.withLock {
        val identity = selection.currentIdentity() ?: throw MirrorFailure("workspace_unavailable")
        checkpoints(identity).markBarDismissed(id)
    }

    suspend fun checkpointTurnChanges(record: CheckpointRecord): List<CheckpointChange> = operations.withLock {
        if (selection.currentIdentity() != record.workspace) throw MirrorFailure("workspace_changed")
        checkpoints(record.workspace).changes(record)
    }

    suspend fun undoLastCheckpoint(): MirrorSyncResult = withIdleWorktree {
        val identity = selection.currentIdentity() ?: throw MirrorFailure("workspace_unavailable")
        val store = checkpoints(identity)
        val record = store.latest() ?: throw CheckpointFailure("undo_unavailable")
        if (record.scopedPaths != null) {
            store.undoScope(record, safFor(identity))
            store.markUndone(record.id)
            return@withIdleWorktree MirrorSyncResult(MirrorSync.Ok)
        }
        val active = currentMirror() ?: throw MirrorFailure("workspace_unavailable")
        val ready = active.prepare(refreshExternal = !hasCommandIn(mirrorIdentity))
        if (ready.dirty) throw MirrorFailure("sync_required")
        val staged = store.stageUndo(record, ready.worktree)
        try { active.installCheckpoint(staged) }
        catch (failure: Exception) {
            try { withContext(NonCancellable) { store.discardStagedUndo(record.id) } }
            catch (cleanup: CancellationException) { throw cleanup }
            catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
            throw failure
        }
        val sync = try { active.sync() }
        catch (e: CancellationException) { throw e }
        catch (failure: Exception) {
            // Rivet's copy is restored but the project still holds the newer files.
            // Stop offering this Undo instead of repeating the same half-applied turn.
            try { withContext(NonCancellable) { store.markDesynced(record.id) } }
            catch (cleanup: CancellationException) { throw cleanup }
            catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
            throw CheckpointFailure("undo_desync")
        }
        if (sync.state == MirrorSync.Ok || sync.state == MirrorSync.NoChanges) store.markUndone(record.id)
        sync
    }

    private fun checkpoints(identity: String) = TurnCheckpoint(File(app.filesDir, "checkpoints"), identity)

    private fun runCheckpoints(identity: String) =
        RunCheckpointStore(File(app.filesDir, "run-checkpoints"), identity)

    private suspend fun gitInspection(): GitInspection {
        val active = activeMirror() ?: throw MirrorFailure("workspace_unavailable")
        val ready = active.prepare(refreshExternal = !hasCommandIn(active.workspaceIdentity))
        if (ready.dirty) throw MirrorFailure("sync_required")
        return GitInspection(ready.worktree)
    }

    suspend fun currentIdentity(): String? = selection.currentIdentity()

    suspend fun commandBlocker(): String? {
        if (managedProcesses?.canStartCommand() == false) return "process_limit"
        activeMirror() ?: return "workspace_unavailable"
        return null
    }

    fun clearCommandOutput(workspace: String) = outputCache.clearForWorkspace(workspace)

    fun cachedCommandOutput(id: String, workspace: String): CommandOutputCache.CachedOutput? {
        val cached = outputCache.get(id) ?: return null
        if (cached.workspace != workspace) return null
        return cached
    }

    suspend fun backgroundBlocker(): String? {
        if (managedProcesses?.canStartBackground() == false) return "process_limit"
        if (managedProcesses?.canStartCommand() == false) return "process_limit"
        commandGate(Long.MAX_VALUE, governor.readings())?.let { return it }
        activeMirror() ?: return "workspace_unavailable"
        return null
    }

    internal suspend fun spawnShellUserProcess(
        command: String,
        cwd: String,
        readyWaitMs: Long,
        readyPattern: String?,
        shell: ShizukuShellExecutor,
    ): BackgroundLaunch {
        if (command.isBlank() || '\u0000' in command ||
            command.toByteArray(Charsets.UTF_8).size > 8_192) {
            throw MirrorFailure("invalid_arguments")
        }
        if (readyWaitMs !in 0L..10_000L) throw MirrorFailure("invalid_arguments")
        val pattern = readyPattern?.takeIf { it.isNotBlank() }
        if (pattern != null && pattern.length > 256) throw MirrorFailure("invalid_arguments")
        if (!ShellUserDirectory.validCwd(cwd)) throw MirrorFailure("invalid_arguments")
        shell.blockReason?.let { throw ShizukuShellException(it) }
        val identity = selection.currentIdentity() ?: throw MirrorFailure("workspace_unavailable")
        val selected = selection.restore()?.first
        @Suppress("DEPRECATION")
        val sharedRoot = Environment.getExternalStorageDirectory()
        val directory = ShellUserDirectory.resolve(cwd, selected?.let { shellProjectRoot(it.tree) }, sharedRoot)
            ?: throw MirrorFailure("shizuku_cwd_unavailable")
        val readings = governor.readings()
        managedProcesses?.setActiveLimit(effectiveSlots(readings.thermalStatus))
        commandGate(Long.MAX_VALUE, readings)?.let { throw MirrorFailure(it) }
        val registry = managedProcesses ?: throw MirrorFailure("runtime_unavailable")
        if (!registry.canStartBackground()) throw MirrorFailure("process_limit")
        var job: Job? = null
        val id = registry.registerBackground(command, identity, projectName()) {
            job?.cancel(CancellationException("Stopped from Processes"))
        } ?: throw MirrorFailure("process_limit")
        try {
            if (!registry.ensureForegroundService(app)) {
                registry.finishBackground(id, ManagedProcessStatus.Failed, null)
                throw MirrorFailure("foreground_service_unavailable")
            }
        } catch (e: ActionNoLongerAuthorized) {
            registry.finishBackground(id, ManagedProcessStatus.Stopped, null)
            throw e
        } catch (e: CancellationException) {
            registry.finishBackground(id, ManagedProcessStatus.Stopped, null)
            throw e
        }
        val ring = ProcessLogRing().also { backgroundRings[id] = it }
        val runningJob = backgroundScope.launch(actionDispatchContext(), start = CoroutineStart.LAZY) {
            try {
                registry.markBackgroundRunning(id)
                val outcome = shell.run(command, directory.absolutePath, Int.MAX_VALUE.toLong() - 5_000L) { isStderr, bytes, count ->
                    ring.append(isStderr, bytes, count)
                    val output = ring.snapshot()
                    registry.updateBackgroundOutput(id, output.stdout, output.stderr)
                }
                val output = ring.snapshot()
                registry.updateBackgroundOutput(id, output.stdout, output.stderr)
                registry.finishBackground(id,
                    if (outcome.exitCode != 0 || outcome.timedOut) ManagedProcessStatus.Failed
                    else ManagedProcessStatus.Completed,
                    outcome.exitCode)
            } catch (_: ActionNoLongerAuthorized) {
                registry.finishBackground(id, ManagedProcessStatus.Stopped, null)
            } catch (e: CancellationException) {
                registry.finishBackground(id, ManagedProcessStatus.Stopped, null)
                throw e
            } catch (_: ShizukuShellException) {
                registry.finishBackground(id, ManagedProcessStatus.Failed, null)
            } catch (_: Exception) {
                registry.finishBackground(id, ManagedProcessStatus.Failed, null)
            } finally {
                retainBackgroundOutput(id, ring)
            }
        }
        job = runningJob
        runningJob.start()
        val deadline = System.currentTimeMillis() + readyWaitMs
        var matched = false
        while (System.currentTimeMillis() < deadline) {
            val snap = ring.snapshot()
            if (pattern == null || pattern in snap.stdout || pattern in snap.stderr) {
                matched = pattern != null || snap.stdout.isNotEmpty() || snap.stderr.isNotEmpty()
                if (matched) break
            }
            if (!runningJob.isActive) break
            kotlinx.coroutines.delay(50)
        }
        val info = registry.info(id, identity)
        val snap = ring.snapshot()
        val status = when (info?.status) {
            ManagedProcessStatus.Running, ManagedProcessStatus.Starting -> "running"
            ManagedProcessStatus.Completed -> "completed"
            ManagedProcessStatus.Stopped -> "stopped"
            ManagedProcessStatus.Failed -> "failed"
            else -> "running"
        }
        val stdout = snap.stdout.takeLast(ProcessLogRing.MAX_OUTPUT_CHARS)
        val stderr = snap.stderr.takeLast(ProcessLogRing.MAX_OUTPUT_CHARS)
        val stdoutTruncated = snap.out.start > 0 || stdout.length < snap.stdout.length
        val stderrTruncated = snap.err.start > 0 || stderr.length < snap.stderr.length
        return BackgroundLaunch(
            id, status,
            stdout,
            stderr,
            snap.stderrPresent,
            if (pattern != null) matched else null,
            info?.exitCode,
            stdoutTruncated = stdoutTruncated,
            stderrTruncated = stderrTruncated,
            stdoutEarliestByte = if (stdoutTruncated)
                (snap.out.end - stdout.toByteArray(Charsets.UTF_8).size).coerceAtLeast(snap.out.start) else snap.out.start,
            stderrEarliestByte = if (stderrTruncated)
                (snap.err.end - stderr.toByteArray(Charsets.UTF_8).size).coerceAtLeast(snap.err.start) else snap.err.start,
        )
    }

    suspend fun spawnProcess(
        command: String,
        cwd: String,
        readyWaitMs: Long,
        readyPattern: String?,
    ): BackgroundLaunch {
        if (command.isBlank() || '\u0000' in command ||
            command.toByteArray(Charsets.UTF_8).size > 8_192) {
            throw MirrorFailure("invalid_arguments")
        }
        if (readyWaitMs !in 0L..10_000L) throw MirrorFailure("invalid_arguments")
        val pattern = readyPattern?.takeIf { it.isNotBlank() }
        if (pattern != null && pattern.length > 256) throw MirrorFailure("invalid_arguments")
        val turnOwned = currentCoroutineContext()[TurnRunContext] != null
        val active = activeMirror() ?: throw MirrorFailure("workspace_unavailable")
        val launch: BackgroundPlan = projectLock(active.workspaceIdentity).withLock {
            val readings = governor.readings()
            managedProcesses?.setActiveLimit(effectiveSlots(readings.thermalStatus))
            commandGate(Long.MAX_VALUE, readings)?.let { throw MirrorFailure(it) }
            if (managedProcesses?.canStartBackground() == false) throw MirrorFailure("process_limit")
            val identity = active.workspaceIdentity
            val ready = shellWorktree(active, identity)
            val toolchainWarning = toolchain.ensurePrepared()
            val directory = runtimeDirectory(ready.worktree, cwd)
            val environment = environment(active, directory)
            BackgroundPlan(identity, directory.absolutePath, environment, command, toolchainWarning)
        }
        val identity = launch.identity
        val directory = launch.directory
        val environment = launch.environment
        val effectiveCommand = launch.command
        var job: Job? = null
        val registry = managedProcesses ?: throw MirrorFailure("runtime_unavailable")
        val id = registry.registerBackground(command, identity, projectName()) {
            job?.cancel(CancellationException("Stopped from Processes"))
        } ?: throw MirrorFailure("process_limit")
        try {
            if (!registry.ensureForegroundService(app)) {
                registry.finishBackground(id, ManagedProcessStatus.Failed, null)
                throw MirrorFailure("foreground_service_unavailable")
            }
        } catch (e: ActionNoLongerAuthorized) {
            registry.finishBackground(id, ManagedProcessStatus.Stopped, null)
            throw e
        } catch (e: CancellationException) {
            registry.finishBackground(id, ManagedProcessStatus.Stopped, null)
            throw e
        }
        val ring = ProcessLogRing().also { backgroundRings[id] = it }
        val dispatched = AtomicBoolean()
        val launchResult = CompletableDeferred<ActionNoLongerAuthorized?>()
        val runningJob = backgroundScope.launch(actionDispatchContext(), start = CoroutineStart.LAZY) {
            var outcome: CommandOutput? = null
            try {
                outcome = runShell(
                    effectiveCommand, directory, environment, timeoutMs = null,
                    onOutput = { _, _ ->
                        val output = ring.snapshot()
                        registry.updateBackgroundOutput(id, output.stdout, output.stderr)
                    },
                    onChunk = ring::append,
                    memoryCap = governor.memoryCapBytes(),
                    onDispatch = { dispatched.set(true) },
                    onStarted = {
                        registry.markBackgroundRunning(id)
                        launchResult.complete(null)
                    },
                )
            } catch (e: ActionNoLongerAuthorized) {
                registry.finishBackground(id, ManagedProcessStatus.Stopped, null)
                launchResult.complete(e)
            } catch (e: CancellationException) {
                registry.finishBackground(id, ManagedProcessStatus.Stopped, null)
                throw e
            } catch (_: Exception) {
                registry.finishBackground(id, ManagedProcessStatus.Failed, null)
            } finally {
                retainBackgroundOutput(id, ring)
                val output = ring.snapshot()
                registry.updateBackgroundOutput(id, output.stdout, output.stderr)
                outcome?.let {
                    if (it.memoryLimit) governor.recordStop("memory limit")
                    else if (it.tooManyChildren) governor.recordStop("too many child processes")
                    registry.finishBackground(
                        id,
                        if (it.exitCode != 0 || it.memoryLimit || it.tooManyChildren) ManagedProcessStatus.Failed
                        else ManagedProcessStatus.Completed,
                        it.exitCode,
                    )
                }
                if (dispatched.get()) withContext(NonCancellable) {
                    syncTerminal(identity, turnOwned)?.let { registry.setProjectSync(id, it) }
                }
            }
        }
        job = runningJob
        runningJob.invokeOnCompletion {
            if (!dispatched.get()) backgroundRings.remove(id)
            launchResult.complete(null)
        }
        if (registry.info(id, identity)?.status == ManagedProcessStatus.Starting) runningJob.start()
        else runningJob.cancel(CancellationException("Stopped before start"))
        try {
            launchResult.await()?.let { throw it }
        } catch (e: CancellationException) {
            if (!dispatched.get()) runningJob.cancel()
            throw e
        }
        if (!turnOwned) {
            val guard = backgroundScope.launch {
                selection.awaitIdentityChange(identity)
                job?.cancel(CancellationException("Workspace changed"))
            }
            runningJob.invokeOnCompletion { guard.cancel() }
        }
        val deadline = System.currentTimeMillis() + readyWaitMs
        var matched = false
        while (System.currentTimeMillis() < deadline) {
            val snap = ring.snapshot()
            if (pattern == null || pattern in snap.stdout || pattern in snap.stderr) {
                matched = pattern != null || snap.stdout.isNotEmpty() || snap.stderr.isNotEmpty()
                if (matched) break
            }
            if (!runningJob.isActive) break
            kotlinx.coroutines.delay(50)
        }
        val info = registry.info(id, identity)
        val snap = ring.snapshot()
        val status = when (info?.status) {
            ManagedProcessStatus.Running, ManagedProcessStatus.Starting -> "running"
            ManagedProcessStatus.Completed -> "completed"
            ManagedProcessStatus.Stopped -> "stopped"
            ManagedProcessStatus.Failed -> "failed"
            else -> "running"
        }
        val stdout = snap.stdout.takeLast(ProcessLogRing.MAX_OUTPUT_CHARS)
        val stderr = snap.stderr.takeLast(ProcessLogRing.MAX_OUTPUT_CHARS)
        val stdoutTruncated = snap.out.start > 0 || stdout.length < snap.stdout.length
        val stderrTruncated = snap.err.start > 0 || stderr.length < snap.stderr.length
        return BackgroundLaunch(
            id, status,
            stdout,
            stderr,
            snap.stderrPresent,
            if (pattern != null) matched else null,
            info?.exitCode,
            toolchainWarning = launch.toolchainWarning,
            stdoutTruncated = stdoutTruncated,
            stderrTruncated = stderrTruncated,
            stdoutEarliestByte = if (stdoutTruncated)
                (snap.out.end - stdout.toByteArray(Charsets.UTF_8).size).coerceAtLeast(snap.out.start) else snap.out.start,
            stderrEarliestByte = if (stderrTruncated)
                (snap.err.end - stderr.toByteArray(Charsets.UTF_8).size).coerceAtLeast(snap.err.start) else snap.err.start,
        )
    }

    suspend fun outputFor(processId: String, workspace: String): ProcessOutputSnapshot? {
        val info = managedProcesses?.info(processId, workspace) ?: return null
        if (info.kind != ManagedProcessKind.Background) return null
        val ring = backgroundRings[processId] ?: drainedRings[processId]
        val snap = ring?.snapshot()
        return ProcessOutputSnapshot(
            processId,
            info.status.name.lowercase(),
            info.exitCode,
            snap?.stdout ?: info.output,
            snap?.stderr.orEmpty(),
            snap?.stderrPresent ?: false,
            stdoutStart = snap?.out?.start ?: 0,
            stderrStart = snap?.err?.start ?: 0,
            stdoutEnd = snap?.out?.end,
            stderrEnd = snap?.err?.end,
            sync = info.projectSync,
            outputId = info.outputId,
        )
    }

    suspend fun startPreview(
        workspace: SafWorkspace,
        expectedWorkspace: String,
        projectLabel: String?,
        root: String,
        entry: String,
    ): PreviewLaunch {
        val registry = managedProcesses ?: throw MirrorFailure("runtime_unavailable")
        val turn = currentCoroutineContext()[TurnRunContext]
        val workspaceIdentity = if (turn == null) selection.currentIdentity() else turn.workspaceId
        if (workspaceIdentity != expectedWorkspace || workspace.tree.toString() != expectedWorkspace) {
            throw MirrorFailure("workspace_changed")
        }
        val paths = try { PreviewPaths.parse(root, entry) }
            catch (_: WorkspaceFailure) { throw MirrorFailure("invalid_path") }
            catch (_: IllegalArgumentException) { throw MirrorFailure("invalid_path") }
        val rootPath = paths.root
        val entryPath = paths.entry
        try {
            if (!workspace.stat(rootPath).directory) throw MirrorFailure("not_directory")
            val item = workspace.stat(entryPath)
            if (item.directory) throw MirrorFailure("not_file")
        } catch (e: CancellationException) { throw e
        } catch (e: WorkspaceFailure) { throw MirrorFailure(e.reason.name.lowercase()) }

        requireCurrentAction()
        if (turn == null) registry.stopForOtherWorkspaces(expectedWorkspace)
        val existing = registry.previewFor(expectedWorkspace, rootPath.value)
        if (existing?.url == null) registry.stopPreviewsForWorkspace(expectedWorkspace)
        if (existing?.url != null) {
            if (existing.entryPath == entryPath.value) {
                return PreviewLaunch(existing.id, existing.url, entryPath.value, reused = true)
            }
            return PreviewLaunch(
                existing.id,
                previewEntryUrl(existing.url, rootPath, entryPath),
                entryPath.value,
                reused = true,
            )
        }

        requireCurrentAction()
        val server = LocalPreviewServer(
            rootPath,
            entryPath,
            workspaceIsCurrent = { turn != null || selection.currentIdentity() == expectedWorkspace },
            stat = workspace::stat,
            copyTo = { path, output, limit -> workspace.copyFileTo(path, output, limit).size },
        )
        markActionDispatched()
        val url = try { server.start() }
            catch (e: CancellationException) { throw e
            } catch (_: Exception) { throw MirrorFailure("preview_unavailable") }
        // The thermal throttle is refreshed before the preview claims a slot, matching
        // the command path; it never stops an existing preview.
        registry.setActiveLimit(effectiveSlots(governor.readings().thermalStatus))
        val id = registry.registerPreview(
            expectedWorkspace, projectLabel, entryPath.value, url,
            rootPath = rootPath.value, stop = server::close,
        ) ?: run { server.close(); throw MirrorFailure("process_limit") }
        server.onWorkspaceInvalidated { registry.stop(id) }
        try {
            if (!registry.ensureForegroundService(app)) throw MirrorFailure("foreground_service_unavailable")
            registry.markPreviewRunning(id)
            return PreviewLaunch(id, url, entryPath.value, reused = false)
        } catch (_: ActionNoLongerAuthorized) {
            // Binding already happened. Close the listener without claiming it never started.
            registry.stop(id)
            throw MirrorFailure("preview_unavailable")
        } catch (e: CancellationException) {
            registry.stop(id)
            throw e
        } catch (e: MirrorFailure) {
            registry.stop(id)
            throw e
        } catch (_: Exception) {
            registry.stop(id)
            throw MirrorFailure("foreground_service_unavailable")
        }
    }

    fun startTurn(onStop: () -> Unit = {}): String? =
        managedProcesses?.startTurn(app, onStop)

    fun startTurn(title: String, onStop: () -> Unit,
                  onPause: (com.kaiser.rivet.agent.RunPauseReason) -> Unit,
                  onHostFailure: (() -> Unit)? = null): String? =
        managedProcesses?.startTurn(app, title, onStop, onPause, onHostFailure)

    fun finishTurn(id: String?) {
        if (id != null) managedProcesses?.finishTurn(id)
    }

    suspend fun retryPendingChanges(expectedWorkspace: String): MirrorSyncResult? = withIdleWorktree {
        mirrorFor(expectedWorkspace)?.sync()

    }

    suspend fun discardPendingChanges(expectedWorkspace: String): MirrorReady = withIdleWorktree {
        if (selection.currentIdentity() != expectedWorkspace) throw MirrorFailure("workspace_changed")
        // Explicit discard follows the viewed tree, including the selection checks
        // during materialization. A turn's captured mirror can run in the background.
        val active = currentMirror() ?: throw MirrorFailure("workspace_unavailable")
        if (mirrorIdentity != expectedWorkspace) throw MirrorFailure("workspace_changed")
        active.discardPendingChanges()
    }

    suspend fun awaitIdentityChange(identity: String) = selection.awaitIdentityChange(identity)

    private fun mirrorFor(identity: String): WorkspaceMirror? {
        val workspace = try { safFor(identity) }
        catch (_: Exception) { return null }
        return mirrors.computeIfAbsent(identity) { WorkspaceMirror(app, workspace) { true } }
    }

    private fun safFor(identity: String) = SafWorkspace(app.contentResolver, Uri.parse(identity), app)

    private suspend fun activeMirror(): WorkspaceMirror? {
        val run = currentCoroutineContext()[TurnRunContext] ?: return currentMirror()
        val identity = run.workspaceId ?: return null
        return mirrorFor(identity)
    }

    private suspend fun currentMirror(): WorkspaceMirror? {
        val selected = selection.restore()?.first ?: return null
        val identity = selected.tree.toString()
        if (selection.currentIdentity() != identity) throw MirrorFailure("workspace_changed")
        return synchronized(mirrors) {
            mirror?.takeIf { it.workspaceIdentity == identity }
                ?: WorkspaceMirror(app, selected) { selection.currentIdentity() == identity }.also { mirror = it }
        }
    }

    private fun environment(mirror: WorkspaceMirror, cwd: File): Array<String> {
        val home = mirror.home.apply { mkdirs() }
        if (!home.isDirectory || !home.canWrite()) throw MirrorFailure("storage")
        GitCredentialHelper.refresh(home, toolchain.binDir?.let { File(it, "gh") })
        // The mirror's temporary folder can sit on a stale or read-only volume; fall
        // back to the app cache so TMPDIR is always a writable directory.
        val mirrorTemporary = mirror.temporary.apply { mkdirs() }
        val temporary = if (mirrorTemporary.isDirectory && mirrorTemporary.canWrite()) mirrorTemporary
            else File(app.cacheDir, "runtime-tmp").apply { mkdirs() }
        if (!temporary.isDirectory || !temporary.canWrite()) throw MirrorFailure("storage")
        return (baseEnvironment(home, toolchain.path(), temporary, cwd) +
            "RIVET_WORKSPACE=${mirror.worktree.canonicalPath}").toTypedArray()
    }

    private fun runtimeDirectory(worktree: File, cwd: String): File {
        val path = WorkspacePath.parse(cwd)
        val target = File(worktree, path.value).canonicalFile
        val root = worktree.canonicalFile
        if (target != root && !target.path.startsWith(root.path + File.separator)) throw MirrorFailure("invalid_cwd")
        if (!target.isDirectory) throw MirrorFailure("invalid_cwd")
        return target
    }
}

internal const val SYSTEM_SHELL = "/system/bin/sh"

/** The BusyBox ash symlink when the farm is real, otherwise the platform shell. */
internal fun terminalShellPath(binDir: File?): String =
    binDir?.let { File(it, "ash") }?.takeIf { it.isFile }?.absolutePath ?: SYSTEM_SHELL

/** TERM, non-interactive pagers, and a folder-only, dollar prompt. */
internal fun terminalEnvironment(base: List<String>): List<String> {
    // No startup rc: Android's mksh rc can overwrite PS1 with its own login prompt.
    // Git defaults to a pager when stdout is a TTY; Android has no less(1), so pin cat.
    val kept = base.filterNot {
        it.startsWith("TERM=") || it.startsWith("PS1=") || it.startsWith("ENV=") ||
            it.startsWith("PAGER=") || it.startsWith("GIT_PAGER=") || it.startsWith("MANPAGER=")
    }
    return kept + "PAGER=cat" + "GIT_PAGER=cat" + "MANPAGER=cat" + "ENV=/dev/null" +
        "TERM=xterm-256color" + "PS1=${TerminalPrompt.PS1}"
}

/** A slow or uncooperative SAF sync must never block command completion past the budget. */
internal suspend fun boundedCommandSync(timeoutMs: Long, sync: suspend () -> MirrorSyncResult): MirrorSyncResult {
    val io = kotlinx.coroutines.CoroutineScope(currentCoroutineContext().minusKey(Job) + Dispatchers.IO)
    val task = io.async { sync() }
    val completed = withContext(Dispatchers.Default) {
        withTimeoutOrNull(timeoutMs) { Result.success(task.await()) }
    }
    if (completed != null) return completed.getOrThrow()
    task.cancel()
    withContext(NonCancellable) { withTimeoutOrNull(500L) { task.join() } }
    return MirrorSyncResult(MirrorSync.Deferred, failure = "sync_timeout")
}

internal suspend fun syncAfterCommand(sync: suspend () -> MirrorSyncResult): MirrorSyncResult =
    runPhase("sync") {
        try {
            sync()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            MirrorSyncResult(MirrorSync.Failed)
        }
    }
