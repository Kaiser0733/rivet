package com.kaiser.rivet.runtime

import java.io.File

/**
 * Resolves a shell-user command folder. The shell user sees device storage, not
 * Rivet's private mirror, so a project folder resolves only when its SAF tree maps
 * to a real on-device directory.
 */
internal object ShellUserDirectory {
    fun validCwd(cwd: String): Boolean {
        if (cwd.isEmpty()) return true
        if (cwd.length > 4096 || cwd.any { it.isISOControl() }) return false
        return if (cwd.startsWith("/")) validAbsolute(cwd) else validRelative(cwd)
    }

    private fun validAbsolute(cwd: String): Boolean {
        if (cwd == "/") return true
        if (cwd.length > 1 && cwd.endsWith("/")) return false
        val segments = cwd.substring(1).split('/')
        return segments.size <= 128 && segments.all(::segment)
    }

    private fun validRelative(cwd: String): Boolean {
        val segments = cwd.split('/')
        return segments.size <= 64 && segments.all(::segment)
    }

    private fun segment(value: String): Boolean =
        value.isNotEmpty() && value.length <= 255 && value != "." && value != ".." &&
            !value.endsWith('.') && '\\' !in value

    fun resolve(cwd: String, projectRoot: File?, sharedRoot: File?): File? = when {
        cwd.startsWith("/") -> File(cwd)
        cwd.isEmpty() -> projectRoot ?: sharedRoot
        projectRoot != null -> File(projectRoot, cwd)
        else -> null
    }
}
