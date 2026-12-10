package com.kaiser.rivet.runtime

import android.content.Context
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspacePath
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** Opaque document IDs never leave Rivet. Only the approved cwd crosses into the Termux UID. */
internal class TermuxFolderCopy(context: Context, val workspace: SafWorkspace, private val cwd: WorkspacePath) {
    private val revisions = TermuxCopyRevision(context)
    private val token = UUID.randomUUID().toString()
    val recoveryPath = "~/.rivet-sync-$token/files"
    private data class Node(val id: String, val body: String?, val hash: SafWorkspace.BinaryFingerprint?)
    private data class Snapshot(val rootId: String, val entries: Map<String, Node>)

    suspend fun run(command: String, preview: Int, send: suspend (String) -> TermuxRunResult): TermuxRunResult {
        val before = try {
            withTimeoutOrNull(SYNC_MS) { snapshot() } ?: return failure("termux_copy_not_started", "Folder read timed out.")
        } catch (e: WorkspaceFailure) {
            return failure("termux_copy_not_started", reason(e))
        }
        val script = TermuxFolderCopy::class.java.getResourceAsStream("termux_checkout.py")
            ?.bufferedReader()?.use { it.readText() } ?: return failure("termux_copy_not_started", "Missing checkout helper.")
        val args = "'$token' ${TermuxCommand.BASH} $ENTRIES $BYTES $NAMES $preview"
        val seed = JsonObject(before.entries.mapValues { (_, node) -> node.body?.let(::JsonPrimitive) ?: JsonNull })
        fun invoke(mode: String) = "python3 -I -S -c ${TermuxCommand.quote(script)} $mode $args"
        val noPython = "no-python:$token"
        val shell = "command -v python3 >/dev/null || { printf '%s' '$noPython'; exit 125; }\n" +
            "exec ${invoke("run")} ${TermuxCommand.quote(seed.toString())} ${TermuxCommand.quote(command)}"
        if (shell.toByteArray().size > WIRE_BYTES) return failure("termux_copy_not_started", "Folder names exceed the transfer limit.")
        val raw = send(shell)
        if (raw.error in setOf("termux_missing", "termux_permission_required", "termux_external_apps_off")) {
            return TermuxRunResult(error = raw.error)
        }
        if (raw.exitCode == 125 && raw.stdout == noPython) return failure("termux_copy_not_started",
            "A private copy needs Python 3 in Termux, or a directly shared folder.")
        if (raw.error != null || raw.exitCode != 0 || raw.truncated || raw.stdout.toByteArray().size > WIRE_BYTES) {
            // Never pass a partial transfer packet, its diagnostics or any encoded file bytes to the model.
            return failure("termux_copy_unconfirmed", raw.error ?: "No complete copy returned.")
        }
        val result = runCatching { Json.parseToJsonElement(raw.stdout).jsonObject }.getOrNull()
        if ((result?.get("token") as? JsonPrimitive)?.content != token) return failure("termux_copy_unconfirmed")
        if ((result["failure"] as? JsonPrimitive)?.content == "retained") return failure("termux_copy_not_started",
            "Three Termux copies remain. Inspect ~/.rivet-sync-*/files and remove only copies you no longer need.")
        if ((result["failure"] as? JsonPrimitive)?.content == "before") return failure("termux_copy_not_started",
            "Termux could not prepare its copy. Check $recoveryPath for partial input files.")
        if ("failure" in result) return failure("termux_copy_unconfirmed", "The staged tree exceeds the limits or contains an unsupported entry.")

        val tree: Map<String, String?>
        val digest: String
        val output: TermuxRunResult
        try {
            tree = readTree(result.getValue("tree").jsonObject)
            digest = result.getValue("sum").jsonPrimitive.content.also { require(it.matches(Regex("[0-9a-f]{64}"))) }
            fun text(key: String) = decode(result.getValue(key).jsonPrimitive.content).also { require(it.size <= preview) }.toString(Charsets.UTF_8)
            output = TermuxRunResult(stdout = text("out"), stderr = text("err"), exitCode = result.getValue("status").jsonPrimitive.int,
                truncated = result.getValue("cut").jsonPrimitive.boolean)
        } catch (_: Exception) { return failure("termux_copy_unconfirmed", "Invalid or incomplete checkout.") }

        try {
            if (withTimeoutOrNull(SYNC_MS) { apply(before, tree); true } == null) {
                return output.copy(error = "termux_copy_pending", detail = "Provider sync timed out. Check $recoveryPath.")
            }
        } catch (e: CancellationException) { throw e }
        catch (e: WorkspaceFailure) {
            return output.copy(error = "termux_copy_pending", detail = "${reason(e)} Check $recoveryPath.")
        }
        val cleaned = send("exec ${invoke("clean")} '$digest'")
        return if (cleaned.failureCode == null) output else output.copy(error = "termux_copy_retained",
            detail = "Verified provider writes. Check the Termux copy at $recoveryPath.")
    }

