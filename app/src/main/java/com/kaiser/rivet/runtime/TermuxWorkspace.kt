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

    data class HomeSelection(val selected: File, val anchor: File, val path: WorkspacePath, val pickerPaths: List<File>) {
        val directory: File get() = File(anchor, path.value)
    }

    fun termuxSubfolder(treeId: String, dataDir: String, primary: File): HomeSelection? {
        val home = File(dataDir, "files/home")
        if (!home.isAbsolute) return null
        val legacy = File("/data/data/com.termux/files/home")
        val owner = File("/data/user/0/com.termux/files/home")
        val homes = if (home == legacy || home == owner) listOf(legacy, owner) else listOf(home)
        val pickedFrom = homes.firstOrNull { treeId.startsWith("${it.path}/") } ?: return null
        val relative = treeId.removePrefix("${pickedFrom.path}/")
        val shared = "storage/shared"
        if (relative == shared) return null
        val viaShared = relative.startsWith("$shared/")
        val anchor = if (viaShared) primary else home
        val path = try {
            WorkspacePath.parse(if (viaShared) relative.removePrefix("$shared/") else relative)
        } catch (_: WorkspaceFailure) { return null }
        if (!anchor.isAbsolute || path.isRoot) return null
        // Rivet cannot resolve Termux's private path. Project only Termux's
        // standard shared alias; the shell must verify the projection before use.
        return HomeSelection(File(treeId), anchor, path, homes.map { File(it, relative) })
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
