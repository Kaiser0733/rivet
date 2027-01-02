package com.kaiser.rivet.chat

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Conversation attachments must outlive Android's cache directory: a vanished image
 * rewrites the earlier wire message and breaks the provider's cached prefix.
 */
internal object DurableMediaPaths {
    private val directories = listOf("shared-in", "video-input", "project-vision")
    private const val TEMP_PREFIX = ".rivet-migrate-"
    private const val TEMP_SUFFIX = ".tmp"
    private val migrationLock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var roots: Pair<String, String>? = null
    private var configuredPair: Pair<String, String>? = null

    fun configure(context: Context) {
        val cacheDir = context.cacheDir
        val filesDir = context.filesDir
        val cache = cacheDir.absolutePath.trimEnd('/')
        val files = filesDir.absolutePath.trimEnd('/')
        val pair = cache to files
        val shouldMigrate = synchronized(this) {
            roots = pair
            if (configuredPair == pair) {
                false
            } else {
                configuredPair = pair
                true
            }
        }
        if (!shouldMigrate) return
        scope.launch {
            synchronized(migrationLock) {
                runCatching {
                    for (name in directories) {
                        moveDirectory(File(cacheDir, name), File(filesDir, name))
                    }
                }
            }
        }
    }

    fun resolve(path: String): String {
        val (legacy, durable) = roots ?: return path
        if (!path.startsWith(legacy + "/")) return path
        if (File(path).isFile) return path
        val migrated = durable + path.removePrefix(legacy)
        return if (File(migrated).isFile) migrated else path
    }

    fun isFile(path: String): Boolean = File(resolve(path)).isFile

    private fun moveDirectory(source: File, destination: File) {
        if (!source.exists()) return
        if (source.isDirectory && !destination.exists() && source.renameTo(destination)) return
        if (!source.isDirectory) {
            moveFile(source, destination)
            return
        }
        cleanStaleTempFiles(destination)
        source.walkBottomUp().forEach { entry ->
            if (entry.isDirectory) {
                // Only removes empty directories so colliding legacy files stay intact.
                entry.delete()
            } else if (entry.isFile) {
                val relative = entry.relativeTo(source).path
                moveFile(entry, File(destination, relative))
            }
        }
    }

    private fun cleanStaleTempFiles(destination: File) {
        if (!destination.isDirectory) return
        destination.walkBottomUp().forEach { entry ->
            if (entry.isFile && entry.name.startsWith(TEMP_PREFIX) && entry.name.endsWith(TEMP_SUFFIX)) {
                entry.delete()
            }
        }
    }

    private fun moveFile(source: File, target: File) {
        if (!source.isFile) return
        if (target.exists()) {
            // Only retire the legacy copy when the durable target is verified byte-identical.
            if (target.isFile && sameBytes(source, target)) source.delete()
            return
        }
        val parent = target.parentFile ?: return
        if (!parent.isDirectory && !parent.mkdirs()) return
        if (target.exists()) {
            if (target.isFile && sameBytes(source, target)) source.delete()
            return
        }
        val temp = try {
            File.createTempFile(TEMP_PREFIX, TEMP_SUFFIX, parent)
        } catch (_: Exception) {
            return
        }
        try {
            copyToFile(source, temp)
            if (!sameBytes(source, temp)) return
            if (target.exists()) {
                if (target.isFile && sameBytes(source, target)) source.delete()
                return
            }
            val published = try {
                Files.move(temp.toPath(), target.toPath())
                true
            } catch (_: FileAlreadyExistsException) {
                false
            } catch (_: Exception) {
                !target.exists() && temp.renameTo(target)
            }
            if ((published || target.isFile) && target.isFile && sameBytes(source, target)) {
                source.delete()
            }
        } catch (_: Exception) {
            // Leave the source recoverable on low storage or transient I/O errors.
        } finally {
            temp.delete()
        }
    }

    private fun copyToFile(source: File, destination: File) {
        FileInputStream(source).use { input ->
            FileOutputStream(destination).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                output.flush()
                output.fd.sync()
            }
        }
    }

    private fun sameBytes(first: File, second: File): Boolean {
        if (!first.isFile || !second.isFile) return false
        val length = first.length()
        if (length != second.length()) return false
        return try {
            FileInputStream(first).use { a ->
                FileInputStream(second).use { b ->
                    val bufA = ByteArray(64 * 1024)
                    val bufB = ByteArray(64 * 1024)
                    var compared = 0L
                    var same = false
                    while (true) {
                        val readA = a.read(bufA)
                        if (readA < 0) {
                            same = b.read() < 0 && compared == length
                            break
                        }
                        var offset = 0
                        var eofB = false
                        while (offset < readA) {
                            val readB = b.read(bufB, offset, readA - offset)
                            if (readB < 0) {
                                eofB = true
                                break
                            }
                            offset += readB
                        }
                        if (eofB) break
                        var mismatch = false
                        for (i in 0 until readA) {
                            if (bufA[i] != bufB[i]) {
                                mismatch = true
                                break
                            }
                        }
                        if (mismatch) break
                        compared += readA
                    }
                    same
                }
            }
        } catch (_: Exception) {
            false
        }
    }
}
