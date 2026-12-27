package com.kaiser.rivet.runtime

import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.WorkspaceEntry
import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspacePath
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun checkpointIgnoreRules(workspace: SafWorkspace): List<String> =
    checkpointIgnorePatterns(listOf(".rivetignore", ".gitignore").flatMap { name ->
        val path = WorkspacePath.parse(name)
        val document = workspace.checkpointStat(path)
        if (document == null || document.directory) emptyList()
        else workspace.readProjectInstruction(path, 256 * 1024).lines()
    })

internal suspend fun safCheckpointEntries(
    workspace: SafWorkspace,
    paths: Set<String>,
    backup: File? = null,
    needsBackup: (String) -> Boolean = { true },
): Map<String, CheckpointEntry> {
    val entries = mutableMapOf<String, CheckpointEntry>()
    val context = currentCoroutineContext()
    val buffer = ByteArray(64 * 1024)
    var rules: List<String>? = null
    var bytes = 0L

    suspend fun visit(entry: WorkspaceEntry) {
        context.ensureActive()
        val path = entry.path.value
        if (path in entries) return
        if (entry.directory) {
            val patterns = rules ?: checkpointIgnoreRules(workspace).also { rules = it }
            if (isCheckpointExcludedPath(path, true, patterns)) return
        } else if (isCheckpointExcludedPath(path, false, emptyList())) return
        if (entries.size >= 50_000) throw CheckpointFailure("checkpoint_limit")
        if (entry.directory) {
            entries[path] = CheckpointEntry(true)
            workspace.listDirectory(entry).forEach { visit(it) }
        } else {
            val target = backup?.takeIf { needsBackup(path) }?.let { File(it, path) }
            if (target != null && entry.size?.let { it > 500L * 1024 * 1024 - bytes } == true) {
                throw CheckpointFailure("checkpoint_limit")
            }
            val data = if (target == null) workspace.fingerprint(entry, buffer) else {
                target.parentFile?.mkdirs()
                target.outputStream().use {
                    workspace.copyFileTo(entry.path, it, 500L * 1024 * 1024 - bytes)
                }
            }
            // Fingerprint-only entries (already covered by an earlier snapshot) are
            // not copied into this backup, so their bytes must not spend the 500 MB
            // checkpoint budget a second time.
            if (target != null) {
                bytes += data.size
                if (bytes > 500L * 1024 * 1024) throw CheckpointFailure("checkpoint_limit")
            }
            entries[path] = CheckpointEntry(false, data.size, data.sha256)
        }
    }

    val roots = paths.map(WorkspacePath::parse).sortedBy { it.segments.size }
    for (path in roots) {
        if (path.isRoot) continue
        workspace.checkpointStat(path)?.let { visit(it) }
    }
    for (path in roots) {
        var parent = path
        while (!parent.isRoot) {
            parent = parent.parent()
            if (parent.isRoot || parent.value in entries) break
            workspace.checkpointStat(parent)?.takeIf { it.directory }?.let {
                entries[parent.value] = CheckpointEntry(true)
            }
        }
    }
    return entries
}

internal fun Set<String>.coversCheckpointPath(path: String): Boolean =
    any { it == path || path.startsWith("$it/") || it.startsWith("$path/") }

internal suspend fun SafWorkspace.checkpointStat(path: WorkspacePath): WorkspaceEntry? = try {
    stat(path)
} catch (failure: WorkspaceFailure) {
    if (failure.reason != WorkspaceFailure.Reason.MISSING) throw failure
    null
}

internal suspend fun restoreSafCheckpoint(
    workspace: SafWorkspace,
    paths: Set<String>,
    before: Map<String, CheckpointEntry>,
    after: Map<String, CheckpointEntry>,
    objects: CheckpointObjects.Reader,
): List<String> {
    val live = safCheckpointEntries(workspace, paths)
    if (live != after) throw CheckpointFailure("undo_conflict")
    val changes = (before.keys + after.keys).filter { before[it] != after[it] }
    val remove = changes.filter { path -> after[path]?.let { before[path]?.directory != it.directory } == true }
    for (path in remove.filter { after[it]?.directory == true }) {
        val children = workspace.listDirectory(WorkspacePath.parse(path))
        if (children.any { it.path.value !in remove }) throw CheckpointFailure("undo_conflict")
    }
    for (path in remove.sortedByDescending { it.count { c -> c == '/' } }) {
        workspace.deleteIfUnchanged(WorkspacePath.parse(path), after.getValue(path).fingerprint())
    }
    for (path in changes.sortedBy { it.count { c -> c == '/' } }) {
        val entry = before[path] ?: continue
        val relative = WorkspacePath.parse(path)
        if (entry.directory) {
            workspace.createDirectory(relative)
            continue
        }
        val current = after[path]?.takeUnless { it.directory }
        if (current != null) {
            objects.input(entry).use { workspace.writeFileFrom(relative, it, requireNotNull(current.sha256)) }
        } else {
            val expected = requireNotNull(entry.fingerprint())
            val published = objects.input(entry).use { workspace.publishNewFile(relative, it, expected) }
            if (!published) {
                val created = workspace.createFile(relative)
                val empty = workspace.fingerprint(relative)
                try {
                    objects.input(entry).use {
                        workspace.writeFileFrom(relative, it, empty.sha256, created.documentId)
                    }
                } catch (failure: Exception) {
                    try { workspace.deleteIfUnchanged(relative, empty) } catch (cleanup: Exception) {
                        failure.addSuppressed(cleanup)
                    }
                    throw failure
                }
            }
        }
    }
    return changes
}

private fun CheckpointEntry.fingerprint(): SafWorkspace.BinaryFingerprint? =
    sha256?.let { SafWorkspace.BinaryFingerprint(size, it) }
