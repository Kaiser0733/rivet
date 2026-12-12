package com.kaiser.rivet.runtime

import android.content.Context
import com.kaiser.rivet.agent.ActionNoLongerAuthorized
import com.kaiser.rivet.agent.requireCurrentAction
import com.kaiser.rivet.runtime.TermuxCheckout.Companion.BYTES
import com.kaiser.rivet.runtime.TermuxCheckout.Companion.ENTRIES
import com.kaiser.rivet.runtime.TermuxCheckout.Companion.NAMES
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspacePath
import com.kaiser.rivet.workspace.WorkspaceText
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Opaque document IDs never leave Rivet. Only the approved cwd crosses into the Termux UID. */
internal class TermuxFolderCopy(
    private val context: Context,
    val workspace: SafWorkspace,
    private val cwd: WorkspacePath,
    private val checkAccess: suspend () -> Unit,
    private val termuxProjects: () -> List<String>?,
) {
    private val revisions = TermuxCopyRevision(context)
    private val token = UUID.randomUUID().toString()
    val recoveryPath = "~/.rivet-sync-$token/files"
    private data class Node(val id: String, val hash: SafWorkspace.BinaryFingerprint?)
    private data class Snapshot(val rootId: String, val entries: Map<String, Node>)
    private data class Change(val hash: SafWorkspace.BinaryFingerprint?, val bytes: ByteArray? = null)

    suspend fun run(command: String, preview: Int, send: suspend (String) -> TermuxRunResult): TermuxRunResult =
        withContext(Dispatchers.IO) { copy(command, preview, send) }

    private suspend fun copy(command: String, preview: Int, send: suspend (String) -> TermuxRunResult): TermuxRunResult {
        checkWrite()
        val bytes = ByteArrayOutputStream()
        val before = try {
            withTimeoutOrNull(SYNC_MS) {
                DataOutputStream(GZIPOutputStream(bytes)).use { snapshot(it) }
            } ?: return failure("termux_copy_not_started", "Folder read timed out.")
        } catch (e: WorkspaceFailure) {
            return failure("termux_copy_not_started", reason(e))
        }
        val scope = "${workspace.tree}\u0000${before.rootId}\u0000${cwd.value}"
        val checkout = TermuxCheckout(context, token, scope, preview, termuxProjects, send)
        val result: TermuxCheckout.Result
        val tree: Map<String, Change>
        try {
            result = checkout.run(bytes.toByteArray(), command)
            tree = readTree(result.tree, before)
        } catch (e: CancellationException) { throw e }
        catch (e: ActionNoLongerAuthorized) { throw e }
        catch (e: TermuxCheckout.Failure) {
            return failure(requireNotNull(e.result.error), e.result.detail)
        } catch (_: Exception) {
            return failure("termux_copy_unconfirmed", "Invalid or incomplete checkout.")
        }

        val output = result.output
        try {
            if (withTimeoutOrNull(SYNC_MS) { apply(before, tree); true } == null) {
                return output.copy(error = "termux_copy_pending", detail = "Provider sync timed out. Check $recoveryPath.")
            }
        } catch (e: CancellationException) { throw e }
        catch (e: ActionNoLongerAuthorized) {
            return output.copy(error = "termux_copy_pending", detail = "Access changed. Check $recoveryPath.")
        } catch (e: WorkspaceFailure) {
            return output.copy(error = "termux_copy_pending", detail = "${reason(e)} Check $recoveryPath.")
        }
        return if (checkout.clean(result.proof)) output else output.copy(error = "termux_copy_retained",
            detail = "Verified provider writes. Check the Termux copy at $recoveryPath.")
    }

    private fun failure(code: String, detail: String? = null) = TermuxRunResult(error = code,
        detail = if (code == "termux_copy_unconfirmed") listOfNotNull(detail, "Check $recoveryPath before retrying.").joinToString(" ") else detail)

    private fun reason(e: WorkspaceFailure) = if (e.reason == WorkspaceFailure.Reason.LIMIT)
        "Private copy limit: $ENTRIES entries, ${BYTES / 1024 / 1024} MiB of files, ${NAMES / 1024} KiB of names. " +
            "Use a smaller relative cwd, or select the existing device or Termux project subfolder in Projects → Move this chat."
        else e.reason.message

    private suspend fun snapshot(out: DataOutputStream? = null): Snapshot {
        val root = workspace.stat(cwd)
        if (!root.directory || !root.capabilities.create) throw WorkspaceFailure(WorkspaceFailure.Reason.PERMISSION)
        val nodes = linkedMapOf<String, Node>()
        val seen = mutableSetOf(root.documentId)
        val buffer = ByteArray(64 * 1024)
        var size = 0L
        var names = 0
        // Provider sizes can be missing. Frame the bytes actually read, with a zero end marker.
        val body = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(data: ByteArray, offset: Int, length: Int) {
                if (length == 0) return
                size += length
                if (size > BYTES) limited()
                out?.writeInt(length)
                out?.write(data, offset, length)
            }
        }
        suspend fun visit(dir: WorkspacePath) {
            val children = workspace.listDirectoryPage(dir, 0, ENTRIES - nodes.size + 1)
            if (children.size > ENTRIES - nodes.size) limited()
            for (entry in children) {
                val path = entry.path.value.removePrefix(if (cwd.isRoot) "" else "${cwd.value}/")
                val key = path.toByteArray()
                names += key.size
                if (nodes.size >= ENTRIES || names > NAMES || (entry.size ?: 0) > BYTES - size && !entry.directory) limited()
                if (!seen.add(entry.documentId) || path in nodes) throw WorkspaceFailure(WorkspaceFailure.Reason.DUPLICATE)
                out?.writeInt(key.size)
                out?.write(key)
                if (entry.directory) {
                    out?.writeInt(-1)
                    nodes[path] = Node(entry.documentId, null)
                    visit(entry.path)
                } else {
                    val hash = workspace.copyFileTo(entry, body, buffer)
                    out?.writeInt(0)
                    nodes[path] = Node(entry.documentId, hash)
                }
            }
        }
        visit(cwd)
        out?.writeInt(0)
        return Snapshot(root.documentId, nodes)
    }

    private fun readTree(raw: ByteArray, before: Snapshot): Map<String, Change> {
        val tree = linkedMapOf<String, Change>()
        var bytes = 0L
        var names = 0
        DataInputStream(GZIPInputStream(raw.inputStream())).use { input ->
            while (true) {
                val length = input.readInt()
                if (length == 0) break
                require(length in 1..(NAMES - names) && tree.size < ENTRIES)
                names += length
                val name = ByteArray(length).also(input::readFully).decodeToString(throwOnInvalidSequence = true)
                val path = WorkspacePath.parse(name)
                require(!path.isRoot && name !in tree)
                if (!path.parent().isRoot) require(tree.getValue(path.parent().value).hash == null)
                val change = when (val size = input.readInt()) {
                    -1 -> Change(null)
                    -2 -> Change(requireNotNull(before.entries[name]?.hash))
                    else -> {
                        require(size >= 0 && size <= BYTES - bytes)
                        val data = ByteArray(size).also(input::readFully)
                        Change(SafWorkspace.BinaryFingerprint(size.toLong(), WorkspaceText.sha256(data)), data)
                    }
                }
                bytes += change.hash?.size ?: 0
                require(bytes <= BYTES)
                tree[name] = change
            }
            require(input.read() == -1)
        }
        return tree
    }

    private suspend fun checkWrite() {
        checkAccess()
        requireCurrentAction()
    }

    private suspend fun apply(base: Snapshot, changes: Map<String, Change>) {
        checkWrite()
        val live = snapshot()
        if (base.rootId != live.rootId) conflict()
        val before = base.entries
        val touched = (before.keys + changes.keys).filter { (it in before) != (it in changes) || before[it]?.hash != changes[it]?.hash }
        fun applied(path: String, snap: Snapshot) =
            (path in snap.entries) == (path in changes) && snap.entries[path]?.hash == changes[path]?.hash
        val pending = touched.filterNot { applied(it, live) }
        for (name in pending) {
            val old = before[name]
            if (old != live.entries[name] || (old != null && name in changes && (old.hash == null) != (changes[name]?.hash == null))) conflict()
            var parent = WorkspacePath.parse(name).parent()
            while (!parent.isRoot) {
                if (parent.value in before && before[parent.value]?.id != live.entries[parent.value]?.id) conflict()
                parent = parent.parent()
            }
            if (name !in changes && old?.hash == null && live.entries.keys.any {
                    it.startsWith("$name/") && it !in before }) conflict()
        }
        if (pending.isEmpty()) return
        revisions.duringWrite {
            fun path(name: String) = WorkspacePath.parse(if (cwd.isRoot) name else "${cwd.value}/$name")
            for (name in pending.filter { it !in changes }.sortedByDescending { it.length }) {
                checkWrite()
                val old = before.getValue(name)
                workspace.deleteIfUnchanged(path(name), old.hash, old.id)
            }
            for (name in pending.filter { it in changes }.sortedBy { it.length }) {
                checkWrite()
                val dest = path(name)
                val body = changes.getValue(name).bytes
                if (body == null) {
                    if (workspace.createDirectory(dest).path != dest) conflict()
                } else {
                    val old = before[name]
                    val id = old?.id ?: workspace.createFile(dest).also { if (it.path != dest) conflict() }.documentId
                    workspace.writeFileFrom(dest, body.inputStream(), old?.hash?.sha256 ?: EMPTY_SHA, id)
                }
            }
            val final = snapshot()
            if (final.rootId != base.rootId || touched.any { !applied(it, final) }) conflict()
        }
    }

    companion object {
        private const val SYNC_MS = 60_000L
        private const val EMPTY_SHA = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        private fun limited(): Nothing = throw WorkspaceFailure(WorkspaceFailure.Reason.LIMIT)
        private fun conflict(): Nothing = throw WorkspaceFailure(WorkspaceFailure.Reason.CONFLICT)
    }
}

// Different providers can expose the same bytes under unrelated document IDs.
internal class TermuxCopyRevision(context: Context) {
    private val store = context.getSharedPreferences("termux-copy-revision", Context.MODE_PRIVATE)
    val value: String get() = store.getString("stamp", "").orEmpty()

    suspend fun duringWrite(block: suspend () -> Unit) = writers.withLock {
        val stamp = UUID.randomUUID().toString()
        fun set(value: String) {
            if (!store.edit().putString("stamp", value).commit()) throw WorkspaceFailure(WorkspaceFailure.Reason.WRITE)
        }
        // After an interrupted copy, do not reuse any opaque provider's size/mtime stamps.
        set("!$stamp")
        try { block() } finally { set(stamp) }
    }

    companion object {
        private val writers = Mutex()
    }
}
