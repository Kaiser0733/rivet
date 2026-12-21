package com.kaiser.rivet.agent

import android.content.Context
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.TextSnapshot
import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspacePath
import com.kaiser.rivet.workspace.WorkspaceText
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock

enum class LegacyMigration { None, Migrated, Failed }

/**
 * Project memory, goal migration, and run journals. Memory and goals are app-private;
 * the workspace keeps only skills, configuration, and run journals.
 */
class ProjectStateFiles internal constructor(
    private val workspace: SafWorkspace,
    private val store: ProjectPrivateStore,
) {
    constructor(workspace: SafWorkspace, context: Context) : this(workspace, ProjectPrivateStore(context))
    constructor(workspace: SafWorkspace) : this(workspace, ProjectPrivateStore(contextFor(workspace)))

    private val workspaceId = workspace.tree.toString()

    suspend fun migrateLegacy(): LegacyMigration = withContext(Dispatchers.IO) {
        ProjectPrivateStore.lock.withLock { migrateLegacyLocked() }
    }

    private suspend fun migrateLegacyLocked(): LegacyMigration {
        val privateMemory = try { store.readMemory(workspaceId) }
        catch (e: CancellationException) { throw e } catch (_: Exception) { return LegacyMigration.Failed }
        val privateGoal = try { store.readGoal(workspaceId) }
        catch (e: CancellationException) { throw e } catch (_: Exception) { return LegacyMigration.Failed }
        val legacyMemory: String?
        val legacyGoal: String?
        try {
            legacyMemory = readLegacy(MemoryFormat.PATH)
            legacyGoal = readLegacy(GoalDocument.PATH)
        } catch (e: CancellationException) { throw e } catch (_: Exception) { return LegacyMigration.Failed }
        if (legacyMemory == null && legacyGoal == null) return LegacyMigration.None
        val goalToWrite = if (legacyGoal != null && privateGoal == null) {
            try { GoalDocument.parse(legacyGoal) } catch (_: Exception) { null } ?: return LegacyMigration.Failed
        } else null
        try {
            if (legacyMemory != null && privateMemory == null) store.writeMemory(workspaceId, legacyMemory)
            if (goalToWrite != null) store.writeGoal(workspaceId, goalToWrite)
            if (legacyMemory != null) {
                val expected = privateMemory ?: legacyMemory
                if (store.readMemory(workspaceId) != expected) return LegacyMigration.Failed
            }
            if (legacyGoal != null) {
                val expected = privateGoal ?: goalToWrite
                if (store.readGoal(workspaceId) != expected) return LegacyMigration.Failed
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { return LegacyMigration.Failed }
        try {
            deleteLegacyIfPresent(MemoryFormat.PATH)
            deleteLegacyIfPresent(GoalDocument.PATH)
            removeEmptyRivetDirectory()
        } catch (e: CancellationException) { throw e } catch (_: Exception) { return LegacyMigration.Failed }
        return LegacyMigration.Migrated
    }

    private suspend fun readLegacy(relative: String): String? = try {
        workspace.readTextFile(WorkspacePath.parse(relative)).text
    } catch (e: WorkspaceFailure) {
        if (e.reason == WorkspaceFailure.Reason.MISSING) null else throw e
    }

    private suspend fun deleteLegacyIfPresent(relative: String) {
        try {
            workspace.delete(WorkspacePath.parse(relative))
        } catch (e: WorkspaceFailure) {
            if (e.reason != WorkspaceFailure.Reason.MISSING) throw e
        }
    }

    private suspend fun removeEmptyRivetDirectory() {
        val path = WorkspacePath.parse(".rivet")
        val entries = try { workspace.listDirectory(path) } catch (e: WorkspaceFailure) {
            if (e.reason == WorkspaceFailure.Reason.MISSING) return else throw e
        }
        if (entries.isEmpty()) {
            try { workspace.delete(path) } catch (e: WorkspaceFailure) {
                if (e.reason != WorkspaceFailure.Reason.MISSING) throw e
            }
        }
    }

    suspend fun loadLegacyGoal(fallbackSession: String? = null): GoalDocument? = readLegacy(GoalDocument.PATH)?.let {
        try { GoalDocument.parse(it, fallbackSession) } catch (_: Exception) { null }
    }

    suspend fun loadMemory(): String {
        val migration = migrateLegacy()
        val stored = try {
            ProjectPrivateStore.lock.withLock { store.readMemory(workspaceId) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        if (migration == LegacyMigration.Failed && stored == null) {
            val legacy = try { readLegacy(MemoryFormat.PATH) }
            catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (legacy != null) return legacy
        }
        return stored.orEmpty()
    }

    suspend fun saveMemory(markdown: String) {
        migrateLegacy()
        try {
            ProjectPrivateStore.lock.withLock { store.writeMemory(workspaceId, if (markdown.isBlank()) "" else markdown) }
        } catch (e: CancellationException) { throw e } catch (e: IOException) {
            throw WorkspaceFailure(WorkspaceFailure.Reason.PROVIDER)
        }
    }

    internal suspend fun memorySnapshot(): TextSnapshot? {
        val migration = migrateLegacy()
        val stored = try {
            ProjectPrivateStore.lock.withLock { store.readMemory(workspaceId) }
        } catch (e: CancellationException) { throw e } catch (e: IOException) {
            throw WorkspaceFailure(WorkspaceFailure.Reason.PROVIDER)
        }
        val text = stored ?: if (migration == LegacyMigration.Failed) {
            try { readLegacy(MemoryFormat.PATH) }
            catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        } else null
        return text?.let(::snapshotOf)
    }

    private fun snapshotOf(text: String): TextSnapshot {
        val bytes = text.toByteArray()
        return TextSnapshot(WorkspacePath.parse(MemoryFormat.PATH), text, WorkspaceText.sha256(bytes), bytes.size.toLong(), null)
    }

    suspend fun appendMemory(facts: List<String>): MemoryFormat.Append =
        appendMemory(facts, expected = null, requireRevision = false)

    internal suspend fun appendMemory(
        facts: List<String>, expected: String?, requireRevision: Boolean = true,
    ): MemoryFormat.Append {
        val migration = migrateLegacy()
        val legacyFallback = if (migration == LegacyMigration.Failed) {
            try { readLegacy(MemoryFormat.PATH) }
            catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        } else null
        try {
            return ProjectPrivateStore.lock.withLock {
                val stored = store.readMemory(workspaceId)
                val existing = stored?.let(::snapshotOf) ?: legacyFallback?.let(::snapshotOf)
                if (requireRevision && existing?.sha256 != expected) {
                    throw WorkspaceFailure(WorkspaceFailure.Reason.CONFLICT)
                }
                val known = MemoryFormat.facts(existing?.text.orEmpty()).toSet()
                val fresh = facts.map { it.replace(Regex("\\s+"), " ").trim() }.filterNot { it in known }.distinct()
                if (fresh.isEmpty() && facts.isNotEmpty() && existing != null) {
                    return@withLock MemoryFormat.Append.Saved(existing.text, known.size, MemoryFormat.needsGardening(existing.text))
                }
                val previous = existing?.text.orEmpty()
                val validated = MemoryFormat.append(previous, fresh)
                val result = if (validated is MemoryFormat.Append.Saved && previous.isNotBlank()) {
                    val updated = previous + (if (previous.endsWith("\n")) "" else "\n") +
                        fresh.joinToString("") { "- $it\n" }
                    MemoryFormat.Append.Saved(updated, MemoryFormat.lineCount(updated), MemoryFormat.needsGardening(updated))
                } else validated
                if (result is MemoryFormat.Append.Saved) {
                    requireCurrentAction()
                    markActionDispatched()
                    store.writeMemory(workspaceId, result.markdown)
                }
                result
            }
        } catch (e: CancellationException) { throw e } catch (e: WorkspaceFailure) { throw e } catch (e: IOException) {
            throw WorkspaceFailure(WorkspaceFailure.Reason.PROVIDER)
        }
    }

    suspend fun read(relative: String): String? {
        if (relative.isEmpty()) return null
        return try {
            workspace.readTextFile(WorkspacePath.parse(relative)).text
        } catch (error: WorkspaceFailure) {
            if (error.reason == WorkspaceFailure.Reason.MISSING) null else throw error
        }
    }

    suspend fun write(relative: String, text: String) {
        val path = WorkspacePath.parse(relative)
        ensureParents(path.parent())
        write(path, text, snapshot(path))
    }

    private suspend fun snapshot(path: WorkspacePath): TextSnapshot? = try {
        workspace.readTextFile(path)
    } catch (error: WorkspaceFailure) {
        if (error.reason == WorkspaceFailure.Reason.MISSING) null else throw error
    }

    private suspend fun write(path: WorkspacePath, text: String, existing: TextSnapshot?, memoryWrite: Boolean = false) {
        if (existing == null) {
            if (memoryWrite) requireCurrentAction()
            val created = workspace.createFile(path)
            // A provider may normalize the name; never write through an unexpected path.
            if (created.path != path) {
                throw WorkspaceFailure(WorkspaceFailure.Reason.CONFLICT)
            }
            val empty = workspace.readTextFile(created.path)
            if (memoryWrite && empty.text.isNotEmpty()) throw WorkspaceFailure(WorkspaceFailure.Reason.CONFLICT)
            workspace.writeTextFile(created.path, text, empty.sha256,
                beforeReplace = { if (memoryWrite) requireCurrentAction() })
        } else {
            workspace.writeTextFile(path, text, existing.sha256,
                beforeReplace = { if (memoryWrite) requireCurrentAction() })
        }
    }

    /** Deletes one migrated run journal file; project state is read-only otherwise. */
    suspend fun deleteRunFile(relative: String) {
        require(relative.startsWith(".rivet/runs/") && relative.endsWith("/run.json")) {
            "Only run journal files can be deleted"
        }
        try {
            workspace.delete(WorkspacePath.parse(relative))
        } catch (error: WorkspaceFailure) {
            if (error.reason != WorkspaceFailure.Reason.MISSING) throw error
        }
    }

    suspend fun listDirectories(relative: String): List<String> {
        val path = WorkspacePath.parse(relative)
        return try {
            workspace.listDirectory(path).filter { it.directory }.map { it.path.value }
        } catch (error: WorkspaceFailure) {
            if (error.reason == WorkspaceFailure.Reason.MISSING) emptyList() else throw error
        }
    }

    suspend fun ensureDirectory(relative: String) {
        if (relative.isEmpty()) return
        ensureParents(WorkspacePath.parse(relative))
    }

    private suspend fun ensureParents(path: WorkspacePath, memoryWrite: Boolean = false) {
        var current = WorkspacePath.ROOT
        for (segment in path.segments) {
            current = current.child(segment)
            try {
                val entry = workspace.stat(current)
                if (!entry.directory) throw WorkspaceFailure(WorkspaceFailure.Reason.NOT_DIRECTORY)
            } catch (error: WorkspaceFailure) {
                if (error.reason != WorkspaceFailure.Reason.MISSING) throw error
                if (memoryWrite) requireCurrentAction()
                workspace.createDirectory(current)
            }
        }
    }

    private companion object {
        fun contextFor(workspace: SafWorkspace): Context =
            workspace.contextOrNull() ?: error("Project state needs an application context")
    }
}
