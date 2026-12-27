package com.kaiser.rivet.runtime

import java.io.File
import java.io.FileOutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.eclipse.jgit.dircache.DirCache
import org.eclipse.jgit.dircache.DirCacheEntry
import org.eclipse.jgit.lib.CommitBuilder
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.eclipse.jgit.treewalk.FileTreeIterator
import org.eclipse.jgit.treewalk.TreeWalk

@Serializable
data class RunCheckpointInfo(
    val id: String,
    val runId: String,
    val workspace: String,
    val createdAt: Long,
    val sequence: Int,
    val summary: String,
    val gitRef: String? = null,
    val before: Map<String, CheckpointEntry>,
    val after: Map<String, CheckpointEntry>? = null,
    val delta: List<String> = emptyList(),
    val desynced: Boolean = false,
    val objectArchive: Boolean = false,
    val scopedPaths: Set<String>? = null,
)

data class RunCheckpointRestore(
    val stage: File,
    val restored: List<String>,
    val conflicts: List<String>,
)

/**
 * Run checkpoints are separate from the per-turn Undo archive. Git projects get a
 * commit on a hidden ref; non-git projects keep only the pre-change copies of files
 * that actually changed. Metadata lives in app storage, never in the user's history.
 */
class RunCheckpointStore(private val root: File, private val workspace: String,
                         private val maxBytes: Long = 500L * 1024 * 1024) {
    private val directory = File(root, sha256(workspace.toByteArray()))
    private val objects = CheckpointObjects(File(directory, ".objects"))
    private val fingerprints = FingerprintIndex(File(directory, ".fingerprints.json"))
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    internal suspend fun publishScope(record: CheckpointRecord, source: TurnCheckpoint, sequence: Int,
                                      summary: String) = withContext(Dispatchers.IO) {
        val run = record.runId ?: return@withContext
        val after = record.after ?: return@withContext
        if (record.before == after || record.desynced) return@withContext
        val changed = changedPaths(record.before, after).filter { record.before[it]?.directory == false }
        source.linkObjects(objects, changed.map(record.before::getValue))
        val location = File(directory, record.id)
        if (!location.mkdirs() && !location.isDirectory) throw CheckpointFailure("storage")
        write(location, RunCheckpointInfo(record.id, run, workspace, record.createdAt, sequence,
            summary.take(200), before = record.before, after = after, delta = changed,
            objectArchive = true, scopedPaths = record.scopedPaths))
        prune(after)
    }

    internal suspend fun restoreScopes(records: List<RunCheckpointInfo>,
                                      workspace: com.kaiser.rivet.workspace.SafWorkspace): List<String> =
        withContext(Dispatchers.IO) {
            val paths = linkedSetOf<String>()
            val before = mutableMapOf<String, CheckpointEntry>()
            val after = mutableMapOf<String, CheckpointEntry>()
            for (record in records.sortedWith(compareBy(RunCheckpointInfo::sequence, RunCheckpointInfo::createdAt))) {
                val scope = requireNotNull(record.scopedPaths)
                for ((path, entry) in record.before) {
                    if (!paths.coversCheckpointPath(path)) before[path] = entry
                }
                after.keys.removeAll { scope.coversCheckpointPath(it) }
                after.putAll(requireNotNull(record.after))
                paths.addAll(scope)
            }
            objects.Reader().use { restoreSafCheckpoint(workspace, paths, before, after, it) }
        }

    @Volatile var lastPruned: Int = try {
        File(directory, "pruned").readText().toInt()
    } catch (_: Exception) { 0 }
        private set

    suspend fun begin(worktree: File, runId: String, sequence: Int, summary: String): String =
        withContext(Dispatchers.IO) {
            val id = UUID.randomUUID().toString()
            val folder = File(directory, id)
            val before = scan(worktree, storeObjects = true)
            if (!folder.mkdirs()) throw CheckpointFailure("storage")
            val gitRef = if (isGit(worktree)) {
                try { GitCheckpoint.commit(worktree, ref(runId, sequence), "Rivet checkpoint $runId/$sequence") }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            } else null
            val deltaPaths = if (gitRef == null) {
                before.keys
            } else {
                GitCheckpoint.missingPaths(
                    worktree,
                    gitRef,
                    before.filterValues { !it.directory }.keys,
                )
            }
            try {
                val delta = deltaPaths.filter { before[it]?.directory == false }
                write(folder, RunCheckpointInfo(id, runId, workspace, System.currentTimeMillis(), sequence,
                    summary.take(200), gitRef, before, delta = delta, objectArchive = true))
                id
            } catch (e: Exception) {
                removeTree(folder)
                throw e
            }
        }

    suspend fun finish(id: String, worktree: File): Boolean = withContext(Dispatchers.IO) {
        val folder = folder(id)
        val record = read(folder)
        if (record.after != null) return@withContext record.before != record.after
        val after = scan(worktree)
        if (record.before == after) {
            removeTree(folder)
            prune(after)
            return@withContext false
        }
        val changed = changedPaths(record.before, after)
        val delta = if (record.objectArchive) changed.filter { record.before[it]?.directory == false }
            else retainOnly(folder, changed)
        write(folder, record.copy(after = after, delta = delta))
        prune(after)
        true
    }

    internal fun prepare(
        base: MirrorCheckpointBase,
        runId: String,
        sequence: Int,
        summary: String,
    ): RunCheckpointInfo? {
        val rules = ignoreRules(base.worktree)
        val before = base.entries.filter { (path, entry) ->
            !isAppCheckpointPath(path) && !ignored(path, entry.directory, rules)
        }
        val files = before.filterValues { !it.directory }
        if (files.values.distinctBy { it.sha256 }.sumOf { it.size } > maxBytes) return null
        return RunCheckpointInfo(UUID.randomUUID().toString(), runId, workspace, System.currentTimeMillis(), sequence,
            summary.take(200), null, before, delta = files.keys.toList(), objectArchive = true)
    }

    internal suspend fun publishPrepared(info: RunCheckpointInfo, source: TurnCheckpoint) {
        source.linkObjects(objects, info.before.values)
        val folder = File(directory, info.id)
        if (!folder.mkdirs()) throw CheckpointFailure("storage")
        try {
            currentCoroutineContext().ensureActive()
            write(folder, info)
        } catch (e: Exception) {
            removeTree(folder)
            throw e
        }
    }

    suspend fun history(limit: Int = 100): List<RunCheckpointInfo> = withContext(Dispatchers.IO) {
        directory.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith('.') }
            .mapNotNull { try { read(it) } catch (_: Exception) { null } }
            .filter { !it.desynced && it.after != null }
            .sortedByDescending { it.createdAt }
            .take(limit.coerceIn(1, 500))
    }

    suspend fun markDesynced(id: String) = withContext(Dispatchers.IO) {
        val folder = folder(id)
        write(folder, read(folder).copy(desynced = true))
    }

    suspend fun latestForRun(runId: String): RunCheckpointInfo? = withContext(Dispatchers.IO) {
        history().firstOrNull { it.runId == runId }
    }

    suspend fun forRun(runId: String): List<RunCheckpointInfo> = withContext(Dispatchers.IO) {
        directory.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith('.') }
            .mapNotNull { try { read(it) } catch (_: Exception) { null } }
            .filter { !it.desynced && it.after != null && it.runId == runId }
            .sortedBy { it.sequence }
    }

    /**
     * Builds a full replacement worktree for the mirror installer. Only paths Rivet
     * changed are touched; an external change on one of them is a conflict, never an
     * overwrite.
     */
    suspend fun stageRestore(record: RunCheckpointInfo, worktree: File): RunCheckpointRestore =
        withContext(Dispatchers.IO) {
            val after = record.after ?: throw CheckpointFailure("undo_unavailable")
            stageSnapshotRestore(
                stageId = record.id,
                beforeMap = record.before,
                afterMap = after,
                worktree = worktree,
            ) { path -> readBefore(record, path, worktree) }
        }

    /**
     * Stages a net rollback across every completed step in a run: checks conflicts against
     * the latest step's post-state and restores each changed path to the earliest step's
     * pre-run state.
     */
    suspend fun stageRestoreRun(records: List<RunCheckpointInfo>, worktree: File): RunCheckpointRestore =
        withContext(Dispatchers.IO) {
            val ordered = records.filter { !it.desynced && it.after != null }.sortedBy { it.sequence }
            if (ordered.isEmpty()) throw CheckpointFailure("undo_unavailable")
            if (ordered.size == 1) {
                val single = ordered.single()
                return@withContext stageSnapshotRestore(
                    stageId = single.id,
                    beforeMap = single.before,
                    afterMap = single.after!!,
                    worktree = worktree,
                ) { path -> readBefore(single, path, worktree) }
            }
            val earliest = ordered.first()
            val latest = ordered.last()
            stageSnapshotRestore(
                stageId = earliest.id,
                beforeMap = earliest.before,
                afterMap = latest.after!!,
                worktree = worktree,
            ) { path ->
                ordered.firstNotNullOfOrNull { rec ->
                    if (rec.before[path] == earliest.before[path]) readBefore(rec, path, worktree)
                    else null
                }
            }
        }

    private suspend fun stageSnapshotRestore(
        stageId: String,
        beforeMap: Map<String, CheckpointEntry>,
        afterMap: Map<String, CheckpointEntry>,
        worktree: File,
        readBytes: (String) -> ByteArray?,
    ): RunCheckpointRestore {
        val current = scan(worktree)
        val changed = changedPaths(beforeMap, afterMap)
        val conflicts = changed.filter { current[it] != afterMap[it] }
        if (conflicts.isNotEmpty()) return RunCheckpointRestore(File(""), emptyList(), conflicts)
        val stage = File(folder(stageId), "restore-worktree")
        if (stage.exists()) removeTree(stage)
        copyTree(worktree, stage)
        for (path in changed.sortedDescending()) {
            val target = File(stage, path)
            val before = beforeMap[path]
            when {
                before == null -> removeTree(target)
                before.directory -> {
                    if (target.exists() && !target.isDirectory) removeTree(target)
                    target.mkdirs()
                }
                else -> if (target.isDirectory) removeTree(target)
            }
        }
        for (path in changed) {
            val before = beforeMap[path] ?: continue
            if (before.directory) continue
            val target = File(stage, path)
            val bytes = readBytes(path) ?: throw CheckpointFailure("corrupt")
            target.parentFile?.mkdirs()
            FileOutputStream(target).use { it.write(bytes) }
        }
        return RunCheckpointRestore(stage, changed, emptyList())
    }

    fun discard(record: RunCheckpointInfo) {
        removeTree(File(folder(record.id), "restore-worktree"))
    }

    fun markRestored(record: RunCheckpointInfo) {
        write(folder(record.id), record.copy(summary = "${record.summary} · restored"))
    }

    private fun readBefore(record: RunCheckpointInfo, path: String, worktree: File): ByteArray? {
        val ref = record.gitRef
        if (ref != null) {
            GitCheckpoint.read(worktree, ref, path)?.let { return it }
        }
        if (record.objectArchive && path in record.delta) {
            val entry = record.before[path]?.takeUnless { it.directory } ?: return null
            return objects.Reader().use { it.bytes(entry) }
        }
        val source = File(folder(record.id), "delta/$path")
        return if (source.isFile) source.readBytes() else null
    }

    private fun retainOnly(folder: File, changed: List<String>): List<String> {
        val delta = File(folder, "delta")
        if (!delta.exists()) return emptyList()
        val wanted = changed.toSet()
        val retained = mutableListOf<String>()
        Files.walkFileTree(delta.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                val relative = delta.toPath().relativize(file).joinToString("/")
                if (relative !in wanted) {
                    Files.delete(file)
                } else {
                    retained.add(relative)
                }
                return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, error: java.io.IOException?): FileVisitResult {
                if (dir != delta.toPath() && dir.toFile().list().isNullOrEmpty()) Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
        return retained
    }

    private suspend fun prune(warm: Map<String, CheckpointEntry>) {
        val context = currentCoroutineContext()
        val records = directory.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith('.') }
            .mapNotNull { try { read(it) to it } catch (_: Exception) { null } }
            .sortedByDescending { it.first.createdAt }
        var total = 0L
        var removed = 0
        val retainedObjects = mutableSetOf<String>()
        for ((record, folder) in records) {
            context.ensureActive()
            val candidates = if (record.objectArchive) {
                val entries = if (record.after == null) record.before.values
                    else record.delta.mapNotNull(record.before::get)
                entries.filter { it.sha256 != null && it.sha256 !in retainedObjects }.distinctBy { it.sha256 }
            } else emptyList()
            val size = folderSize(folder) + candidates.sumOf { it.size }
            if (total + size <= maxBytes) {
                total += size
                candidates.mapNotNullTo(retainedObjects, CheckpointEntry::sha256)
            } else {
                removeTree(folder)
                removed++
            }
        }
        for (entry in warm.values) {
            context.ensureActive()
            val hash = entry.sha256 ?: continue
            if (hash !in retainedObjects && total + entry.size <= maxBytes && objects.contains(entry)) {
                retainedObjects += hash
                total += entry.size
            }
        }
        objects.discardUnreferenced(retainedObjects, maxBytes)
        lastPruned += removed
        try { File(directory, "pruned").writeText(lastPruned.toString()) } catch (_: Exception) { }
    }

    private fun folder(id: String): File {
        if (!Regex("[0-9a-fA-F-]{36}").matches(id)) throw CheckpointFailure("invalid_checkpoint")
        return File(directory, id)
    }

    private fun read(folder: File): RunCheckpointInfo {
        val value = json.decodeFromString<RunCheckpointInfo>(File(folder, "checkpoint.json").readText())
        if (value.workspace != workspace || value.id != folder.name) throw CheckpointFailure("corrupt")
        return if (value.objectArchive) value else value.copy(
            before = value.before.filterKeys { !isRuntimeScratchPath(it) },
            after = value.after?.filterKeys { !isRuntimeScratchPath(it) },
            delta = value.delta.filterNot(::isRuntimeScratchPath),
        )
    }

    private fun write(folder: File, value: RunCheckpointInfo) {
        val next = File(folder, "checkpoint.next")
        FileOutputStream(next).use { output ->
            output.write(json.encodeToString(RunCheckpointInfo.serializer(), value).toByteArray())
            output.fd.sync()
        }
        val target = File(folder, "checkpoint.json").toPath()
        try {
            Files.move(next.toPath(), target, StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(next.toPath(), target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private suspend fun scan(root: File, storeObjects: Boolean = false): Map<String, CheckpointEntry> {
        val index = fingerprints.scan()
        val buffer = ByteArray(64 * 1024)
        val context = currentCoroutineContext()
        val entries = linkedMapOf<String, CheckpointEntry>()
        var bytes = 0L
        val seen = mutableSetOf<String>()
        val rules = ignoreRules(root)
        if (!root.isDirectory) return entries
        (if (storeObjects) objects.Capture() else null).use { capture ->
            Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    context.ensureActive()
                    val path = relative(root, dir)
                    if (isRuntimeScratchPath(path) || path == ".git" || path == ".rivet/runs" ||
                        path == ".rivet/checkpoints" ||
                        (path.isNotEmpty() && ignored(path, true, rules))) return FileVisitResult.SKIP_SUBTREE
                    if (path.isNotEmpty()) entries[path] = CheckpointEntry(true)
                    return FileVisitResult.CONTINUE
                }
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    context.ensureActive()
                    if (!attrs.isRegularFile || Files.isSymbolicLink(file)) return FileVisitResult.CONTINUE
                    val path = relative(root, file)
                    if (ignored(path, false, rules)) return FileVisitResult.CONTINUE
                    val entry = index.fingerprintLocal(root, path, buffer, context::ensureActive)
                    if (capture != null) {
                        if (seen.add(requireNotNull(entry.sha256))) bytes += entry.size
                        if (bytes > maxBytes) throw CheckpointFailure("storage")
                        capture.store(file.toFile(), entry, buffer, context::ensureActive)
                    }
                    entries[path] = entry
                    return FileVisitResult.CONTINUE
                }
            })
            capture?.publish()
        }
        index.finish()
        return entries
    }

    private fun ignoreRules(root: File): List<String> = checkpointIgnorePatterns(
        listOf(".rivetignore", ".gitignore").flatMap { name ->
            val file = File(root, name)
            if (file.isFile) runCatching { file.readLines() }.getOrDefault(emptyList()) else emptyList()
        },
    )

    private fun ignored(path: String, directory: Boolean, rules: List<String>): Boolean {
        if (path.substringBefore('/') in ALWAYS_IGNORED) return true
        if (directory && isCheckpointIgnored(path, rules)) return true
        var slash = path.indexOf('/')
        while (slash > 0) {
            if (isCheckpointIgnored(path.substring(0, slash), rules)) return true
            slash = path.indexOf('/', slash + 1)
        }
        return false
    }

    private fun changedPaths(before: Map<String, CheckpointEntry>, after: Map<String, CheckpointEntry>): List<String> =
        (before.keys + after.keys).filter { before[it] != after[it] }.sorted()

    private fun copyTree(source: File, target: File) {
        if (target.exists()) removeTree(target)
        Files.walkFileTree(source.toPath(), object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (Files.isSymbolicLink(dir)) return FileVisitResult.SKIP_SUBTREE
                Files.createDirectories(target.toPath().resolve(source.toPath().relativize(dir)))
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (!attrs.isRegularFile || Files.isSymbolicLink(file)) return FileVisitResult.CONTINUE
                Files.copy(file, target.toPath().resolve(source.toPath().relativize(file)),
                    StandardCopyOption.REPLACE_EXISTING)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun removeTree(root: File) {
        if (!root.exists()) return
        Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file); return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, error: java.io.IOException?): FileVisitResult {
                if (error != null) throw error
                Files.delete(dir); return FileVisitResult.CONTINUE
            }
        })
    }

    private fun folderSize(folder: File): Long = folder.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun relative(root: File, path: Path): String =
        root.toPath().relativize(path).joinToString("/") { it.toString() }

    private fun isGit(worktree: File) = File(worktree, ".git").isDirectory

    private fun ref(runId: String, sequence: Int): String =
        "refs/rivet/checkpoints/${runId.filter { it.isLetterOrDigit() || it == '-' }}/$sequence"

    companion object {
        private val ALWAYS_IGNORED = setOf("build", "node_modules", ".gradle", "dist", "target", "__pycache__")
        private fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).toHex()
    }
}

