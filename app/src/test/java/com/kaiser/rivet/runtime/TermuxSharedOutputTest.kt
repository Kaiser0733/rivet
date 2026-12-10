package com.kaiser.rivet.runtime

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TermuxSharedOutputTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun anUnwritableSharedPathCannotRunTheCommandInTermuxHome() {
        val home = temp.newFolder("home")
        val blocked = temp.newFile("not-a-directory").resolve("receipt")
        val script = TermuxCommand.withFileOutput("touch ran", blocked.path).replace(TermuxCommand.BASH, "bash")
        val process = ProcessBuilder("bash", "-c", script).directory(home).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertFalse("Command ran in HOME after the shared path failed", home.resolve("ran").exists())
        assertNotEquals(0, process.waitFor())
        assertTrue(output, output.contains("Command not run"))
    }
}
