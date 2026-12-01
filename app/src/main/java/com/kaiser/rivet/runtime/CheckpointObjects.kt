package com.kaiser.rivet.runtime

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal class CheckpointObjects(private val directory: File) {
    fun store(source: File, entry: CheckpointEntry, buffer: ByteArray, checkActive: () -> Unit) {
        val hash = requireNotNull(entry.sha256)
        val target = objectFile(hash)
        if (target.isFile && target.length() == entry.size) return
        if (!directory.isDirectory && !directory.mkdirs()) throw CheckpointFailure("storage")
        val next = File.createTempFile(".object-", ".tmp", directory)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(source).use { input ->
                FileOutputStream(next).use { output ->
                    while (true) {
                        checkActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
            if (next.length() != entry.size || digest.digest().fingerprintHex() != hash) {
                throw CheckpointFailure("undo_conflict")
            }
            Files.move(next.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        } finally {
            next.delete()
        }
    }

    fun contains(entry: CheckpointEntry): Boolean =
        entry.sha256?.let { objectFile(it).length() == entry.size && objectFile(it).isFile } == true

    fun source(entry: CheckpointEntry): File {
        val file = objectFile(entry.sha256 ?: throw CheckpointFailure("corrupt"))
        if (!file.isFile || file.length() != entry.size) throw CheckpointFailure("corrupt")
        return file
    }

    fun discardUnreferenced(referenced: Set<String>) {
        directory.listFiles()?.forEach { file ->
            if (file.name !in referenced && !file.name.startsWith(".")) file.delete()
        }
    }

    private fun objectFile(hash: String): File {
        if (hash.length != 64 || hash.any { it !in '0'..'9' && it !in 'a'..'f' }) {
            throw CheckpointFailure("corrupt")
        }
        return File(directory, hash)
    }
}
