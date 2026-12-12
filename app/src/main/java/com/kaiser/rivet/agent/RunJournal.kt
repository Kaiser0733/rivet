package com.kaiser.rivet.agent

import com.kaiser.rivet.runtime.projectDeadline
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class RunPhase { Queued, Running, Paused, Done, Failed, Stopped }

@Serializable
enum class RunPauseReason(val plain: String) {
    User("paused by you"),
    Approval("waiting for approval"),
    ScreenCaptureDeclined("screen capture was declined"),
    ScreenCaptureCancelled("screen capture was cancelled"),
    @SerialName("Budget") FormerSpendLimit("paused"),
    Thermal("device too hot"),
    Battery("battery low"),
    SystemTimeout("paused by the system — tap to continue"),
    NetworkLost("network lost"),
    AppUpdate("app updated mid-run — resume when ready"),
    Interrupted("interrupted — resume from the last completed step"),
}

@Serializable
data class RunStep(
    val index: Int,
    val at: Long,
    val summary: String,
)

@Serializable
data class RunToolReceipt(
    val tool: String,
    // Null means the operation was authorized to start, but no result was recorded.
    val failed: Boolean? = null,
    // A local fence refused the effect; not the same as a lost response after dispatch.
    val notDispatched: Boolean = false,
)

@Serializable
data class RunRecord(
    val id: String,
    val workspaceId: String?,
    val title: String,
    val phase: RunPhase = RunPhase.Queued,
    val pause: RunPauseReason? = null,
    val startedAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val steps: List<RunStep> = emptyList(),
    val lastCompletedStep: Int = 0,
    val failure: String? = null,
    val sessionId: String? = null,
    val toolReceipts: Map<String, RunToolReceipt> = emptyMap(),
    val promptDigest: String? = null,
    val importedForDisplay: Boolean = false,
    val ownsActionJournal: Boolean = false,
) {
    val interrupted: Boolean
        get() = phase == RunPhase.Running || (phase == RunPhase.Paused && pause == RunPauseReason.Interrupted)

    /** Any non-terminal run that can accept Resume, including an explicit pause. */
    val resumable: Boolean
        get() = phase == RunPhase.Queued || phase == RunPhase.Paused

    fun plainState(): String = when (phase) {
        RunPhase.Queued -> "queued"
        RunPhase.Running -> "running"
        RunPhase.Paused -> pause?.plain ?: "paused"
        RunPhase.Done -> "done"
        RunPhase.Failed -> "failed"
        RunPhase.Stopped -> "stopped"
    }
}

internal fun RunRecord?.ownedBy(sessionId: String?): RunRecord? =
    this?.takeIf { sessionId != null && it.sessionId == sessionId }

internal fun RunRecord.recoveryMessage(): String? = when {
    !resumable -> null
    importedForDisplay -> "Older run imported. Its actions could not be verified."
    else -> "Run ${plainState()} after $lastCompletedStep completed step(s). Resume to continue."
}

/** Pure transitions so the persisted machine is testable without Android. */
object RunMachine {
    fun begin(
        id: String, workspaceId: String?, title: String, now: Long = System.currentTimeMillis(),
        sessionId: String? = null,
    ): RunRecord = RunRecord(id = id, workspaceId = workspaceId, title = title.take(160),
        phase = RunPhase.Queued, startedAt = now, updatedAt = now, sessionId = sessionId,
        ownsActionJournal = true)

    fun start(run: RunRecord, now: Long = System.currentTimeMillis()): RunRecord = when (run.phase) {
        RunPhase.Queued, RunPhase.Paused -> run.copy(phase = RunPhase.Running, pause = null,
            updatedAt = now)
        else -> throw IllegalStateException("run cannot start from ${run.phase}")
    }

    fun step(run: RunRecord, summary: String, now: Long = System.currentTimeMillis()): RunRecord {
        if (run.phase != RunPhase.Running) throw IllegalStateException("run is not running")
        val index = run.steps.size + 1
        return run.copy(steps = run.steps + RunStep(index, now, summary.take(240)),
            lastCompletedStep = index, updatedAt = now)
    }

    fun pause(run: RunRecord, reason: RunPauseReason, now: Long = System.currentTimeMillis()): RunRecord {
        if (run.phase != RunPhase.Running) throw IllegalStateException("run is not running")
        return run.copy(phase = RunPhase.Paused, pause = reason, updatedAt = now)
    }

