package com.kaiser.rivet.plugin

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal enum class PackSource { Local, Sample }

internal data class PackIndex(
    val packId: String,
    val version: String,
    val label: String,
    val digest: String,
    val source: PackSource,
)

internal data class PackDetails(val index: PackIndex, val manifest: PluginPackManifest)

internal class PackReview internal constructor(
    internal val checked: CheckedPack,
    val candidate: PackDetails,
    val previous: PackDetails?,
)

// A record contains its own short index. Listing never opens all the skill bodies.
// No grants, activation state or URIs are persisted alongside imported data.
internal class PluginPackStore(private val root: File) {
    fun installed(): List<PackIndex> = synchronized(lock) {
        records().map { file -> open(file) { index, _ -> index } }.sortedBy { it.packId }
    }

    fun reviewSample(): PackReview = review(sample(), PackSource.Sample)

    fun reviewLocal(input: InputStream, checkCancelled: () -> Unit = {}): PackReview =
        review(CheckedPack.read(input, checkCancelled), PackSource.Local)

    private fun review(checked: CheckedPack, source: PackSource): PackReview = synchronized(lock) {
        val candidate = checked.details(source)
        val existing = installed().firstOrNull { it.packId == candidate.index.packId }
        PackReview(checked, candidate, existing?.let(::preview))
    }

    fun preview(selected: PackIndex): PackDetails = synchronized(lock) {
        open(record(selected.packId)) { index, input ->
            checkPack(index == selected, CHANGED)
            val checked = CheckedPack.read(input)
            val details = checked.details(index.source)
            checkPack(details.index == index, "Pack contents changed.")
            if (index.source == PackSource.Sample) {
                checkPack(sample().digest == index.digest, "Bundled sample changed.")
            }
            details
        }
    }

    fun install(review: PackReview, checkCancelled: () -> Unit = {}) = synchronized(lock) {
        val index = review.candidate.index
        val installed = installed()
        val current = installed.firstOrNull { it.packId == index.packId }
        checkPack(current == review.previous?.index, CHANGED)
        if (current != null) preview(current)
        checkPack(current != null || installed.size < MAX_PACKS, "Remove a pack first. The limit is 16.")
        val target = record(index.packId)
        val staging = File.createTempFile(".pending-", ".tmp", root)
        try {
            FileOutputStream(staging).use { file ->
                val output = DataOutputStream(file)
                output.writeInt(MAGIC)
                output.writeUTF(index.version)
                output.writeUTF(index.label)
                output.writeUTF(index.digest)
                output.writeUTF(index.source.name)
                review.checked.writeTo(output)
                output.flush()
                file.fd.sync()
            }
            checkCancelled()
            Files.move(staging.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            Unit
        } finally {
            staging.delete()
        }
    }

    fun remove(selected: PackIndex) = synchronized(lock) {
        val target = record(selected.packId)
        open(target) { index, _ -> checkPack(index == selected, CHANGED) }
        Files.delete(target.toPath())
    }

    private fun records(): List<File> {
        checkRoot()
        val files = root.listFiles() ?: throw IOException()
        val records = files.filter {
            if (it.name.startsWith(".pending-") && it.name.endsWith(".tmp")) it.delete()
            it.name.endsWith(SUFFIX)
        }
        checkPack(records.size <= MAX_PACKS, "Too many pack records.")
        return records
    }

    private fun checkRoot() {
        if (!root.isDirectory && !root.mkdirs()) throw IOException()
        checkPack(!Files.isSymbolicLink(root.toPath()), "Invalid pack storage.")
    }

    private fun record(id: String): File {
        checkPack(validPackId(id))
        checkRoot()
        return File(root, id + SUFFIX)
    }

    private fun <T> open(file: File, read: (PackIndex, DataInputStream) -> T): T {
        val id = file.name.removeSuffix(SUFFIX)
        checkPack(validPackId(id) && Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS))
        return DataInputStream(Files.newInputStream(file.toPath(), NOFOLLOW_LINKS)).use { input ->
            checkPack(input.readInt() == MAGIC)
            val version = input.readUTF()
            val label = input.readUTF()
            val digest = input.readUTF()
            val sourceName = input.readUTF()
            val source = PackSource.entries.firstOrNull { it.name == sourceName }
                ?: throw PackProblem("Invalid pack source.")
            checkPack(validVersion(version) && validLabel(label, 64) && digest.matches(HEX))
            read(PackIndex(id, version, label, digest, source), input)
        }
    }

    private fun CheckedPack.details(source: PackSource): PackDetails =
        PackDetails(PackIndex(manifest.packId, manifest.version, manifest.label, digest, source), manifest)

    private fun sample(): CheckedPack = javaClass.getResourceAsStream("/rivet-packs/project-overview.rivetpack.json")
        ?.use { CheckedPack.read(it) } ?: throw PackProblem("Sample not found.")

    private companion object {
        val lock = Any()
        val HEX = Regex("[0-9a-f]{64}")
        const val MAGIC = 0x52565031
        const val SUFFIX = ".pack"
        const val MAX_PACKS = 16
        const val CHANGED = "Installed pack changed. Review it again."
    }
}