private object GitCheckpoint {
    suspend fun commit(worktree: File, ref: String, message: String): String {
        val context = currentCoroutineContext()
        val repo = FileRepositoryBuilder().setGitDir(File(worktree, ".git"))
            .setWorkTree(worktree).build()
        repo.use {
            val branch = it.fullBranch
            val original = it.exactRef(branch)?.objectId
            if (original == null) throw CheckpointFailure("no_commit")
            val cache = DirCache.newInCore()
            val builder = cache.builder()
            it.newObjectInserter().use { inserter ->
                TreeWalk(it).use { walk ->
                    walk.addTree(FileTreeIterator(it))
                    walk.isRecursive = false
                    while (walk.next()) {
                        context.ensureActive()
                        val path = walk.pathString
                        if (path == ".git" || path.startsWith(".git/")) continue
                        val working = walk.getTree(0, FileTreeIterator::class.java)
                        if (working.isEntryIgnored) continue
                        if (walk.isSubtree) {
                            walk.enterSubtree()
                            continue
                        }
                        val mode = working.entryFileMode
                        if (mode == FileMode.TREE || mode == FileMode.GITLINK) continue
                        val entry = DirCacheEntry(walk.rawPath).apply {
                            fileMode = mode
                            setObjectId(
                                working.openEntryStream().use { stream ->
                                    inserter.insert(Constants.OBJ_BLOB, working.entryLength, stream)
                                },
                            )
                        }
                        builder.add(entry)
                    }
                }
                builder.finish()
                context.ensureActive()
                val treeId = cache.writeTree(inserter)
                val who = PersonIdent("Rivet", "rivet@local")
                val commitId = inserter.insert(CommitBuilder().apply {
                    setTreeId(treeId)
                    setParentId(original)
                    author = who
                    committer = who
                    this.message = message
                })
                inserter.flush()
                it.updateRef(ref).apply {
                    setNewObjectId(commitId)
                    setForceUpdate(true)
                }.forceUpdate()
                return commitId.name
            }
        }
    }

    fun missingPaths(worktree: File, ref: String, paths: Collection<String>): Set<String> {
        val repo = FileRepositoryBuilder().setGitDir(File(worktree, ".git"))
            .setWorkTree(worktree).build()
        repo.use {
            val missing = hashSetOf<String>()
            for (path in paths) {
                if (it.resolve("$ref:$path") == null) missing.add(path)
            }
            return missing
        }
    }

    fun read(worktree: File, ref: String, path: String): ByteArray? {
        val repo = FileRepositoryBuilder().setGitDir(File(worktree, ".git"))
            .setWorkTree(worktree).build()
        repo.use {
            val id = it.resolve("$ref:$path") ?: return null
            return it.open(id, Constants.OBJ_BLOB).bytes
        }
    }
}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }
