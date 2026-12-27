package com.kaiser.rivet.runtime

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

class CheckpointFailure(val code: String) : Exception(code)

@Serializable
data class CheckpointEntry(val directory: Boolean, val size: Long = 0, val sha256: String? = null)

internal fun isAppCheckpointPath(path: String): Boolean =
    path == ".rivet/runs" || path.startsWith(".rivet/runs/") ||
        path == ".rivet/checkpoints" || path.startsWith(".rivet/checkpoints/")

// Deliberately small: directory patterns only, no negation, no `**`. That covers
// the generated trees (node_modules, build, dist, .gradle, target) that push a
// project past the entry cap, without a parser subtle enough to skip real source.
internal fun checkpointIgnorePatterns(lines: List<String>): List<String> = lines.mapNotNull { raw ->
    val line = raw.trim()
    if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) return@mapNotNull null
    line.trimStart('/').trimEnd('/').takeUnless { it.isEmpty() || it.contains("**") }
}

internal fun isCheckpointIgnored(path: String, patterns: List<String>): Boolean {
    if (patterns.isEmpty()) return false
    val segments = path.split('/')
    return patterns.any { pattern ->
        val wanted = pattern.split('/')
        // A one-part pattern matches a folder name at any depth, as Git does.
        if (wanted.size == 1) segments.any { checkpointSegmentMatches(wanted[0], it) }
        else segments.size >= wanted.size && wanted.indices.all {
            checkpointSegmentMatches(wanted[it], segments[it])
        }
    }
}

private fun checkpointSegmentMatches(pattern: String, segment: String): Boolean {
    if (pattern.isEmpty()) return false
    if (!pattern.contains('*')) return pattern == segment
    val regex = Regex(pattern.split('*').joinToString(".*") { Regex.escape(it) })
    return regex.matches(segment)
}

/**
 * Undo checkpoints exclude repository metadata, build output (both the worktree
 * `build` tree and any nested generated build directory), runtime scratch and the
 * app's own checkpoint journals. Rules only apply to directories, matching Git.
 */
internal fun isCheckpointExcludedPath(path: String, directory: Boolean, rules: List<String> = emptyList()): Boolean {
    if (path.isEmpty()) return false
    if (isVcsPath(path) || isRuntimeScratchPath(path) || isAppCheckpointPath(path)) return true
    if (path.split('/').any { it == "build" }) return true
    return directory && isCheckpointIgnored(path, rules)
}

@Serializable
data class CheckpointRecord(
    val id: String,
    val workspace: String,
    val createdAt: Long,
    val before: Map<String, CheckpointEntry>,
    val after: Map<String, CheckpointEntry>? = null,
    val complete: Boolean = false,
    val undone: Boolean = false,
    val runId: String? = null,
    // Set when Undo restored Rivet's copy but could not write it back to the
    // project. Not a success, so it is not recorded as `undone`.
    val desynced: Boolean = false,
    // Paths Undo cannot cover because they are not regular project content
    // (symlinks, sockets). Recorded so the gap is visible instead of implied.
    val skipped: List<String> = emptyList(),
    // The conversation that produced this turn. Null on records written before 1.4.3;
    // those bars stay hidden, while their checkpoints remain restorable from Tools.
    val sessionId: String? = null,
    // The user closed the banner. The checkpoint itself is untouched.
    val barDismissed: Boolean = false,
    val ignoresGoalProgress: Boolean = false,
    val objectArchive: Boolean = false,
    val runObjects: Set<String> = emptySet(),
    val scopedPaths: Set<String>? = null,
)

data class CheckpointChange(val path: String, val kind: String, val beforeSize: Long?, val afterSize: Long?)

/** One immutable pre-turn archive plus a post-turn fingerprint manifest. Both live in app storage. */
class TurnCheckpoint(private val storage: File, private val workspace: String) {
    private val directory = File(storage, sha256(workspace.toByteArray()))
    private val objects = CheckpointObjects(File(directory, ".objects"))
    private val fingerprints = FingerprintIndex(File(directory, ".fingerprints.json"))

