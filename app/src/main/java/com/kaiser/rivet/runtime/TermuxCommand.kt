package com.kaiser.rivet.runtime

internal data class TermuxRunCommandIntent(
    val action: String,
    val service: String,
    val path: String,
    val arguments: List<String>,
    val cwd: String,
    val background: Boolean,
)

internal fun buildRunCommandIntent(command: String, cwd: String): TermuxRunCommandIntent {
    require(command.isNotBlank() && '\u0000' !in command && command.toByteArray(Charsets.UTF_8).size <= 8192)
    require(cwd.length <= 4096 && '\u0000' !in cwd)
    // Termux only captures stdout/stderr for its background app-shell runner. Before
    // EXTRA_RUNNER existed (0.118.0 and older) this boolean was the only selector, and
    // false ran the command in a terminal session that returns no output at all.
    return TermuxRunCommandIntent(
        "com.termux.RUN_COMMAND", "com.termux.app.RunCommandService",
        TermuxCommand.BASH, listOf("-c", command), cwd, background = true,
    )
}

internal object TermuxCommand {
    const val PACKAGE = "com.termux"
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    const val BASH = "/data/data/com.termux/files/usr/bin/bash"
    const val SETUP = "In Android Settings → Apps → Rivet → Permissions → Additional permissions, allow Run commands in Termux environment. " +
        "In Termux, set allow-external-apps=true in ~/.termux/termux.properties, then run termux-reload-settings."

    fun inTermuxOnlyDirectory(command: String, cwd: String): String {
        val enter = if (cwd.isEmpty()) "" else "cd -- ${quote(cwd)} || exit 125\n"
        return "unset RIVET_WORKSPACE\n${enter}exec $BASH -c ${quote(command)}"
    }

    fun inSharedDirectory(command: String, root: String, cwd: String, folder: String, token: String, previewBytes: Int,
                          selection: TermuxWorkspace.Root? = null, aliasCwd: String? = null): String {
        val proof = quote("$folder/access.txt")
        val enter = if (selection == null) "cd -- ${quote(cwd)}" else "true"
        return selection?.let { verifiedSharedDirectory(it, root, cwd, token, aliasCwd) }.orEmpty() + """
            export RIVET_WORKSPACE=${quote(root)}
            if ! $enter || ! [ -r . ] || ! [ -w . ] || ! [ -x . ] ||
                ! IFS= read -r proof < $proof || [ "${'$'}proof" != ${quote(token)} ] ||
                ! printf '%s\n' ${quote("seen:$token")} > $proof; then
                printf '%s\n' ${quote(deniedMessage(token))} >&2
                exit 125
            fi
        """.trimIndent() + "\n" + withFileOutput(command, folder, previewBytes)
    }

    private fun verifiedSharedDirectory(selection: TermuxWorkspace.Root, root: String, cwd: String,
                                      token: String, aliasCwd: String?): String {
        require(cwd == root || cwd.startsWith("$root/"))
        val suffix = cwd.removePrefix(root)
        val aliasCheck = aliasCwd?.let { """ ! rivet_check_dir ${quote(it)} "${'$'}rivet_cwd" ||""" }.orEmpty()
        // Resolve paths in the Termux UID and use the same physically checked cwd
        // for the nonce proof and user command. Do not follow an in-project escape.
        return """
            rivet_check_dir() {
                cd -Pe -- "${'$'}1" 2>/dev/null && [ "${'$'}PWD" = "${'$'}2" ]
            }
            if ! cd -Pe -- ${quote(selection.anchor.path)} 2>/dev/null; then
                printf '%s\n' ${quote(deniedMessage(token))} >&2
                exit 125
            fi
            rivet_root="${'$'}PWD"/${quote(selection.path.value)}
            rivet_cwd="${'$'}rivet_root"${quote(suffix)}
            if ! rivet_check_dir ${quote(selection.selected.path)} "${'$'}rivet_root" ||$aliasCheck
                ! rivet_check_dir ${quote(cwd)} "${'$'}rivet_cwd"; then
                printf '%s\n' ${quote(aliasMismatchMessage(token))} >&2
                exit 125
            fi
        """.trimIndent() + "\n"
    }

    fun aliasMismatchMessage(token: String) = "Termux project shortcut does not match its expected folder. Command not run. [$token]"

    fun deniedMessage(token: String) = "Termux could not read and write the shared folder. Command not run. [$token]"

    fun withFileOutput(command: String, folder: String, previewBytes: Int = 6 * 1024): String = """
        folder=${quote(folder)}
        if ! mkdir -p -- "${'$'}folder" || ! { : > "${'$'}folder/out.txt" && : > "${'$'}folder/err.txt"; }; then
            printf '%s\n' 'Termux cannot write to the shared output folder. Command not run.' >&2
            exit 125
        fi
        $BASH -c ${quote(command)} > "${'$'}folder/out.txt" 2> "${'$'}folder/err.txt"
        code=${'$'}?
        printf '%s\n' "${'$'}code" > "${'$'}folder/code.tmp" && mv -- "${'$'}folder/code.tmp" "${'$'}folder/code"
        head -c ${previewBytes + 1} -- "${'$'}folder/out.txt"
        head -c ${previewBytes + 1} -- "${'$'}folder/err.txt" >&2
        exit "${'$'}code"
    """.trimIndent()

    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
