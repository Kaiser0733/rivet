package com.kaiser.rivet.runtime

import java.io.File

/**
 * Git network commands need a credential helper, but the helper path must not be in the
 * shared shell environment. It is prefixed onto the one approved git command instead.
 */
internal object GitCommandAuth {
    private val NETWORK = setOf("push", "pull", "fetch", "clone", "ls-remote")

    fun needsAuth(command: String): Boolean = networkHead(command) != null

    fun authenticated(command: String, credentialFile: File?): String {
        val head = networkHead(command) ?: return command
        if (credentialFile == null) return command
        val helper = "store --file=${credentialFile.absolutePath}"
        val prefix = "git -c credential.helper=${shellQuote(helper)} "
        return prefix + command.trimStart().removePrefix("git").trimStart()
    }

    private fun networkHead(command: String): String? {
        val parts = command.trimStart().split(Regex("\\s+"))
        if (parts.firstOrNull() != "git") return null
        var index = 1
        while (index < parts.size) {
            val part = parts[index]
            when {
                part == "-C" || part == "-c" || part == "--git-dir" || part == "--work-tree" -> index += 2
                part.startsWith("-") -> index++
                else -> return part.takeIf { it in NETWORK }
            }
        }
        return null
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}

/** Repairs a helper path saved by `gh auth setup-git` when an app update moves native libs. */
internal object GitCredentialHelper {
    private val helper = Regex(
        """^([^\n]*?helper[ \t]*=[ \t]*!["']?)([^"'\s]*librivet_gh\.so)(["']?.*)$""",
        RegexOption.IGNORE_CASE,
    )

    fun refresh(home: File, gh: File?): Boolean {
        if (gh == null || !gh.exists()) return false
        val file = File(home, ".gitconfig")
        if (!file.isFile) return false
        val original = runCatching { file.readText() }.getOrNull() ?: return false
        var changed = false
        val lines = original.split("\n").map { line ->
            val match = helper.matchEntire(line) ?: return@map line
            if (match.groupValues[2] == gh.absolutePath) return@map line
            changed = true
            match.groupValues[1] + gh.absolutePath + match.groupValues[3]
        }
        if (!changed) return false
        return runCatching { file.writeText(lines.joinToString("\n")); true }.getOrDefault(false)
    }
}
