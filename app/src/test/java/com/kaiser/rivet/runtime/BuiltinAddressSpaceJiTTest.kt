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
            if limit > 0:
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

    @Test fun virtualBackstopRemainsOffWhilePssAndDisabledGatesStayUnchanged() {
        assertEquals(0, addressSpaceLimitBytes(null))
        assertEquals(0, addressSpaceLimitBytes(0))
        assertEquals(0, addressSpaceLimitBytes(MEMORY_CAP_MIN_BYTES))
        assertEquals(0, addressSpaceLimitBytes(MEMORY_CAP_MAX_BYTES))
        assertEquals(256L shl 20, memoryCapBytes(1))
        assertEquals(768L shl 20, memoryCapBytes(Long.MAX_VALUE))
    }

    @Test fun agentSandboxAllowsGoClassVirtualReservationAndToolVersions() {
        val limit = addressSpaceLimitBytes(memoryCapBytes(Long.MAX_VALUE))
        assertEquals("the agent sandbox must not cap virtual address space", 0L, limit)
        val python = listOf(File("/usr/bin/python3"), File("/bin/python3"))
            .firstOrNull { it.canExecute() }
        assumeTrue("Linux Python fixture", python != null && File("/proc/self/statm").isFile)
        // A Go runtime reserves its page summaries and heap arena hints up front. The old
        // 2.4 GiB RLIMIT_AS made this four-GiB reservation fail; the PSS watchdog below
        // still caps real resident memory.
        val script = """
            import mmap, sys, resource
            limit = int(sys.argv[1])
            if limit > 0:
                resource.setrlimit(resource.RLIMIT_AS, (limit, limit))
            region = mmap.mmap(-1, 4 * 1024**3, prot=0,
                flags=mmap.MAP_PRIVATE | mmap.MAP_ANONYMOUS)
            region.close()
            print("reserved")
        """.trimIndent()
        fun run(vararg args: String): Pair<Int, String> {
            val process = ProcessBuilder(*args).redirectErrorStream(true).start()
            try {
                assertTrue(process.waitFor(20, TimeUnit.SECONDS))
                return process.exitValue() to process.inputStream.bufferedReader().use { it.readText().trim() }
            } finally {
                process.destroyForcibly()
            }
        }
        val (code, out) = run(python!!.path, "-IS", "-c", script, limit.toString())
        assertEquals(out, 0, code)
        assertEquals("reserved", out)
        // Prove the host stand-ins for the bundled Go/native commands still answer under
        // the same limit policy (actual arm64 binaries are exercised on the device).
        for ((path, versionArgs) in listOf(
            "/usr/bin/gh" to arrayOf("--version"),
            "/usr/bin/jq" to arrayOf("--version"),
            "/usr/bin/rg" to arrayOf("--version"),
            "/usr/bin/ssh" to arrayOf("-V"),
            "/usr/bin/tar" to arrayOf("--version"),
            "/usr/bin/zip" to arrayOf("-v"),
        )) {
            val binary = File(path)
            if (!binary.canExecute()) continue
            val (status, text) = run(binary.path, *versionArgs)
            assertEquals("$path under agent address-space policy: $text", 0, status)
            assertTrue("$path should print a version: $text", text.isNotBlank())
        }
    }
}
