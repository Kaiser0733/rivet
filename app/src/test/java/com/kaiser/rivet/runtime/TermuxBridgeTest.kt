package com.kaiser.rivet.runtime

import com.kaiser.rivet.agent.foregroundCommandTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TermuxBridgeTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun buildsServiceIntentWithoutSplittingCommands() {
        val intent = buildRunCommandIntent("git status", "/storage/emulated/0/Project")
        assertEquals("com.termux.RUN_COMMAND", intent.action)
        assertEquals("com.termux.app.RunCommandService", intent.service)
        assertEquals("/data/data/com.termux/files/usr/bin/bash", intent.path)
        assertEquals(listOf("-c", "git status"), intent.arguments)
        assertEquals("/storage/emulated/0/Project", intent.cwd)
        // Termux 0.118.0 has no RUN_COMMAND_RUNNER extra; this flag is the only way to
        // reach its app-shell runner, the one runner that captures stdout and stderr.
        assertTrue(intent.background)
    }

    @Test fun rejectsInvalidCommandsAndBoundsTheTimeout() {
        assertThrows(IllegalArgumentException::class.java) { buildRunCommandIntent(" ", "") }
        assertThrows(IllegalArgumentException::class.java) { buildRunCommandIntent("a\u0000b", "") }
        assertEquals(120_000L, foregroundCommandTimeout(null))
        assertEquals(120_000L, foregroundCommandTimeout(900_000))
        assertThrows(IllegalArgumentException::class.java) { foregroundCommandTimeout(0) }
    }

    @Test fun fileFallbackQuotesShellInputAndPublishesTheExitStatusLast() {
        val wrapped = TermuxCommand.withFileOutput("echo '\$VALUE'; exit 17", "/sdcard/a b/job")
        assertTrue(wrapped.contains("folder='/sdcard/a b/job'"))
        assertTrue(wrapped.contains("exec"))
        assertTrue(wrapped.contains("exit 17"))
        assertTrue(wrapped.contains("\\''"))
        assertTrue(wrapped.contains("> \"\$folder/out.txt\" 2> \"\$folder/err.txt\""))
        assertTrue(wrapped.contains("code.tmp"))
        assertTrue(wrapped.contains("\"\$folder/code\""))
    }

    @Test fun fileOutputAlsoReturnsABoundedPreviewInTheCallbackStreams() {
        val folder = temporary.newFolder()
        val original = "termux-output\n".repeat(1000)
        val wrapped = TermuxCommand.withFileOutput("printf '%s' '$original'; printf 'warning' >&2; exit 7", folder.path)
            .replace(TermuxCommand.BASH, "bash")
        val callbackOut = temporary.newFile()
        val callbackErr = temporary.newFile()
        val process = ProcessBuilder("bash", "-c", wrapped).redirectOutput(callbackOut).redirectError(callbackErr).start()

        assertEquals(7, process.waitFor())
        assertEquals(original, folder.resolve("out.txt").readText())
        assertEquals(original.take(6 * 1024 + 1), callbackOut.readText())
        assertEquals("warning", callbackErr.readText())
    }

    @Test fun successfulResultKeepsStdoutStderrAndExitCode() {
        val outcome = parseTermuxResult(TermuxResultBundle(
            err = -1, errmsg = null, stdout = "bridge ok 42\n", stderr = "warning\n",
            exitCode = 0, stdoutOriginalLength = "13", stderrOriginalLength = "8",
        ))
        assertEquals("bridge ok 42\n", outcome.stdout)
        assertEquals("warning\n", outcome.stderr)
        assertEquals(0, outcome.exitCode)
        assertNull(outcome.error)
        assertFalse(outcome.truncated)
    }

    @Test fun stringOriginalLengthsDriveTheTruncationFlag() {
        // Termux puts these in the bundle as strings; reading them as ints always
        // produced 0 and a Bundle type warning, so truncation was never reported.
        val outcome = parseTermuxResult(TermuxResultBundle(
            err = -1, stdout = "short", exitCode = 0,
            stdoutOriginalLength = "9000", stderrOriginalLength = "0",
        ))
        assertTrue(outcome.truncated)
    }

    @Test fun termuxReportedFailureKeepsItsOwnMessage() {
        val outcome = parseTermuxResult(TermuxResultBundle(
            err = 1, errmsg = "executable not found", stdout = "", stderr = "",
        ))
        assertEquals("termux_command_failed", outcome.error)
        assertEquals("executable not found", outcome.detail)
    }

    @Test fun policyViolationStillMapsToItsSetupCode() {
        val outcome = parseTermuxResult(TermuxResultBundle(
            err = 1, errmsg = "Set allow-external-apps=true in termux.properties", stdout = "",
        ))
        assertEquals("termux_external_apps_off", outcome.error)
    }

    @Test fun missingOriginalLengthsDoNotClaimTruncation() {
        val outcome = parseTermuxResult(TermuxResultBundle(err = -1, exitCode = 0, stdout = "full", stderr = "warn"))
        assertFalse(outcome.truncated)
    }

    @Test fun cancelledTransportIsNotAZeroExitSuccess() {
        val outcome = parseTermuxResult(TermuxResultBundle(err = 0, errmsg = "Cancelled", exitCode = 0))
        assertEquals("termux_command_failed", outcome.error)
        assertEquals("Cancelled", outcome.detail)
    }

    @Test fun aMalformedExitDoesNotTurnOutputIntoSuccess() {
        for (code in listOf(null, "no status", 4294967296L, 0.25)) {
            val outcome = parseTermuxResult(TermuxResultBundle(err = -1, stdout = "partial", exitCode = code))
            assertEquals(TERMUX_NO_RESULT, outcome.error)
            assertEquals("partial", outcome.stdout)
        }
    }

    @Test fun errStoredAsTextStillCountsAsAFailure() {
        val outcome = parseTermuxResult(TermuxResultBundle(err = "1", errmsg = "boom"))
        assertEquals("termux_command_failed", outcome.error)
        assertEquals("boom", outcome.detail)
    }
}
