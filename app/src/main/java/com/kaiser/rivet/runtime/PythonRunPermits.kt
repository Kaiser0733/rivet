package com.kaiser.rivet.runtime

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.Job

internal object PythonRunPermits {
    private class Permit(val owner: RandomAccessFile, val lock: FileLock, val handle: String)

    private val runFiles = Regex("[0-9a-f]{32}-(_ssl|unicodedata)(\\.pipe)?")
    private val preparedRoots = mutableSetOf<File>()

    @Synchronized fun prepare(root: File) {
        if (!preparedRoots.add(root)) return
        // Only at process startup: another command may own files in both directories.
        for (dir in listOf(File(root, ".python-runs"), status(root))) {
            if (!Files.isSymbolicLink(dir.toPath())) {
                dir.listFiles().orEmpty().filter { runFiles.matches(it.name) }.forEach { it.delete() }
            }
        }
    }

    fun environment(root: File, owner: Job): List<String> {
        val session = UUID.randomUUID().toString().replace("-", "")
        val dir = File(root, ".python-runs")
        val usable = !Files.isSymbolicLink(dir.toPath()) && (dir.mkdir() || dir.isDirectory)
        val permits = listOf("_ssl", "unicodedata").associateWith { module ->
            if (usable) create(File(dir, "$session-$module.pipe")) else null
        }
        owner.invokeOnCompletion {
            for ((name, permit) in permits) {
                try { permit?.owner?.close() } catch (_: IOException) { }
                if (usable && !Files.isSymbolicLink(dir.toPath())) File(dir, "$session-$name.pipe").delete()
                val status = status(root)
                if (!Files.isSymbolicLink(status.toPath())) File(status, "$session-$name").delete()
            }
        }
        return listOf("RIVET_PYTHON_SESSION=$session",
            "RIVET_SSL_PERMIT=${permits["_ssl"]?.handle ?: "unavailable"}",
            "RIVET_UNICODE_PERMIT=${permits["unicodedata"]?.handle ?: "unavailable"}")
    }

    private fun status(root: File) = File(root, "python/lib/python3.12/.rivet-native")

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