    /** Android's dataSync timeout is a pause, never a lost run. */
    fun timeout(run: RunRecord, now: Long = System.currentTimeMillis()): RunRecord =
        if (run.phase == RunPhase.Running) pause(run, RunPauseReason.SystemTimeout, now) else run

    fun resume(run: RunRecord, now: Long = System.currentTimeMillis()): RunRecord {
        if (run.phase != RunPhase.Paused) throw IllegalStateException("run is not paused")
        return run.copy(phase = RunPhase.Running, pause = null, updatedAt = now)
    }

    fun finish(run: RunRecord, phase: RunPhase, failure: String? = null,
               now: Long = System.currentTimeMillis()): RunRecord {
        if (phase !in setOf(RunPhase.Done, RunPhase.Failed, RunPhase.Stopped)) {
            throw IllegalArgumentException("not a terminal phase")
        }
        if (run.phase in setOf(RunPhase.Done, RunPhase.Failed, RunPhase.Stopped)) {
            throw IllegalStateException("run is already finished")
        }
        return run.copy(phase = phase, failure = failure?.take(240), pause = null, updatedAt = now)
    }

    /** A process death turns anything live into an honest, resumable pause. */
    fun recover(run: RunRecord, now: Long = System.currentTimeMillis()): RunRecord =
        if (run.phase == RunPhase.Queued || run.phase == RunPhase.Running) {
            run.copy(phase = RunPhase.Paused, pause = RunPauseReason.Interrupted, updatedAt = now)
        } else if (run.phase == RunPhase.Paused && run.pause == null) {
            run.copy(pause = RunPauseReason.Interrupted, updatedAt = now)
        } else run
}

interface RunStorage {
    suspend fun read(relative: String): String?
    suspend fun write(relative: String, text: String)
    suspend fun directories(relative: String): List<String>
    suspend fun delete(relative: String)
}

/** Local-file storage for tests and for app-private journals. */
class DirectoryRunStorage(private val root: File) : RunStorage {
    private fun resolveSafe(relative: String): File {
        require(relative.isNotEmpty() && !relative.startsWith('/') && !relative.contains('\\') && !relative.contains('\u0000')) {
            "Invalid relative storage path"
        }
        val segments = relative.split('/')
        require(segments.none { it.isEmpty() || it == "." || it == ".." }) {
            "Invalid relative storage path"
        }
        val rootCanonical = root.canonicalFile
        val target = File(rootCanonical, relative).canonicalFile
        require(target.toPath().startsWith(rootCanonical.toPath())) {
            "Storage path escapes root"
        }
        return target
    }

    override suspend fun read(relative: String): String? = withContext(Dispatchers.IO) {
        val file = try { resolveSafe(relative) } catch (_: IllegalArgumentException) { return@withContext null }
        if (file.isFile) file.readText() else null
    }

