package com.kaiser.rivet.runtime

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class CheckpointObjects(private val directory: File) {
    private data class Location(val pack: File, val size: Long)

    private var index: Map<String, Location>? = null

    private fun entries(): Map<String, Location> = index ?: buildMap {
        for (pack in packs()) ZipFile(pack).use { archive ->
            val names = archive.entries()
            while (names.hasMoreElements()) {
                val entry = names.nextElement()
                put(entry.name, Location(pack, entry.size))
            }
        }
    }.also { index = it }

    private fun packs(): List<File> = directory.listFiles().orEmpty().filter { it.extension == "pack" }

    private fun location(entry: CheckpointEntry): Location? =
        entries()[entry.sha256]?.takeIf { it.size == entry.size }

    fun contains(entry: CheckpointEntry): Boolean = location(entry) != null

    suspend fun linkInto(target: CheckpointObjects, entries: Collection<CheckpointEntry>) {
        val context = currentCoroutineContext()
        val needed = mutableSetOf<File>()
        for (entry in entries) {
            context.ensureActive()
            if (!entry.directory && !target.contains(entry)) {
                needed += location(entry)?.pack ?: throw CheckpointFailure("corrupt")
            }
        }
        if (needed.isEmpty()) return
        target.directory.mkdirs()
        for (pack in needed) {
            context.ensureActive()
            val local = File(target.directory, pack.name)
            val link = if (local.exists()) File(target.directory, "${UUID.randomUUID()}.pack") else local
            Files.createLink(link.toPath(), pack.toPath())
            target.index = null
        }
    }

    inner class Capture : AutoCloseable {
        private val saved = entries()
        private val added = mutableSetOf<String>()
        private var staging: PackWriter? = null

        fun store(source: File, entry: CheckpointEntry, buffer: ByteArray, checkActive: () -> Unit) {
            val hash = requireNotNull(entry.sha256)
            if (saved[hash]?.size == entry.size || !added.add(hash)) return
            val writer = staging ?: PackWriter(directory).also { staging = it }
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            writer.add(hash) { output ->
                source.inputStream().use { input ->
                    while (true) {
                        checkActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        bytes += count
                    }
                }
            }
            if (bytes != entry.size || digest.digest().fingerprintHex() != hash) {
                throw CheckpointFailure("undo_conflict")
            }
        }

        fun publish() {
            val writer = staging ?: return
            writer.publish(File(directory, "${UUID.randomUUID()}.pack"))
            index = null
        }

        override fun close() {
            staging?.close()
        }
    }

    inner class Reader : AutoCloseable {
        private val open = LinkedHashMap<File, ZipFile>(8, 0.75f, true)

        fun input(entry: CheckpointEntry): InputStream {
            val location = location(entry) ?: throw CheckpointFailure("corrupt")
            val archive = open.getOrPut(location.pack) { ZipFile(location.pack) }
            if (open.size > 8) open.remove(open.keys.first())?.close()
            val stored = archive.getEntry(entry.sha256) ?: throw CheckpointFailure("corrupt")
            return archive.getInputStream(stored)
        }

        fun <T> read(entry: CheckpointEntry, from: (InputStream) -> T): T = input(entry).use(from)

        fun bytes(entry: CheckpointEntry): ByteArray = read(entry) { input ->
            val bytes = input.readBytes()
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).fingerprintHex()
            if (bytes.size.toLong() != entry.size || hash != entry.sha256) {
                throw CheckpointFailure("corrupt")
            }
            bytes
        }

        override fun close() {
            open.values.forEach(ZipFile::close)
        }
    }

    suspend fun discardUnreferenced(referenced: Set<String>, capacity: Long = 500L * 1024 * 1024) {
        val context = currentCoroutineContext()
        val liveByPack = entries().filterKeys { it in referenced }.entries.groupBy { it.value.pack }
        val packs = packs()
        var stored = packs.sumOf { it.length() }
        for (pack in packs) {
            context.ensureActive()
            val before = pack.length()
            val live = liveByPack[pack].orEmpty()
            if (live.isEmpty()) {
                pack.delete()
            } else if (stored > capacity && live.sumOf { it.value.size } < before) {
                retainPackEntries(pack, live.map { it.key }, context::ensureActive)
            }
            stored += pack.length() - before
        }
        index = null
    }

    private fun retainPackEntries(pack: File, keep: List<String>, checkActive: () -> Unit) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        PackWriter(directory).use { writer ->
            ZipFile(pack).use { original ->
                if (original.size() == keep.size) return
                for (hash in keep) writer.add(hash) { output ->
                    original.getInputStream(original.getEntry(hash)).use { input ->
                        while (true) {
                            checkActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                }
            }
            writer.publish(pack)
        }
    }

    private class PackWriter(directory: File) : AutoCloseable {
        private val staging = File.createTempFile(".object-", ".tmp", directory.apply { mkdirs() })
        private val file = FileOutputStream(staging)
        private val zip = ZipOutputStream(file).apply { setLevel(0) }

        fun add(hash: String, write: (ZipOutputStream) -> Unit) {
            zip.putNextEntry(ZipEntry(hash))
            write(zip)
            zip.closeEntry()
        }

        fun publish(target: File) {
            zip.finish()
            zip.flush()
            file.fd.sync()
            zip.close()
            Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        }

        override fun close() {
            try { zip.close() } finally { staging.delete() }
        }
    }
}
