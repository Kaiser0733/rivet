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

    fun termuxSubfolder(treeId: String, dataDir: String): File? {
        val homes = listOf(File(dataDir, "files/home"), File("/data/data/com.termux/files/home"))
        for (home in homes) {
            if (!home.isAbsolute || !treeId.startsWith("${home.path}/")) continue
            val path = try { WorkspacePath.parse(treeId.removePrefix("${home.path}/")) } catch (_: WorkspaceFailure) { return null }
            if (!path.isRoot) return File(home, path.value)
        }
        return null
    }

    fun relative(root: File, absolute: String, primary: File? = null): WorkspacePath? {
        val alias = listOf("/sdcard/", "/storage/self/primary/").firstOrNull(absolute::startsWith)
        val path = (if (primary != null && alias != null) "${primary.path}/${absolute.removePrefix(alias)}" else absolute).trimEnd('/')
        if (path == root.path) return WorkspacePath.ROOT
        val prefix = "${root.path}/"
        if (!path.startsWith(prefix)) return null
        return WorkspacePath.parse(path.removePrefix(prefix))
    }
}