    internal suspend fun captureScope(workspace: com.kaiser.rivet.workspace.SafWorkspace, id: String?,
                                      paths: Set<String>, runId: String?, sessionId: String?): String =
        withContext(Dispatchers.IO) {
            val previous = id?.let { readRecord(folder(it)) }
            val existing = previous?.scopedPaths.orEmpty()
            val snapshotRoot = java.nio.file.Files.createTempDirectory(directory.apply { mkdirs() }.toPath(), ".scope-").toFile()
            try {
                val current = safCheckpointEntries(workspace, paths, snapshotRoot) { !existing.coversCheckpointPath(it) }
                val priorPost = (previous?.after ?: previous?.before).orEmpty()
                val overlap = priorPost.filterKeys { paths.coversCheckpointPath(it) && existing.coversCheckpointPath(it) }
                if (current.filterKeys { existing.coversCheckpointPath(it) } != overlap) {
                    throw CheckpointFailure("undo_conflict")
                }
                val fresh = current.filterKeys { !existing.coversCheckpointPath(it) }
                val before = previous?.before.orEmpty() + fresh
                if (before.size > MAX_ENTRIES || before.values.sumOf { it.size } > MAX_CONTENT_BYTES) {
                    throw CheckpointFailure("checkpoint_limit")
                }
                captureObjects(snapshotRoot, fresh)
                val post = priorPost + fresh
                val checkpointId = previous?.id ?: UUID.randomUUID().toString()
                val record = previous ?: CheckpointRecord(checkpointId, this@TurnCheckpoint.workspace,
                    System.currentTimeMillis(), emptyMap(), runId = runId, sessionId = sessionId,
                    ignoresGoalProgress = true, objectArchive = true)
                val location = File(directory, checkpointId)
                if (previous == null && !location.mkdirs()) throw CheckpointFailure("storage")
                writeRecord(location, record.copy(before = before, after = post, scopedPaths = existing + paths))
                checkpointId
            } finally {
                removeTree(snapshotRoot)
            }
        }

    internal suspend fun recordScope(id: String, workspace: com.kaiser.rivet.workspace.SafWorkspace,
                                    touched: Set<String>) =
        withContext(Dispatchers.IO) {
            val location = folder(id)
            val record = readRecord(location)
            if (record.complete) throw CheckpointFailure("checkpoint_closed")
            if (touched.isEmpty()) return@withContext
            val included = includedScope(workspace, touched)
            if (included.isEmpty()) return@withContext
            val after = record.after.orEmpty().filterKeys { !included.coversCheckpointPath(it) } +
                safCheckpointEntries(workspace, included)
            if (after.size > MAX_ENTRIES || after.values.sumOf { it.size } > MAX_CONTENT_BYTES) {
                throw CheckpointFailure("checkpoint_limit")
            }
            writeRecord(location, record.copy(after = after, scopedPaths = requireNotNull(record.scopedPaths) + included))
        }

    internal suspend fun undoScope(record: CheckpointRecord, workspace: com.kaiser.rivet.workspace.SafWorkspace) =
        withContext(Dispatchers.IO) {
            objects.Reader().use {
                restoreSafCheckpoint(workspace, requireNotNull(record.scopedPaths), record.before,
                    requireNotNull(record.after), it)
            }
        }

    suspend fun begin(worktree: File, runId: String? = null,
                      sessionId: String? = null): String = withContext(Dispatchers.IO) {
        checkpointPhase("TurnCheckpoint.begin") {
            val skipped = mutableListOf<String>()
            val before = scan(worktree, storeObjects = true, skipped = skipped)
            publish(before, skipped, runId, sessionId)
        }
    }

    internal suspend fun begin(base: MirrorCheckpointBase, runId: String?, sessionId: String?,
                               runEntries: Map<String, CheckpointEntry> = emptyMap()): String =
        withContext(Dispatchers.IO) {
            checkpointPhase("TurnCheckpoint.begin") {
                val before = preparedEntries(base)
                val extra = runEntries - before.keys
                captureObjects(base.worktree, before + extra)
                publish(before, base.skipped, runId, sessionId, extra.values.mapNotNull(CheckpointEntry::sha256).toSet())
            }
        }

    private fun preparedEntries(base: MirrorCheckpointBase): Map<String, CheckpointEntry> {
        val ignored = ignoredDirectories(base.worktree)
        val entries = base.entries.filter { (path, entry) ->
            path != GOAL_PATH && !isCheckpointExcludedPath(path, entry.directory, ignored)
        }.toMutableMap()
        if (entries.keys.none { it.startsWith(".rivet/") }) entries.remove(".rivet")
        if (entries.size > MAX_ENTRIES || entries.values.sumOf { it.size } > MAX_CONTENT_BYTES) {
            throw CheckpointFailure("checkpoint_limit")
        }
        return entries
    }

