package com.kaiser.rivet.agent

import android.content.Context
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.TextSnapshot
import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspacePath

/**
 * Legacy goal read and run journal files. Project goals live in app-private storage;
 * the workspace keeps only its own files, including any legacy `.rivet` content.
 */
class ProjectStateFiles internal constructor(
    private val workspace: SafWorkspace,
    private val store: ProjectPrivateStore,
) {
    constructor(workspace: SafWorkspace, context: Context) : this(workspace, ProjectPrivateStore(context))
    constructor(workspace: SafWorkspace) : this(workspace, ProjectPrivateStore(contextFor(workspace)))

    private suspend fun readLegacy(relative: String): String? = try {
        workspace.readTextFile(WorkspacePath.parse(relative)).text
    } catch (e: WorkspaceFailure) {
        if (e.reason == WorkspaceFailure.Reason.MISSING) null else throw e
    }

    suspend fun loadLegacyGoal(fallbackSession: String? = null): GoalDocument? = readLegacy(GoalDocument.PATH)?.let {
        try { GoalDocument.parse(it, fallbackSession) } catch (_: Exception) { null }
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

    private suspend fun write(path: WorkspacePath, text: String, existing: TextSnapshot?) {
        if (existing == null) {
            val created = workspace.createFile(path)
            // A provider may normalize the name; never write through an unexpected path.
            if (created.path != path) {
                throw WorkspaceFailure(WorkspaceFailure.Reason.CONFLICT)
            }
            val empty = workspace.readTextFile(created.path)
            if (empty.text.isNotEmpty()) throw WorkspaceFailure(WorkspaceFailure.Reason.CONFLICT)
            workspace.writeTextFile(created.path, text, empty.sha256)
        } else {
            workspace.writeTextFile(path, text, existing.sha256)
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

    private suspend fun ensureParents(path: WorkspacePath) {
        var current = WorkspacePath.ROOT
        for (segment in path.segments) {
            current = current.child(segment)
            try {
                val entry = workspace.stat(current)
                if (!entry.directory) throw WorkspaceFailure(WorkspaceFailure.Reason.NOT_DIRECTORY)
            } catch (error: WorkspaceFailure) {
                if (error.reason != WorkspaceFailure.Reason.MISSING) throw error
                workspace.createDirectory(current)
            }
        }
    }

    private companion object {
        fun contextFor(workspace: SafWorkspace): Context =
            workspace.contextOrNull() ?: error("Project state needs an application context")
    }
}
