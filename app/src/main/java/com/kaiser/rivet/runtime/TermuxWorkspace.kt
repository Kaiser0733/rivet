package com.kaiser.rivet.runtime

import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspacePath
import java.io.File

internal object TermuxWorkspace {
    fun root(authority: String?, treeId: String, volume: (String) -> File?): File? {
        val (base, relative) = when (authority) {
            "com.android.externalstorage.documents" -> {
                val separator = treeId.indexOf(':')
                if (separator <= 0) return null
                val mount = volume(treeId.substring(0, separator)) ?: return null
                mount to treeId.substring(separator + 1)
            }
            "com.android.providers.downloads.documents" -> {
                val downloads = File(volume("primary") ?: return null, "Download")
                val prefix = "raw:${downloads.path}/"
                if (!treeId.startsWith(prefix)) return null
                downloads to treeId.removePrefix(prefix)
            }
            else -> return null
        }
        val path = try { WorkspacePath.parse(relative) } catch (_: WorkspaceFailure) { return null }
        if (path.isRoot || !base.isAbsolute) return null
        return File(base, path.value)
    }

    fun relative(root: File, absolute: String): WorkspacePath? {
        if (absolute == root.path) return WorkspacePath.ROOT
        val prefix = "${root.path}/"
        if (!absolute.startsWith(prefix)) return null
        return WorkspacePath.parse(absolute.removePrefix(prefix))
    }
}