    private suspend fun captureObjects(worktree: File, entries: Map<String, CheckpointEntry>) {
        val context = currentCoroutineContext()
        val buffer = ByteArray(64 * 1024)
        objects.Capture().use { capture ->
            for ((path, entry) in entries) {
                context.ensureActive()
                if (!entry.directory) capture.store(File(worktree, path), entry, buffer, context::ensureActive)
            }
            capture.publish()
        }
    }

    internal suspend fun linkObjects(target: CheckpointObjects, entries: Collection<CheckpointEntry>) =
        objects.linkInto(target, entries)

    private fun publish(before: Map<String, CheckpointEntry>, skipped: List<String>, runId: String?, sessionId: String?,
                        runObjects: Set<String> = emptySet()): String {
        val id = UUID.randomUUID().toString()
        val staging = File(directory, ".$id.tmp")
        if (!staging.mkdirs()) throw CheckpointFailure("storage")
        try {
            writeRecord(staging, CheckpointRecord(id, workspace, System.currentTimeMillis(), before,
                skipped = skipped, runId = runId, sessionId = sessionId, ignoresGoalProgress = true,
                objectArchive = true, runObjects = runObjects))
            Files.move(staging.toPath(), File(directory, id).toPath(), StandardCopyOption.ATOMIC_MOVE)
            return id
        } catch (error: Exception) {
            removeTree(staging)
            throw error
        }
    }

    suspend fun finish(id: String, worktree: File): Boolean = withContext(Dispatchers.IO) {
        val folder = folder(id)
        val record = readRecord(folder)
        if (record.complete) return@withContext record.before != record.after
        val after = scan(worktree, ignoresGoalProgress = record.ignoresGoalProgress)
        if (record.after != null && record.after != after) throw CheckpointFailure("undo_conflict")
        seal(folder, record, after)
    }

    internal suspend fun finishRecorded(id: String): Boolean? = withContext(Dispatchers.IO) {
        val folder = folder(id)
        val record = readRecord(folder)
        val after = record.after ?: return@withContext null
        if (record.desynced) throw CheckpointFailure("undo_conflict")
        if (record.complete) return@withContext record.before != after
        seal(folder, record, after)
    }

    private suspend fun seal(folder: File, record: CheckpointRecord, after: Map<String, CheckpointEntry>): Boolean {
        if (record.before == after) {
            removeTree(folder)
            return false
        }
        writeRecord(folder, record.copy(after = after, complete = true))
        prune()
        val live = directory.listFiles().orEmpty().asSequence().filter { it.isDirectory && !it.name.startsWith('.') }
            .mapNotNull { runCatching { readRecord(it) }.getOrNull() }.filter { it.objectArchive }
            .flatMap { it.before.values.asSequence().mapNotNull(CheckpointEntry::sha256) + it.runObjects.asSequence() }.toSet()
        objects.discardUnreferenced(live)
        return true
    }

    suspend fun recordPost(id: String, worktree: File, touched: Set<String>? = null) = withContext(Dispatchers.IO) {
        checkpointPhase("TurnCheckpoint.recordPost") {
            val folder = folder(id)
            val record = readRecord(folder)
            if (record.complete) throw CheckpointFailure("checkpoint_closed")
            val after = if (record.objectArchive && touched != null &&
                touched.none { it == ".rivetignore" || it == ".gitignore" }) {
                scanTouched(worktree, record.after ?: record.before, touched, record.ignoresGoalProgress)
            } else scan(worktree, ignoresGoalProgress = record.ignoresGoalProgress)
            writeRecord(folder, record.copy(after = after))
        }
    }

    internal suspend fun recordPost(id: String, base: MirrorCheckpointBase) = withContext(Dispatchers.IO) {
        val folder = folder(id)
        val record = readRecord(folder)
        if (record.complete) throw CheckpointFailure("checkpoint_closed")
        writeRecord(folder, record.copy(after = preparedEntries(base)))
    }

