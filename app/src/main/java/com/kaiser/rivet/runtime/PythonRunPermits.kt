package com.kaiser.rivet.runtime

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.file.Files

internal object PythonRunPermits {
    private class Permit(val owner: RandomAccessFile, val lock: FileLock, val handle: String)

    private val open = mutableMapOf<File, Map<String, Permit?>>()
    private val oldPipe = Regex("[0-9a-f]{32}-(_ssl|unicodedata)\\.pipe")

    @Synchronized fun environment(root: File, session: String): List<String> {
        val dir = File(root, ".python-runs")
        val permits = open.getOrPut(dir) {
            val usable = !Files.isSymbolicLink(dir.toPath()) && (dir.isDirectory || dir.mkdir())
            if (usable) dir.listFiles().orEmpty().filter {
                oldPipe.matches(it.name) && !it.name.startsWith("$session-")
            }.forEach { it.delete() }
            listOf("_ssl", "unicodedata").associateWith { module ->
                if (usable) create(File(dir, "$session-$module.pipe")) else null
            }
        }
        return listOf("RIVET_PYTHON_SESSION=$session",
            "RIVET_SSL_PERMIT=${permits["_ssl"]?.handle ?: "unavailable"}",
            "RIVET_UNICODE_PERMIT=${permits["unicodedata"]?.handle ?: "unavailable"}")
    }

    private fun create(path: File): Permit? {
        var owner: RandomAccessFile? = null
        try {
            Os.mkfifo(path.path, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
            owner = RandomAccessFile(path, "rw")
            val stat = Os.fstat(owner.fd)
            if (!OsConstants.S_ISFIFO(stat.st_mode)) throw IOException("invalid module permit")
            // Byte zero serializes children; the lock on byte one proves the owner is alive.
            val lock = owner.channel.tryLock(1, 1, false) ?: throw IOException("module permit in use")
            // Pipe bytes live in the kernel while this process holds the descriptor.
            owner.write('Y'.code)
            return Permit(owner, lock, "${stat.st_dev}:${stat.st_ino}:${path.absolutePath}")
        } catch (_: Exception) {
            try { owner?.close() } catch (_: IOException) { }
            return null
        }
    }
}