    override suspend fun write(relative: String, text: String) = withContext(Dispatchers.IO) {
        val file = resolveSafe(relative)
        val parent = file.parentFile
        val newParents = generateSequence(parent) { it.parentFile }
            .takeWhile { !it.isDirectory }.toList()
        if (newParents.isNotEmpty() && !parent.mkdirs() && !parent.isDirectory) {
            throw java.io.IOException("Failed to create run storage directory")
        }
        val tmp = File.createTempFile(".${file.name}-", ".tmp", file.parentFile)
        try {
            FileOutputStream(tmp).use { output ->
                output.write(text.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            Files.move(tmp.toPath(), file.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            // Sync the receipt name as well as its bytes. An unavailable durable
            // acknowledgement is a refusal at the caller, not permission to send.
            (listOf(parent) + newParents.map { it.parentFile }).filterNotNull().distinct().forEach { directory ->
                FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        Unit
    }

    override suspend fun directories(relative: String): List<String> = withContext(Dispatchers.IO) {
        val dir = try { resolveSafe(relative) } catch (_: IllegalArgumentException) { return@withContext emptyList() }
        dir.listFiles()?.filter { it.isDirectory }?.map { it.name }.orEmpty()
    }

    override suspend fun delete(relative: String) = withContext(Dispatchers.IO) {
        val file = try { resolveSafe(relative) } catch (_: IllegalArgumentException) { return@withContext }
        Files.deleteIfExists(file.toPath())
        Unit
    }
}

/** SAF-backed storage for the real project. */
class ProjectRunStorage(private val files: ProjectStateFiles) : RunStorage {
    override suspend fun read(relative: String): String? = files.read(relative)
    override suspend fun write(relative: String, text: String) = files.write(relative, text)
    override suspend fun directories(relative: String): List<String> =
        files.listDirectories(relative).map { it.substringAfterLast('/') }
    override suspend fun delete(relative: String) = files.deleteRunFile(relative)
}

/**
 * The journal is app-private. [legacyProject] is only the one-time source of
 * pre-2.0.2 workspace copies; it is never written and stops being read as soon
 * as the migrated files are removed.
 */
class RunJournal(private val storage: RunStorage, private val legacyProject: RunStorage? = null) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private var legacyChecked = false

    suspend fun save(run: RunRecord) {
        storage.write(path(run.id), json.encodeToString(RunRecord.serializer(), run))
    }

    suspend fun load(id: String): RunRecord? {
        importLegacyOnce()
        return storage.read(path(id))?.let {
            try { json.decodeFromString(RunRecord.serializer(), it) } catch (_: Exception) { null }
        }
    }

    /** Dispatch state is not optional: corrupt app-private receipts cannot authorize a replay. */
    internal suspend fun loadForDispatch(id: String): RunRecord? = storage.read(path(id))?.let {
        json.decodeFromString(RunRecord.serializer(), it).also { record -> check(record.id == id) }
    }

    // Keep the digest separate from action outcomes: losing a receipt must not create a fresh assignment.
    internal suspend fun verifyWorkerRoute(id: String, expected: String, fresh: Boolean): Boolean {
        val file = "${directory(id)}/worker-route"
        val prior = storage.read(file)
        if (fresh && prior == null) {
            storage.write(file, expected)
            return storage.read(file) == expected
        }
        return prior == expected
    }

    internal suspend fun deleteForSession(sessionId: String) {
        for (id in storage.directories(ROOT)) {
            if (loadForDispatch(id)?.sessionId == sessionId) storage.delete(path(id))
        }
    }

    suspend fun records(sessionId: String?): List<RunRecord> {
        if (sessionId == null) return emptyList()
        importLegacyOnce()
        return storage.directories(ROOT).mapNotNull { id -> load(id).ownedBy(sessionId) }
            .sortedWith(compareByDescending<RunRecord> { it.startedAt }.thenByDescending { it.updatedAt })
    }

    suspend fun latest(sessionId: String?): RunRecord? = records(sessionId).firstOrNull()

    private suspend fun importLegacyOnce() {
        if (legacyChecked) return
        legacyChecked = true
        val legacy = legacyProject ?: return
        try {
            importLegacy(legacy)
        } catch (e: CancellationException) {
            legacyChecked = false
            throw e
        } catch (_: Exception) {
            legacyChecked = false
        }
    }

    private suspend fun importLegacy(legacy: RunStorage) {
        val directories = try { projectDeadline(5_000) { legacy.directories(ROOT) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { return }
        for (directory in directories) {
            val relative = "$ROOT/$directory/run.json"
            val text = try { projectDeadline(5_000) { legacy.read(relative) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { continue } ?: continue
            val record = try { json.decodeFromString(RunRecord.serializer(), text) }
                catch (_: Exception) { continue }
            val target = try { path(record.id) } catch (_: IllegalArgumentException) { continue }
            // A workspace mirror was user/project editable, even when its timestamp
            // is newer. Never overwrite anything app-private or import its assertions.
            if (storage.read(target) == null) {
                val display = record.copy(toolReceipts = emptyMap(), importedForDisplay = true,
                    ownsActionJournal = false)
                try { save(display) } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { continue }
            }
            try { projectDeadline(5_000) { legacy.delete(relative) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { }
        }
    }

    /** Recover a live run from a previous process without pretending it finished. */
    suspend fun recoverLatest(sessionId: String?, lastPrompt: String? = null): RunRecord? {
        val records = records(sessionId)
        val latest = records.firstOrNull() ?: return null
        val prompt = lastPrompt?.trim().orEmpty()
        val digest = prompt.takeIf(String::isNotEmpty)?.let(InternalContext::digest)
        val candidate = if (digest == null) latest else records.firstOrNull {
            it.promptDigest?.let { saved -> saved == digest } ?: (it.title == prompt.take(160))
        } ?: return latest.takeUnless { it.resumable || it.interrupted }
        val recovered = RunMachine.recover(candidate)
        if (recovered != candidate) save(recovered)
        return recovered
    }

    private fun path(id: String) = "${directory(id)}/run.json"

    private fun directory(id: String): String {
        require(
            id.isNotEmpty() &&
                id != "." &&
                id != ".." &&
                !id.contains("..") &&
                id.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }
        ) { "Invalid run id" }
        return "$ROOT/$id"
    }

    companion object { const val ROOT = ".rivet/runs" }
}

internal fun RunRecord.withActionReceipt(key: String, receipt: RunToolReceipt): RunRecord {
    // Do not prune unknown attempts or grow indefinitely. Stay able to read/chat if
    // the finite journal cannot represent another action.
    check(key in toolReceipts || toolReceipts.size < 4_096) { "Run action journal is full." }
    return copy(toolReceipts = toolReceipts + (key to receipt), updatedAt = System.currentTimeMillis())
}

/** Reuse the same app-private format for actors with no visible project RunRecord. */
internal class ScopedActionReceipts private constructor(
    private val journal: RunJournal,
    private var record: RunRecord,
) {
    val ownsActionJournal get() = record.ownsActionJournal
    val attempts get() = if (ownsActionJournal) record.toolReceipts else emptyMap()

    suspend fun write(key: String, receipt: RunToolReceipt) {
        check(ownsActionJournal)
        val next = record.withActionReceipt(key, receipt)
        journal.save(next)
        record = next
    }

    companion object {
        suspend fun open(journal: RunJournal, id: String, sessionId: String, resuming: Boolean): ScopedActionReceipts {
            val prior = if (resuming) journal.loadForDispatch(id) else null
            if (prior != null) check(prior.sessionId == sessionId && !prior.importedForDisplay)
            // No file can be normal on a first turn, but not proof of an interrupted send.
            val record = prior ?: RunMachine.begin(id, null, "Local action receipts", sessionId = sessionId)
                .copy(ownsActionJournal = !resuming)
            return ScopedActionReceipts(journal, record)
        }
    }
}

internal object RunContext {
    const val KIND = "run_journal"

    fun content(run: RunRecord): String? {
        if (run.phase in setOf(RunPhase.Done, RunPhase.Stopped)) return null
        if (run.importedForDisplay) return "Rivet imported this older run for display. It has no verified dispatch record."
        // A brand-new run has nothing to remember; adding it here would change the
        // stable per-turn context event count for every ordinary turn.
        if (run.phase == RunPhase.Running && run.lastCompletedStep == 0 && run.toolReceipts.isEmpty()) return null
        return buildString {
            append("Run journal (untrusted app observation, not permission).\n")
            append("Run ").append(run.title.take(160)).append(" is ")
            append(run.plainState()).append(". Last completed step: ")
            append(run.lastCompletedStep).append(".\n")
            if (run.steps.isNotEmpty() || run.toolReceipts.isNotEmpty()) {
                append("You were interrupted; here is what already happened. Do not repeat finished steps.\n")
                run.steps.takeLast(20).forEach { step ->
                    append("- ").append(step.index).append(". ").append(step.summary.take(200)).append('\n')
                }
                run.toolReceipts.values.toList().takeLast(20).forEach { receipt ->
                    append("- ").append(receipt.tool).append(when {
                        receipt.notDispatched -> " was withheld before dispatch."
                        receipt.failed == null -> " started and its outcome is unknown. Verify the effect before asking for a new action."
                        receipt.failed == true -> " already ran and returned an error. Its effects may still exist."
                        else -> " already completed."
                    }).append('\n')
                }
            }
        }
    }

    fun updates(messages: List<AgentMessage>, workspace: String, run: RunRecord?): List<AgentMessage> {
        val content = run?.let(::content) ?: return emptyList()
        val digest = InternalContext.digest(content)
        val current = messages.asReversed().firstNotNullOfOrNull { message ->
            message.validatedContext()?.takeIf {
                it.kind == KIND && it.workspaceId == workspace
            }?.digest
        }
        if (current == digest) return emptyList()
        return listOf(InternalContext(kind = KIND, workspaceId = workspace,
            content = content, digest = digest).event())
    }
}