    private suspend fun scanTouched(
        root: File,
        before: Map<String, CheckpointEntry>,
        touched: Set<String>,
        ignoresGoalProgress: Boolean,
    ): Map<String, CheckpointEntry> {
        val after = before.toMutableMap()
        val index = fingerprints.scan()
        val context = currentCoroutineContext()
        val buffer = ByteArray(64 * 1024)
        val ignored = ignoredDirectories(root)
        for (raw in touched) {
            val path = validateEntryRelativePath(raw)
            if (isCheckpointExcludedPath(path, false, ignored) ||
                ignoresGoalProgress && path == GOAL_PATH) continue
            val file = File(root, path)
            val parents = generateSequence(file.parentFile) { it.parentFile }.takeWhile { it != root }
            if (parents.any { Files.isSymbolicLink(it.toPath()) }) throw CheckpointFailure("unsafe_entry")
            if (!Files.isRegularFile(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue
            after[path] = index.fingerprintLocal(root, path, buffer, context::ensureActive)
            var parent = file.parentFile
            while (parent != root && parent != null) {
                after[parent.relativeTo(root).invariantSeparatorsPath] = CheckpointEntry(true)
                parent = parent.parentFile
            }
        }
        index.finish(complete = false)
        return after
    }

    suspend fun matchesPost(id: String, worktree: File): Boolean = withContext(Dispatchers.IO) {
        val record = readRecord(folder(id))
        record.after == null || scan(worktree, ignoresGoalProgress = record.ignoresGoalProgress) == record.after
    }

    suspend fun record(id: String): CheckpointRecord? = withContext(Dispatchers.IO) {
        try {
            readRecord(folder(id))
        } catch (_: Exception) {
            null
        }
    }

    suspend fun scanManifest(worktree: File): Map<String, CheckpointEntry> = withContext(Dispatchers.IO) {
        scan(worktree)
    }

    suspend fun history(limit: Int = 50): List<CheckpointRecord> = withContext(Dispatchers.IO) {
        directory.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.mapNotNull { folder -> try { readRecord(folder) } catch (_: Exception) { null } }
            ?.sortedByDescending { it.createdAt }
            ?.take(limit.coerceIn(1, 200))
            .orEmpty()
    }

    suspend fun latest(): CheckpointRecord? = withContext(Dispatchers.IO) {
        directory.listFiles()?.mapNotNull { folder ->
            if (!folder.isDirectory || folder.name.startsWith('.')) null
            else try { readRecord(folder) } catch (_: Exception) { null }
        }?.filter { it.complete && it.after != null && !it.undone && !it.desynced }
            ?.maxByOrNull { it.createdAt }
    }

    suspend fun changes(record: CheckpointRecord): List<CheckpointChange> = withContext(Dispatchers.IO) {
        val after = record.after ?: return@withContext emptyList()
        (record.before.keys + after.keys).distinct().sorted().mapNotNull { path ->
            val old = record.before[path]
            val new = after[path]
            if (old == new) null else CheckpointChange(path,
                when { old == null -> "added"; new == null -> "deleted"; else -> "modified" },
                old?.takeUnless { it.directory }?.size, new?.takeUnless { it.directory }?.size)
        }
    }

    suspend fun stageUndo(record: CheckpointRecord, current: File): File = withContext(Dispatchers.IO) {
        if (record.undone || !record.complete || record.after == null) throw CheckpointFailure("undo_unavailable")
        if (scan(current, ignoresGoalProgress = record.ignoresGoalProgress) != record.after) throw CheckpointFailure("undo_conflict")
        val folder = folder(record.id)
        val stage = File(folder, "restore-worktree")
        if (stage.exists()) removeTree(stage)
        if (!stage.mkdirs()) throw CheckpointFailure("storage")
        try {
            if (record.objectArchive) restoreObjects(record, stage)
            else restoreZip(folder, stage)
            preserveGitDirectories(current, stage)
            preserveIgnoredDirectories(current, stage, record.before.keys)
            if (record.ignoresGoalProgress) {
                val goal = File(current, GOAL_PATH)
                if (Files.isRegularFile(goal.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isSymbolicLink(goal.parentFile!!.toPath())) {
                    goal.copyTo(File(stage, GOAL_PATH))
                }
            }
            if (scan(stage, ignoresGoalProgress = record.ignoresGoalProgress) != record.before) {
                throw CheckpointFailure("corrupt")
            }
            stage
        } catch (error: Exception) {
            removeTree(stage)
            throw error
        }
    }

    private suspend fun restoreObjects(record: CheckpointRecord, stage: File) {
        val context = currentCoroutineContext()
        val buffer = ByteArray(64 * 1024)
        objects.Reader().use { reader ->
            for ((raw, entry) in record.before) {
                context.ensureActive()
                val target = File(stage, validateEntryRelativePath(raw))
                if (entry.directory) target.mkdirs()
                else {
                    target.parentFile?.mkdirs()
                    reader.read(entry) { input ->
                        target.outputStream().use { output ->
                            while (true) {
                                context.ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun restoreZip(folder: File, stage: File) {
        ZipFile(File(folder, "before.zip")).use { archive ->
            val stageCanonical = stage.canonicalFile
            val entries = archive.entries()
            while (entries.hasMoreElements()) {
                currentCoroutineContext().ensureActive()
                val entry = entries.nextElement()
                val relative = validateEntryRelativePath(entry.name.removeSuffix("/"))
                if (isRuntimeScratchPath(relative)) continue
                val target = File(stageCanonical, relative)
                val targetCanonical = target.canonicalFile
                if (!targetCanonical.toPath().startsWith(stageCanonical.toPath()) ||
                    targetCanonical == stageCanonical) {
                    throw CheckpointFailure("corrupt")
                }
                if (entry.isDirectory) {
                    if (!targetCanonical.mkdirs() && !targetCanonical.isDirectory) {
                        throw CheckpointFailure("storage")
                    }
                } else {
                    val parent = targetCanonical.parentFile!!
                    if (!parent.isDirectory && !parent.mkdirs()) throw CheckpointFailure("storage")
                    archive.getInputStream(entry).use { input ->
                        FileOutputStream(targetCanonical).use { input.copyTo(it) }
                    }
                }
            }
        }
    }

    suspend fun markUndone(id: String) = withContext(Dispatchers.IO) {
        val folder = folder(id)
        val record = readRecord(folder)
        writeRecord(folder, record.copy(undone = true))
    }

    suspend fun markBarDismissed(id: String) = withContext(Dispatchers.IO) {
        val folder = folder(id)
        val record = readRecord(folder)
        writeRecord(folder, record.copy(barDismissed = true))
    }

    suspend fun discardStagedUndo(id: String) = withContext(Dispatchers.IO) {
        removeTree(File(folder(id), "restore-worktree"))
    }

    suspend fun markDesynced(id: String) = withContext(Dispatchers.IO) {
        val folder = folder(id)
        val record = readRecord(folder)
        writeRecord(folder, record.copy(desynced = true))
    }

    // Deliberately small: directory patterns only, no negation, no `**`. That covers
    // the generated trees (node_modules, build, dist, .gradle, target) that push a
    // project past the entry cap, without a parser subtle enough to skip real source.
    private fun ignoredDirectories(root: File): List<String> = checkpointIgnorePatterns(
        listOf(".rivetignore", ".gitignore").flatMap { name ->
            File(root, name).takeIf { it.isFile }?.readLines().orEmpty()
        },
    )

    internal suspend fun includedScope(workspace: com.kaiser.rivet.workspace.SafWorkspace,
                                       paths: Set<String>): Set<String> {
        if (paths.isEmpty()) return paths
        val rules = checkpointIgnoreRules(workspace)
        val included = linkedSetOf<String>()
        for (path in paths) {
            if (isCheckpointExcludedPath(path, false, emptyList())) continue
            if (isCheckpointIgnored(path.substringBeforeLast('/', ""), rules)) continue
            if (isCheckpointIgnored(path, rules) &&
                workspace.checkpointStat(com.kaiser.rivet.workspace.WorkspacePath.parse(path))?.directory == true) continue
            included += path
        }
        return included
    }

    private suspend fun scan(root: File, storeObjects: Boolean = false,
                             skipped: MutableList<String>? = null,
                             ignoresGoalProgress: Boolean = true): Map<String, CheckpointEntry> {
        if (!root.isDirectory || Files.isSymbolicLink(root.toPath())) throw CheckpointFailure("unsafe_entry")
        val index = fingerprints.scan()
        val buffer = ByteArray(64 * 1024)
        val entries = linkedMapOf<String, CheckpointEntry>()
        val context = currentCoroutineContext()
        val ignored = ignoredDirectories(root)
        var bytes = 0L
        (if (storeObjects) objects.Capture() else null).use { capture ->
            Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    context.ensureActive()
                    if (Files.isSymbolicLink(dir)) {
                        if (dir != root.toPath()) skipped?.add(relative(root, dir))
                        return FileVisitResult.SKIP_SUBTREE
                    }
                    if (dir != root.toPath() && dir.fileName.toString() == ".git") return FileVisitResult.SKIP_SUBTREE
                    if (dir != root.toPath() && relative(root, dir) in setOf(".rivet/runs", ".rivet/checkpoints")) {
                        // Run journals and run-checkpoint deltas change after a checkpoint's
                        // post snapshot; they are app state, not user files, and must not
                        // poison Undo.
                        return FileVisitResult.SKIP_SUBTREE
                    }
                    if (dir != root.toPath()) {
                        val path = relative(root, dir)
                        if (isCheckpointExcludedPath(path, true, ignored)) return FileVisitResult.SKIP_SUBTREE
                        // Defer `.rivet` until postVisitDirectory: when `.rivet` is created
                        // solely to hold skipped app state (`.rivet/runs`, `.rivet/checkpoints`),
                        // recording an empty `.rivet` directory poisons Undo after recordPost.
                        if (path != ".rivet") {
                            entries[path] = CheckpointEntry(true)
                        }
                    }
                    if (entries.size > MAX_ENTRIES) throw CheckpointFailure("checkpoint_limit")
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    context.ensureActive()
                    if (dir != root.toPath() && relative(root, dir) == ".rivet" &&
                        entries.keys.any { it.startsWith(".rivet/") }) {
                        entries[".rivet"] = CheckpointEntry(true)
                        if (entries.size > MAX_ENTRIES) throw CheckpointFailure("checkpoint_limit")
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    context.ensureActive()
                    if (file.fileName.toString() == ".git") return FileVisitResult.CONTINUE
                    if (!attrs.isRegularFile || Files.isSymbolicLink(file)) {
                        // Commands leave these behind (node_modules/.bin, venv/bin).
                        // Undo cannot cover them, so record the gap and checkpoint the rest.
                        skipped?.add(relative(root, file))
                        return FileVisitResult.CONTINUE
                    }
                    val path = relative(root, file)
                    if (ignoresGoalProgress && path == GOAL_PATH) return FileVisitResult.CONTINUE
                    if (isCheckpointExcludedPath(path, false, ignored)) return FileVisitResult.CONTINUE
                    bytes += attrs.size()
                    if (bytes > MAX_CONTENT_BYTES || entries.size >= MAX_ENTRIES) throw CheckpointFailure("checkpoint_limit")
                    val entry = index.fingerprintLocal(root, path, buffer, context::ensureActive)
                    capture?.store(file.toFile(), entry, buffer, context::ensureActive)
                    entries[path] = entry
                    return FileVisitResult.CONTINUE
                }
            })
            capture?.publish()
        }
        index.finish()
        return entries
    }

    private fun validateEntryRelativePath(raw: String): String {
        if (raw.isEmpty() || raw.startsWith('/') || raw.contains('\\') || raw.contains('\u0000')) {
            throw CheckpointFailure("corrupt")
        }
        val segments = raw.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." || it == ".git" }) {
            throw CheckpointFailure("corrupt")
        }
        return raw
    }

    private fun preserveIgnoredDirectories(current: File, stage: File, recordedPaths: Set<String>) {
        val ignored = ignoredDirectories(stage)
        val currentRoot = current.toPath()
        Files.walkFileTree(currentRoot, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (Files.isSymbolicLink(dir)) return FileVisitResult.SKIP_SUBTREE
                if (dir == currentRoot) return FileVisitResult.CONTINUE
                if (dir.fileName?.toString() == ".git") return FileVisitResult.SKIP_SUBTREE
                val rel = relative(current, dir)
                if (rel == ".rivet/runs" || rel == ".rivet/checkpoints") return FileVisitResult.SKIP_SUBTREE
                if (isCheckpointExcludedPath(rel, true, ignored)) {
                    if (!recordedPaths.contains(rel)) {
                        copyTreePreservingRegularEntries(dir, File(stage, rel).toPath())
                    }
                    return FileVisitResult.SKIP_SUBTREE
                }
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun copyTreePreservingRegularEntries(source: Path, target: Path) {
        Files.walkFileTree(source, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (Files.isSymbolicLink(dir)) return FileVisitResult.SKIP_SUBTREE
                Files.createDirectories(target.resolve(source.relativize(dir)))
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile && !Files.isSymbolicLink(file)) {
                    val dest = target.resolve(source.relativize(file))
                    dest.parent?.let { Files.createDirectories(it) }
                    Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING)
                }
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun preserveGitDirectories(current: File, stage: File) {
        Files.walkFileTree(current.toPath(), object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (dir.fileName?.toString() == ".git") {
                    copyTree(dir, File(stage, relative(current, dir)).toPath())
                    return FileVisitResult.SKIP_SUBTREE
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (file.fileName.toString() == ".git") {
                    val target = File(stage, relative(current, file))
                    target.parentFile!!.mkdirs()
                    Files.copy(file, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun copyTree(source: Path, target: Path) {
        Files.walkFileTree(source, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (Files.isSymbolicLink(dir)) throw CheckpointFailure("unsafe_entry")
                Files.createDirectories(target.resolve(source.relativize(dir)))
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (!attrs.isRegularFile || Files.isSymbolicLink(file)) throw CheckpointFailure("unsafe_entry")
                Files.copy(file, target.resolve(source.relativize(file)), StandardCopyOption.REPLACE_EXISTING)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun relative(root: File, path: Path): String =
        root.toPath().relativize(path).joinToString("/") { it.toString() }

    private fun folder(id: String): File {
        if (!Regex("[0-9a-fA-F-]{36}").matches(id)) throw CheckpointFailure("invalid_checkpoint")
        return File(directory, id)
    }

    private fun readRecord(folder: File): CheckpointRecord = try {
        val value = Json.decodeFromString<CheckpointRecord>(File(folder, "checkpoint.json").readText())
        if (value.workspace != workspace || value.id != folder.name) throw CheckpointFailure("corrupt")
        if (value.objectArchive) value else value.copy(
            before = value.before.filterKeys { !isRuntimeScratchPath(it) },
            after = value.after?.filterKeys { !isRuntimeScratchPath(it) },
        )
    } catch (error: CheckpointFailure) { throw error
    } catch (_: Exception) { throw CheckpointFailure("corrupt") }

    private fun writeRecord(folder: File, record: CheckpointRecord) {
        val next = File(folder, "checkpoint.next")
        FileOutputStream(next).use { output ->
            output.write(Json.encodeToString(CheckpointRecord.serializer(), record).toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        Files.move(next.toPath(), File(folder, "checkpoint.json").toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun prune() {
        val all = storage.listFiles().orEmpty().flatMap { it.listFiles().orEmpty().toList() }
            .filter { it.isDirectory && !it.name.startsWith('.') }
            .sortedByDescending { it.lastModified() }
        var retained = 0
        var total = 0L
        for (folder in all) {
            val size = if (File(folder, "before.zip").isFile) File(folder, "before.zip").length()
                else runCatching { readRecord(folder).before.values.sumOf { it.size } }.getOrDefault(0L)
            if (retained < MAX_RETAINED && total + size <= MAX_HISTORY_BYTES) {
                retained++
                total += size
            } else if (folder.lastModified() < System.currentTimeMillis() - PENDING_GRACE_MS ||
                try { Json.decodeFromString<CheckpointRecord>(File(folder, "checkpoint.json").readText()).complete }
                catch (_: Exception) { false }) {
                removeTree(folder)
            }
        }
    }

    private fun removeTree(root: File) {
        if (!root.exists()) return
        Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, error: java.io.IOException?): FileVisitResult {
                if (error != null) throw error
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    companion object {
        private const val GOAL_PATH = com.kaiser.rivet.agent.GoalDocument.PATH
        private const val MAX_ENTRIES = 50_000
        private const val MAX_CONTENT_BYTES = 500L * 1024 * 1024
        private const val MAX_HISTORY_BYTES = 500L * 1024 * 1024
        private const val MAX_RETAINED = 3
        private const val PENDING_GRACE_MS = 7L * 24 * 60 * 60 * 1000

        private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
            .digest(bytes).toHex()
    }
}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }
