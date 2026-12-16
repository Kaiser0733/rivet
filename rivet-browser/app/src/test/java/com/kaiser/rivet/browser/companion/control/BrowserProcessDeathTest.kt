package com.kaiser.rivet.browser.companion.control

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

class BrowserProcessDeathTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun restartAfterEachIndependentWriterExitNeverReoffersAnAttempt() {
        val classPath = listOf(
            BrowserProcessDeathTest::class.java, BrowserDispatchJournal::class.java,
            Unit::class.java, Test::class.java, android.content.Context::class.java
        ).map { File(it.protectionDomain.codeSource.location.toURI()) }
            .distinct().joinToString(File.pathSeparator)
        val points = listOf(
            Disposition.CANCELLED, Disposition.MAY_HAVE_SENT,
            Disposition.MAY_HAVE_SENT, Disposition.VERIFIED
        )
        for ((step, expected) in points.withIndex()) {
            val dir = temp.newFolder()
            val id = UUID.randomUUID()
            val child = ProcessBuilder(
                File(System.getProperty("java.home"), "bin/java").path,
                "-Xmx48m", "-cp", classPath, JournalWriter::class.java.name,
                dir.path, id.toString(), step.toString()
            ).redirectErrorStream(true).start()
            try {
                assertTrue(child.waitFor(15, TimeUnit.SECONDS))
                assertEquals(child.inputStream.bufferedReader().readText(), 23, child.exitValue())
            } finally {
                if (child.isAlive) child.destroyForcibly()
            }
            BrowserDispatchJournal(dir).use { recovered ->
                assertEquals(expected, recovered.receipt(id))
                assertFalse(recovered.prepare(id))
                if (expected == Disposition.MAY_HAVE_SENT) assertFalse(recovered.prepare(UUID.randomUUID()))
                assertEquals(if (step < 2) 0L else 1L, File(dir, "arrivals").length())
            }
        }
    }

    object JournalWriter {
        @JvmStatic
        fun main(args: Array<String>) {
            val dir = File(args[0])
            val id = UUID.fromString(args[1])
            val step = args[2].toInt()
            val arrivals = File(dir, "arrivals")
            val journal = BrowserDispatchJournal(dir)
            val client = Session(journal, { arrivals.appendText("1") }, { arrivals.length() == 1L })
            val save = client.prepare(client.grant(), id)
            if (step >= 1) check(client.worker.arm(save))
            if (step >= 2) check(client.worker.dispatch(save) == Disposition.MAY_HAVE_SENT)
            if (step >= 3) check(client.worker.checkResult(id) == Disposition.VERIFIED)
            // Exit the child JVM with a live writer and no service, journal or UI cleanup.
            exitProcess(23)
        }
    }
}
