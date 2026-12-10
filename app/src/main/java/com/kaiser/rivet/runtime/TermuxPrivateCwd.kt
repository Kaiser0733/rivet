package com.kaiser.rivet.runtime

import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspacePath

internal class TermuxPrivateCwd private constructor(
    val path: String,
    private val appData: String,
    private val oldRoots: List<String>,
) {
    // Rivet cannot resolve paths in Termux's private data. Check and exec in the same Termux shell.
    fun command(command: String, marker: String): String = """
        unset RIVET_WORKSPACE
        rivet_refuse() { builtin printf '%s\n' ${TermuxCommand.quote(refusal(marker))} >&2; exit 125; }
        rivet_physical() (
            builtin cd -Pe -- "${'$'}1" >/dev/null 2>&1 &&
                [[ "${'$'}PWD" == /* && "${'$'}PWD" != / && "${'$'}PWD" != *[[:cntrl:]]* ]] &&
                builtin printf '%s' "${'$'}PWD"
        )
        rivet_data=${'$'}(rivet_physical ${TermuxCommand.quote(appData)}) || rivet_refuse
        builtin cd -Pe -- ${TermuxCommand.quote(path)} >/dev/null 2>&1 || rivet_refuse
        [[ "${'$'}PWD" == "${'$'}rivet_data/"* && "${'$'}PWD" != *[[:cntrl:]]* ]] || rivet_refuse
        for rivet_root in ${oldRoots.joinToString(" ", transform = TermuxCommand::quote)}; do
            rivet_project=${'$'}(rivet_physical "${'$'}rivet_root") || rivet_refuse
            [[ "${'$'}PWD" != "${'$'}rivet_project" && "${'$'}PWD" != "${'$'}rivet_project/"* &&
                "${'$'}rivet_project" != "${'$'}PWD/"* ]] || rivet_refuse
        done
        exec ${TermuxCommand.BASH} -c ${TermuxCommand.quote(command)}
    """.trimIndent()

    fun wasRefused(result: TermuxRunResult, marker: String) =
        result.error == null && result.exitCode == 125 &&
            result.stderr.lineSequence().any { it == refusal(marker) }

    companion object {
        fun outsideProject(cwd: String, dataDir: String?, oldPaths: List<String>): TermuxPrivateCwd? {
            val path = absolute(cwd) ?: return null
            val appData = absolute(dataDir) ?: return null
            val ownerAlias = when (appData) {
                "/data/user/0/${TermuxCommand.PACKAGE}" -> "/data/data/${TermuxCommand.PACKAGE}"
                "/data/data/${TermuxCommand.PACKAGE}" -> "/data/user/0/${TermuxCommand.PACKAGE}"
                else -> null
            }
            if (!path.startsWith("$appData/") && (ownerAlias == null || !path.startsWith("$ownerAlias/"))) return null
            if (oldPaths.isEmpty()) return null
            val oldRoots = oldPaths.map { absolute(it) ?: return null }.distinct()
            if (oldRoots.any { path == it || path.startsWith("$it/") || it.startsWith("$path/") }) return null
            return TermuxPrivateCwd(path, appData, oldRoots)
        }

        private fun absolute(value: String?): String? {
            val path = value?.removeSuffix("/")?.takeIf { it.startsWith('/') } ?: return null
            return try { path.takeUnless { WorkspacePath.parse(it.removePrefix("/")).isRoot } }
            catch (_: WorkspaceFailure) { null }
        }

        private fun refusal(marker: String) = "Rivet: private cwd could not be verified. [$marker]"
    }
}
