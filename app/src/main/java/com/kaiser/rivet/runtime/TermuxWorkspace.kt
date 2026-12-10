package com.kaiser.rivet.runtime

import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspacePath
import java.io.File

internal object TermuxWorkspace {
    data class Root(
        val anchor: File,
        val path: WorkspacePath,
        val picked: File? = null,
        val pickerPaths: List<File> = emptyList(),
        val projectedStorage: Boolean = false,
    ) {
        val directory: File get() = File(anchor, path.value)
        val selected: File get() = picked ?: directory
    }

    fun root(authority: String?, treeId: String, volume: (String) -> File?): File? =
        storageRoot(authority, treeId, volume)?.directory

    fun storageRoot(authority: String?, treeId: String, volume: (String) -> File?): Root? {
        val (base, relative) = when (authority) {
            "com.android.externalstorage.documents" -> {
                val separator = treeId.indexOf(':')
                if (separator <= 0) return null
                val mount = volume(treeId.substring(0, separator)) ?: return null
                mount to treeId.substring(separator + 1)
            }
            "com.android.providers.downloads.documents" -> {
                val mount = volume("primary") ?: return null
                val prefix = "raw:${File(mount, "Download").path}/"
                if (!treeId.startsWith(prefix)) return null
                mount to "Download/${treeId.removePrefix(prefix)}"
            }
            else -> return null
        }
        val path = parsed(relative) ?: return null
        return if (base.isAbsolute) Root(base, path) else null
    }

    fun termuxSubfolder(treeId: String, dataDir: String, primary: File): Root? {
        val home = File(dataDir, "files/home")
        if (!home.isAbsolute) return null
        val legacy = File("/data/data/com.termux/files/home")
        val owner = File("/data/user/0/com.termux/files/home")
        val homes = if (home == legacy || home == owner) listOf(legacy, owner) else listOf(home)
        val pickedFrom = homes.firstOrNull { treeId.startsWith("${it.path}/") } ?: return null
        val relative = treeId.removePrefix("${pickedFrom.path}/")
        val relativePath = parsed(relative) ?: return null
        val selected = File(treeId)
        val aliases = homes.map { File(it, relative) }
        // Only project predictable Android storage aliases. Every binding,
        // including an ordinary HOME subfolder, must pass a physical shell check.
        val shared = "storage/shared"
        val downloads = "storage/downloads"
        if (relative == shared || relative == downloads) return null
        val projected = when {
            relative.startsWith("$shared/") -> relative.removePrefix("$shared/")
            relative.startsWith("$downloads/") -> "Download/${relative.removePrefix("$downloads/")}"
            else -> null
        }
        if (projected != null) {
            val path = parsed(projected) ?: return null
            return if (primary.isAbsolute) Root(primary, path, selected, aliases, projectedStorage = true) else null
        }
        return Root(home, relativePath, selected, aliases)
    }

    fun relative(root: File, absolute: String, primary: File? = null): WorkspacePath? {
        val alias = listOf("/sdcard/", "/storage/self/primary/").firstOrNull(absolute::startsWith)
        val path = (if (primary != null && alias != null) "${primary.path}/${absolute.removePrefix(alias)}" else absolute).trimEnd('/')
        if (path == root.path) return WorkspacePath.ROOT
        val prefix = "${root.path}/"
        if (!path.startsWith(prefix)) return null
        return WorkspacePath.parse(path.removePrefix(prefix))
    }

    private fun parsed(relative: String): WorkspacePath? = try {
        WorkspacePath.parse(relative).takeUnless { it.isRoot }
    } catch (_: WorkspaceFailure) { null }
}
