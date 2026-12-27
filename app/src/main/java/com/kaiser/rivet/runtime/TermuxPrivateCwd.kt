package com.kaiser.rivet.runtime

import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspacePath

internal class TermuxPrivateCwd private constructor(
    val path: String,
    val refusalCode: String,
    private val appData: String?,
    private val roots: List<String>,
) {
    // Resolve in the Termux UID. A missed lexical match is not proof a cwd
    // is private; run user code only after shell-side disjointness is established.
    fun command(command: String, marker: String, runToken: String = marker): String {
        val privateBoundary = appData?.let {
            """
                rivet_data=${'$'}(rivet_physical ${TermuxCommand.quote(it)}) || rivet_refuse
                [[ "${'$'}PWD" == "${'$'}rivet_data/"* ]] || rivet_refuse
            """.trimIndent()
        }.orEmpty()
        return """
            unset RIVET_WORKSPACE
            rivet_refuse() { builtin printf '%s\n' ${TermuxCommand.quote(refusal(marker))} >&2; exit 125; }
            rivet_physical() (
                builtin cd -Pe -- "${'$'}1" >/dev/null 2>&1 &&
                    [[ "${'$'}PWD" == /* && "${'$'}PWD" != *[[:cntrl:]]* ]] &&
                    builtin printf '%s' "${'$'}PWD"
            )
            rivet_below_inode() {
                local rivet_path="${'$'}1" rivet_ancestor="${'$'}2"
                while [[ "${'$'}rivet_path" != / ]]; do
                    [[ "${'$'}rivet_path" -ef "${'$'}rivet_ancestor" ]] && return 0
                    rivet_path=${'$'}{rivet_path%/*}
                    rivet_path=${'$'}{rivet_path:-/}
                done
                return 1
            }
            builtin cd -Pe -- ${TermuxCommand.quote(path)} >/dev/null 2>&1 || rivet_refuse
            [[ "${'$'}PWD" == /* && "${'$'}PWD" != *[[:cntrl:]]* ]] || rivet_refuse
            $privateBoundary
            for rivet_root in ${roots.joinToString(" ", transform = TermuxCommand::quote)}; do
                rivet_project=${'$'}(rivet_physical "${'$'}rivet_root") || rivet_refuse
                [[ "${'$'}PWD" != / && "${'$'}rivet_project" != / && "${'$'}PWD" != "${'$'}rivet_project" &&
                    "${'$'}PWD" != "${'$'}rivet_project/"* && "${'$'}rivet_project" != "${'$'}PWD/"* ]] || rivet_refuse
                # A bind alias can have a different physical spelling but the same inode.
                if rivet_below_inode "${'$'}PWD" "${'$'}rivet_project" ||
                    rivet_below_inode "${'$'}rivet_project" "${'$'}PWD"; then rivet_refuse; fi
            done
        """.trimIndent() + "\n" + TermuxCommand.bridgeWrapper(command, runToken)
    }

    fun wasRefused(result: TermuxRunResult, marker: String) =
        result.error == null && result.exitCode == 125 &&
            result.stderr.lineSequence().any { it == refusal(marker) }

    companion object {
        fun outsideWorkspaces(cwd: String, paths: List<String>): TermuxPrivateCwd? {
            val path = absolute(cwd) ?: return null
            val roots = witnesses(paths) ?: return null
            return TermuxPrivateCwd(path, "termux_workspace_alias_mismatch", null, roots)
        }

        fun outsideProject(cwd: String, dataDir: String?, oldPaths: List<String>): TermuxPrivateCwd? {
            val path = absolute(cwd) ?: return null
            val appData = absolute(dataDir)?.takeUnless { it == "/" } ?: return null
            val ownerAlias = when (appData) {
                "/data/user/0/${TermuxCommand.PACKAGE}" -> "/data/data/${TermuxCommand.PACKAGE}"
                "/data/data/${TermuxCommand.PACKAGE}" -> "/data/user/0/${TermuxCommand.PACKAGE}"
                else -> null
            }
            if (!path.startsWith("$appData/") && (ownerAlias == null || !path.startsWith("$ownerAlias/"))) return null
            val roots = witnesses(oldPaths)?.takeIf { it.isNotEmpty() } ?: return null
            if (roots.any { path == it || path.startsWith("$it/") || it.startsWith("$path/") }) return null
            return TermuxPrivateCwd(path, "workspace_unavailable", appData, roots)
        }

        private fun witnesses(paths: List<String>): List<String>? {
            val roots = paths.distinct().map { absolute(it) ?: return null }.distinct()
            return roots.takeIf { it.size <= 64 && it.sumOf { path -> path.toByteArray(Charsets.UTF_8).size } <= 32 * 1024 }
        }

        private fun absolute(value: String?): String? {
            val path = value?.takeIf { it.startsWith('/') }?.removeSuffix("/")?.ifEmpty { "/" } ?: return null
            return try { WorkspacePath.parse(path.removePrefix("/")); path }
            catch (_: WorkspaceFailure) { null }
        }

        private fun refusal(marker: String) = "Rivet: cwd could not be verified. [$marker]"
    }
}
