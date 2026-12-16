package com.kaiser.rivet.agent

import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.TextSnapshot
import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspacePath

/**
 * Reads project memory, legacy goals, and run journals through SAF.
 */
class ProjectStateFiles(private val workspace: SafWorkspace) {
    suspend fun loadLegacyGoal(fallbackSession: String? = null): GoalDocument? = read(GoalDocument.PATH)?.let {
        try { GoalDocument.parse(it, fallbackSession) } catch (_: Exception) { null }
    }

    suspend fun loadMemory(): String = read(MemoryFormat.PATH).orEmpty()

    suspend fun saveMemory(markdown: String) {
        write(MemoryFormat.PATH, if (markdown.isBlank()) "" else markdown)
    }

    internal suspend fun memorySnapshot(): TextSnapshot? = snapshot(WorkspacePath.parse(MemoryFormat.PATH))

    suspend fun appendMemory(facts: List<String>): MemoryFormat.Append =
        appendMemory(facts, expected = null, requireRevision = false)

    internal suspend fun appendMemory(
        facts: List<String>, expected: String?, requireRevision: Boolean = true,
    ): MemoryFormat.Append {
        val path = WorkspacePath.parse(MemoryFormat.PATH)
        val existing = snapshot(path)
        if (requireRevision && existing?.sha256 != expected) {
            throw WorkspaceFailure(WorkspaceFailure.Reason.CONFLICT)
        }
        val known = MemoryFormat.facts(existing?.text.orEmpty()).toSet()
        val fresh = facts.map { it.replace(Regex("\\s+"), " ").trim() }.filterNot { it in known }.distinct()
        if (fresh.isEmpty() && facts.isNotEmpty() && existing != null) {
            return MemoryFormat.Append.Saved(existing.text, known.size, MemoryFormat.needsGardening(existing.text))
        }
        val previous = existing?.text.orEmpty()
        val validated = MemoryFormat.append(previous, fresh)
        val result = if (validated is MemoryFormat.Append.Saved && previous.isNotBlank()) {
            // Append rather than rebuild: an independent editor's prose, order and old notes are theirs.
            val updated = previous + (if (previous.endsWith("\n")) "" else "\n") +
                fresh.joinToString("") { "- $it\n" }
            MemoryFormat.Append.Saved(updated, MemoryFormat.lineCount(updated), MemoryFormat.needsGardening(updated))
        } else validated
        if (result is MemoryFormat.Append.Saved) {
            requireCurrentAction()
            markActionDispatched()
            ensureParents(path.parent(), memoryWrite = true)
            write(path, result.markdown, existing, memoryWrite = true)
        }
        return result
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
}
