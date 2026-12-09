package com.kaiser.rivet.runtime

import android.app.Activity

/**
 * The raw fields Termux puts in the result bundle. Values arrive as objects so a
 * build that stores a number where a string is expected (or the reverse) still
 * parses instead of tripping Bundle's type warnings.
 */
internal data class TermuxResultBundle(
    val err: Any? = null,
    val errmsg: String? = null,
    val stdout: String? = null,
    val stderr: String? = null,
    val exitCode: Any? = null,
    val stdoutOriginalLength: Any? = null,
    val stderrOriginalLength: Any? = null,
)

internal data class TermuxOutcome(
    val stdout: String = "",
    val stderr: String = "",
    val exitCode: Int? = null,
    val error: String? = null,
    val detail: String? = null,
    val truncated: Boolean = false,
    val capturedBothStreams: Boolean = false,
)

internal const val TERMUX_NO_RESULT = "termux_no_result"

internal fun parseTermuxResult(raw: TermuxResultBundle): TermuxOutcome {
    val stdout = raw.stdout.orEmpty()
    val stderr = raw.stderr.orEmpty()
    val errmsg = raw.errmsg?.trim()?.takeIf { it.isNotEmpty() }
    val err = asInt(raw.err)
    val exitCode = asInt(raw.exitCode)
    val error = when {
        raw.err != null && err == null -> TERMUX_NO_RESULT
        // err is Termux's Android result, not the shell exit status (RESULT_OK is -1).
        err == null || err == Activity.RESULT_OK -> if (exitCode == null) TERMUX_NO_RESULT else null
        errmsg?.contains("allow-external-apps", ignoreCase = true) == true -> "termux_external_apps_off"
        else -> "termux_command_failed"
    }
    return TermuxOutcome(
        stdout = stdout,
        stderr = stderr,
        exitCode = exitCode,
        error = error,
        detail = errmsg?.take(400),
        capturedBothStreams = raw.stdout != null && raw.stderr != null,
        truncated = asLong(raw.stdoutOriginalLength) > stdout.length ||
            asLong(raw.stderrOriginalLength) > stderr.length,
    )
}

private fun asInt(value: Any?): Int? = when (value) {
    is Int -> value
    is Number, is String -> value.toString().trim().toIntOrNull()
    else -> null
}

private fun asLong(value: Any?): Long = when (value) {
    is Number -> value.toLong()
    is String -> value.trim().toLongOrNull() ?: 0L
    else -> 0L
}
