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
import java.util.UUID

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
// Scope stamps and activation IDs live in the host header, never the imported JSON.
internal class PluginPackStore(private val root: File) {
    fun installed(): List<PackIndex> = synchronized(lock) {
        records().map { file -> open(file) { header, _ -> header.index } }.sortedBy { it.packId }
    }

    fun reviewSample(): PackReview = review(sample(), PackSource.Sample)

    fun reviewLocal(input: InputStream, checkCancelled: () -> Unit = {}): PackReview =
        review(CheckedPack.read(input, checkCancelled), PackSource.Local)

    private fun review(checked: CheckedPack, source: PackSource): PackReview = synchronized(lock) {
        val candidate = checked.details(source)
        val existing = installed().firstOrNull { it.packId == candidate.index.packId }
        PackReview(checked, candidate, existing?.let(::preview))
    }

    private data class Header(
        val index: PackIndex,
        val grants: Map<String, String>,
        val tools: List<String>,
        val skills: List<String>,
    )

    private fun header(index: PackIndex) = open(record(index.packId)) { header, _ ->
        checkPack(index == header.index, CHANGED)
        header
    }

    fun preview(selected: PackIndex): PackDetails = synchronized(lock) {
        checked(selected).details(selected.source)
    }

    private fun checked(selected: PackIndex): CheckedPack = open(record(selected.packId)) { header, input ->
        checkPack(header.index == selected, CHANGED)
        val checked = CheckedPack.read(input)
        checkPack(checked.details(selected.source).index == selected, "Pack contents changed.")
        if (selected.source == PackSource.Sample) {
            checkPack(sample().digest == selected.digest, "Bundled sample changed.")
        }
        checked
    }

    fun activation(index: PackIndex, scope: String): String? = synchronized(lock) {
        header(index).grants[scope]
    }

    fun enable(index: PackIndex, scope: String): String = synchronized(lock) {
        checkPack(scope.matches(HEX))
        val data = checked(index)
        val grants = header(index).grants
        grants[scope]?.let { return it }
        checkPack(installed().count { scope in header(it).grants } < 4,
            "Disable another pack first. The limit is four per project.")
        checkPack(grants.size < MAX_SCOPES, "Too many projects for this pack.")
        val generation = UUID.randomUUID().toString()
        publish(index, data, grants + (scope to generation)) {}
        generation
    }

    fun disable(index: PackIndex, scope: String) = synchronized(lock) {
        val grants = header(index).grants
        if (scope in grants) publish(index, checked(index), grants - scope) {}
    }

    fun choices(scope: String): List<PackChoice> = synchronized(lock) {
        installed().flatMap { index ->
            val record = header(index)
            val generation = record.grants[scope] ?: return@flatMap emptyList()
            val ref = PackRef(index.packId, index.version, index.digest, scope, generation)
            record.tools.map { PackChoice(ref, it, tool = true) } +
                record.skills.map { PackChoice(ref, it, tool = false) }
        }
    }

    fun resolve(ref: PackRef): CheckedPack = synchronized(lock) {
        val index = open(record(ref.packId)) { header, _ ->
            checkPack(header.grants[ref.scope] == ref.generation && header.index.digest == ref.digest &&
                header.index.version == ref.version, "Plugin disabled or replaced.")
            header.index
        }
        checked(index)
    }

    fun install(review: PackReview, checkCancelled: () -> Unit = {}) = synchronized(lock) {
        val index = review.candidate.index
        val installed = installed()
        val current = installed.firstOrNull { it.packId == index.packId }
        checkPack(current == review.previous?.index, CHANGED)
        if (current != null) preview(current)
        checkPack(current != null || installed.size < MAX_PACKS, "Remove a pack first. The limit is 16.")
        publish(index, review.checked, emptyMap(), checkCancelled)
    }

    private fun publish(index: PackIndex, data: CheckedPack, grants: Map<String, String>, checkCancelled: () -> Unit) {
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
                output.writeInt(grants.size)
                for ((scope, generation) in grants) {
                    output.writeUTF(scope)
                    output.writeUTF(generation)
                }
                val skills = data.manifest.skills.filter { data.skill(it.id)?.userInvocable == true }
                output.writeInt(data.manifest.tools.size)
                data.manifest.tools.forEach { output.writeUTF(it.id) }
                output.writeInt(skills.size)
                skills.forEach { output.writeUTF(it.id) }
                data.writeTo(output)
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
        header(selected)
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

    private fun <T> open(file: File, read: (Header, DataInputStream) -> T): T {
        val id = file.name.removeSuffix(SUFFIX)
        checkPack(validPackId(id) && Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS))
        return DataInputStream(Files.newInputStream(file.toPath(), NOFOLLOW_LINKS)).use { input ->
            val magic = input.readInt()
            checkPack(magic == MAGIC || magic == DISABLED_MAGIC)
            val version = input.readUTF()
            val label = input.readUTF()
            val digest = input.readUTF()
            val sourceName = input.readUTF()
            val source = PackSource.entries.firstOrNull { it.name == sourceName }
                ?: throw PackProblem("Invalid pack source.")
            checkPack(validVersion(version) && validLabel(label, 64) && digest.matches(HEX))
            fun count(max: Int) = if (magic == DISABLED_MAGIC) 0 else input.readInt().also { checkPack(it in 0..max) }
            val grants = mutableMapOf<String, String>()
            repeat(count(MAX_SCOPES)) {
                val scope = input.readUTF()
                val generation = input.readUTF()
                checkPack(scope.matches(HEX) && generation.matches(ACTIVATION) && scope !in grants)
                grants[scope] = generation
            }
            val ids = mutableSetOf<String>()
            fun ids(max: Int) = List(count(max)) {
                input.readUTF().also { checkPack(validLocalId(it) && ids.add(it)) }
            }
            read(Header(PackIndex(id, version, label, digest, source), grants, ids(4), ids(8)), input)
        }
    }

    private fun CheckedPack.details(source: PackSource): PackDetails =
        PackDetails(PackIndex(manifest.packId, manifest.version, manifest.label, digest, source), manifest)

    private fun sample(): CheckedPack = javaClass.getResourceAsStream("/rivet-packs/project-overview.rivetpack.json")
        ?.use { CheckedPack.read(it) } ?: throw PackProblem("Sample not found.")

    private companion object {
        val lock = Any()
        val HEX = Regex("[0-9a-f]{64}")
        val ACTIVATION = Regex("[a-f0-9-]{36}")
        const val DISABLED_MAGIC = 0x52565031
        const val MAGIC = 0x52565032
        const val MAX_SCOPES = 64
        const val SUFFIX = ".pack"
        const val MAX_PACKS = 16
        const val CHANGED = "Installed pack changed. Review it again."
    }
}
