package com.kaiser.rivet.runtime

import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltinOutputJiTTest {
    @Test fun aNoisyLongRunCannotKeepGrowingItsSpillOrOfferAnIncompleteHandle() {
        val folder = Files.createTempDirectory("long-run-output").toFile()
        try {
            val cache = CommandOutputCache(folder)
            val spool = cache.begin("one")
            val chunk = ByteArray(64 * 1024)
            repeat(260) { spool.append(it % 2 == 0, chunk, chunk.size) }
            val count = folder.walk().filter { it.isFile }.sumOf { it.length() }
            assertTrue("spill grew to $count bytes", count <= 16L * 1024 * 1024)
            assertThrows(IOException::class.java) { spool.finish(true) }
            assertEquals(0, cache.size())
            assertTrue(folder.listFiles().orEmpty().isEmpty())
        } finally {
            folder.deleteRecursively()
        }
    }
}