    private fun failure(code: String, detail: String? = null) = TermuxRunResult(error = code,
        detail = if (code == "termux_copy_unconfirmed") listOfNotNull(detail, "Check $recoveryPath before retrying.").joinToString(" ") else detail)

    private fun reason(e: WorkspaceFailure) = if (e.reason == WorkspaceFailure.Reason.LIMIT)
        "Private copies allow $ENTRIES entries, ${BYTES / 1024} KiB of files and ${NAMES / 1024} KiB of names. Choose a smaller cwd."
        else e.reason.message

    private suspend fun snapshot(): Snapshot {
        val root = workspace.stat(cwd)
        if (!root.directory || !root.capabilities.create) throw WorkspaceFailure(WorkspaceFailure.Reason.PERMISSION)
        val nodes = linkedMapOf<String, Node>()
        val seen = mutableSetOf(root.documentId)
        var size = 0L
        var names = 0
        suspend fun visit(dir: WorkspacePath) {
            for (entry in workspace.listDirectoryPage(dir, 0, ENTRIES - nodes.size + 1)) {
                val path = entry.path.value.removePrefix(if (cwd.isRoot) "" else "${cwd.value}/")
                names += path.toByteArray().size
                if (nodes.size >= ENTRIES || names > NAMES || (entry.size ?: 0) > BYTES - size && !entry.directory) limited()
                if (!seen.add(entry.documentId) || path in nodes) throw WorkspaceFailure(WorkspaceFailure.Reason.DUPLICATE)
                if (entry.directory) {
                    nodes[path] = Node(entry.documentId, null, null)
                    visit(entry.path)
                } else {
                    val stream = ByteArrayOutputStream()
                    val (read, hash) = workspace.readForUpload(entry.path, stream, BYTES - size)
                    if (read.documentId != entry.documentId) conflict()
                    size += hash.size
                    nodes[path] = Node(read.documentId, Base64.getEncoder().encodeToString(stream.toByteArray()), hash)
                }
            }
        }
        visit(cwd)
        return Snapshot(root.documentId, nodes)
    }

    private fun readTree(raw: JsonObject): Map<String, String?> {
        if (raw.size > ENTRIES || raw.keys.sumOf { it.toByteArray().size } > NAMES) limited()
        var bytes = 0
        val tree = raw.mapValues { (name, value) ->
            val path = WorkspacePath.parse(name)
            require(!path.isRoot)
            if (!path.parent().isRoot) require(raw[path.parent().value] == JsonNull)
            if (value == JsonNull) null else value.jsonPrimitive.content.also {
                bytes += decode(it).size
                if (bytes > BYTES) limited()
            }
        }
        return tree
    }

    private suspend fun apply(base: Snapshot, changes: Map<String, String?>) {
        val live = snapshot()
        if (base.rootId != live.rootId) conflict()
        val before = base.entries
        val touched = (before.keys + changes.keys).filter { (it in before) != (it in changes) || before[it]?.body != changes[it] }
        fun applied(path: String, snap: Snapshot) =
            (path in snap.entries) == (path in changes) && snap.entries[path]?.body == changes[path]
        val pending = touched.filterNot { applied(it, live) }
        for (name in pending) {
            val old = before[name]
            if (old != live.entries[name] || (old != null && name in changes && (old.body == null) != (changes[name] == null))) conflict()
            var parent = WorkspacePath.parse(name).parent()
            while (!parent.isRoot) {
                if (parent.value in before && before[parent.value]?.id != live.entries[parent.value]?.id) conflict()
                parent = parent.parent()
            }
            if (name !in changes && old?.body == null && live.entries.keys.any {
                    it.startsWith("$name/") && it !in before }) conflict()
        }
        if (pending.isEmpty()) return
        revisions.duringWrite {
            fun path(name: String) = WorkspacePath.parse(if (cwd.isRoot) name else "${cwd.value}/$name")
            for (name in pending.filter { it !in changes }.sortedByDescending { it.length }) {
                val old = before.getValue(name)
                workspace.deleteIfUnchanged(path(name), old.hash, old.id)
            }
            for (name in pending.filter { it in changes }.sortedBy { it.length }) {
                val dest = path(name)
                val body = changes[name]
                if (body == null) {
                    if (workspace.createDirectory(dest).path != dest) conflict()
                } else {
                    val old = before[name]
                    val id = old?.id ?: workspace.createFile(dest).also { if (it.path != dest) conflict() }.documentId
                    workspace.writeFileFrom(dest, decode(body).inputStream(), old?.hash?.sha256 ?: EMPTY_SHA, id)
                }
            }
            val final = snapshot()
            if (final.rootId != base.rootId || touched.any { !applied(it, final) }) conflict()
        }
    }

    companion object {
        private const val ENTRIES = 128
        private const val BYTES = 32 * 1024
        private const val NAMES = 8 * 1024
        private const val WIRE_BYTES = 96 * 1024
        private const val SYNC_MS = 20_000L
        private const val EMPTY_SHA = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        private fun decode(text: String) = Base64.getDecoder().decode(text)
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
