package com.kaiser.rivet.runtime

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class BuiltinAddressSpaceJiTTest {
    @Test fun freshInterpreterCanMapTlsUnderVirtualPressureWithoutMoreResidentMemory() {
        val python = File("/usr/bin/python3")
        assumeTrue("Linux Python fixture", python.canExecute() && File("/proc/self/statm").isFile)
        // The mapping reserves address space but no pages. Leave the old limit
        // one MiB free before loading the host's real OpenSSL extension.
        val script = """
            import os, mmap, sys, resource
            assert '_ssl' not in sys.modules
            limit = int(sys.argv[1])
            resource.setrlimit(resource.RLIMIT_AS, (limit, limit))
            size = int(open('/proc/self/statm').read().split()[0]) * os.sysconf('SC_PAGE_SIZE')
            reserve = mmap.mmap(-1, 767 * 1024**2 - size, prot=0,
                                flags=mmap.MAP_PRIVATE | mmap.MAP_ANONYMOUS)
            import ssl
            ctx = ssl.create_default_context()
            assert ctx.verify_mode == ssl.CERT_REQUIRED and ctx.check_hostname
            assert int(open("/proc/self/statm").read().split()[1]) * os.sysconf("SC_PAGE_SIZE") < 256 * 1024**2
            print('TLS verified')
        """.trimIndent()
        val process = ProcessBuilder(python.path, "-IS", "-c", script,
            addressSpaceLimitBytes(MEMORY_CAP_MIN_BYTES).toString()).redirectErrorStream(true).start()
        try {
            assertTrue(process.waitFor(15, TimeUnit.SECONDS))
            val out = process.inputStream.bufferedReader().use { it.readText().trim() }
            assertEquals(out, 0, process.exitValue())
            assertEquals("TLS verified", out)
        } finally {
            process.destroyForcibly()
        }
    }

    @Test fun virtualBackstopRemainsFiniteWhilePssAndDisabledGatesStayUnchanged() {
        assertEquals(0, addressSpaceLimitBytes(null))
        assertEquals(0, addressSpaceLimitBytes(0))
        assertEquals(256L shl 20, memoryCapBytes(1))
        assertEquals(768L shl 20, memoryCapBytes(Long.MAX_VALUE))
        assertEquals(2_432L shl 20, addressSpaceLimitBytes(memoryCapBytes(Long.MAX_VALUE)))
    }
}
