package com.kaiser.rivet.runtime

import android.content.Context
import android.provider.DocumentsContract
import com.kaiser.rivet.workspace.WorkspaceText
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

internal class TermuxCheckout(
    private val context: Context,
    private val token: String,
    scope: String,
    private val preview: Int,
    private val termuxProjects: () -> List<String>?,
    private val send: suspend (String) -> TermuxRunResult,
) {
    private val receipts = context.getSharedPreferences("termux-checkouts", Context.MODE_PRIVATE)
    private val key = WorkspaceText.sha256(scope.toByteArray())
    private val pending = receipts.getStringSet(key, null).orEmpty().mapNotNull {
        val id = it.substringBefore(':')
        val proof = it.substringAfter(':')
        if (id != token && runCatching { UUID.fromString(id).toString() }.getOrNull() == id &&
            proof.matches(SHA)) id to proof else null
    }.toMap().toMutableMap()
    private val script = javaClass.getResourceAsStream("termux_checkout.py")?.bufferedReader()?.use { it.readText() }

    data class Result(val tree: ByteArray, val proof: String, val output: TermuxRunResult)
    class Failure(val result: TermuxRunResult) : Exception()

    // Staging never implies that the command ran. Only the final packet contains it.
    suspend fun run(seed: ByteArray, command: String): Result {
        var offset = 0
        var pin = ""
        while (seed.size - offset > PAGE) {
            val page = call("put", offset, pin, seed)
            pin = page.sha("pin")
            remember(pin)
            offset += PAGE
        }
        val result = call("run", offset, pin, seed) {
            put("hash", WorkspaceText.sha256(seed))
            put("command", encode(command.toByteArray()))
        }
        // A seed ticket cannot authorize removal of the resulting files.
        if (offset != 0) forget()
        val proof = result.sha("proof")
        val size = result.getValue("size").jsonPrimitive.int
        require(size in 1..MAX_ARCHIVE)
        val tree = ByteArray(size)
        var packet = result
        var at = 0
        while (true) {
            val data = packet.bytes("data", PAGE)
            require(data.size == minOf(PAGE, size - at))
            data.copyInto(tree, at)
            at += data.size
            if (at == size) break
            packet = call("get", at, result.sha("pin"))
            require(packet.getValue("offset").jsonPrimitive.int == at)
        }
        require(WorkspaceText.sha256(tree) == result.sha("hash"))
        return Result(tree, proof, TermuxRunResult(
            stdout = result.bytes("out", preview).toString(Charsets.UTF_8),
            stderr = result.bytes("err", preview).toString(Charsets.UTF_8),
            exitCode = result.getValue("status").jsonPrimitive.int,
            truncated = result.getValue("cut").jsonPrimitive.boolean,
        ))
    }

    suspend fun clean(proof: String): Boolean {
        if (selected(token)) return false
        remember(proof)
        return try {
            if (!call("clean") { put("proof", proof) }.getValue("clean").jsonPrimitive.boolean) return false
            forget()
            true
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { false }
    }

    // A recovery folder can itself become a project in Termux's document picker.
    private fun selected(id: String) = context.contentResolver.persistedUriPermissions.any { grant ->
        grant.uri.authority == "com.termux.documents" && runCatching {
            ".rivet-sync-$id" in DocumentsContract.getTreeDocumentId(grant.uri).split('/')
        }.getOrDefault(true)
    }

    private fun remember(proof: String) {
        pending[token] = proof
        save()
    }

    private fun forget() {
        pending.remove(token)
        save()
    }

    private fun save() {
        val edit = receipts.edit()
        if (pending.isEmpty()) edit.remove(key)
        else edit.putStringSet(key, pending.entries.toList().takeLast(32).map { "${it.key}:${it.value}" }.toSet())
        edit.commit()
    }

    private suspend fun call(
        mode: String, offset: Int = 0, pin: String = "", seed: ByteArray? = null,
        extra: JsonObjectBuilder.() -> Unit = {},
    ): JsonObject {
        val first = seed != null && offset == 0
        if (first && pending.keys.removeAll { selected(it) }) save()
        val cleanup = mode == "clean" || first && pending.isNotEmpty()
        val guard = if (cleanup) termuxProjects()?.let { paths ->
            JsonArray(paths.distinct().map(::JsonPrimitive)).takeIf {
                TermuxCommand.quote(it.toString()).toByteArray().size <= 8192
            }
        } else null
        if (mode == "clean" && guard == null) throw Failure(TermuxRunResult(error = "termux_copy_retained"))
        val args = buildJsonObject {
            put("offset", offset)
            put("pin", pin)
            if (guard != null) put("protect", guard)
            if (first && guard != null) put("reap", buildJsonObject {
                pending.entries.take(8).forEach { put(it.key, it.value) }
            })
            if (seed != null) put("data", encode(seed.copyOfRange(offset, minOf(offset + PAGE, seed.size))))
            extra()
        }
        if (script == null) notStarted("Missing Termux checkout helper.")
        val noPython = "no-python:$token"
        val shell = "command -v python3 >/dev/null || { printf '%s' '$noPython'; exit 125; }\n" +
            "exec python3 -I -S -c ${TermuxCommand.quote(script)} $mode $token ${TermuxCommand.BASH} " +
            "$ENTRIES $BYTES $NAMES $preview $PAGE ${TermuxCommand.quote(args.toString())}"
        if (shell.toByteArray().size > WIRE_BYTES) notStarted("The Termux transfer packet was too large.")
        val raw = send(shell)
        if (mode == "put" || mode == "run") {
            if (raw.error in setOf("termux_missing", "termux_permission_required", "termux_external_apps_off")) {
                throw Failure(TermuxRunResult(error = raw.error))
            }
            if (raw.exitCode == 125 && raw.stdout == noPython) notStarted(
                "A private copy needs Python 3 in Termux, or a directly shared folder.")
        }
        if (raw.error != null || raw.exitCode != 0 || raw.truncated || raw.stdout.toByteArray().size > WIRE_BYTES) {
            if (mode == "put") notStarted("Termux did not confirm the upload.")
            throw Failure(TermuxRunResult(error = "termux_copy_unconfirmed", detail = raw.error))
        }
        val response = try {
            Json.parseToJsonElement(raw.stdout).jsonObject.also {
                require(it.getValue("token").jsonPrimitive.content == token)
            }
        } catch (_: Exception) {
            if (mode == "put") notStarted("Termux returned an incomplete upload receipt.")
            throw Failure(TermuxRunResult(error = "termux_copy_unconfirmed"))
        }
        if (first && pending.isNotEmpty()) {
            response.getValue("retired").jsonArray.forEach { pending.remove(it.jsonPrimitive.content) }
            save()
        }
        val failure = response["failure"]?.jsonPrimitive?.content
        if (failure != null) {
            if (mode == "put" || mode == "run" && failure == "before") {
                notStarted("Termux could not prepare its copy. Check free space and the selected folder.")
            }
            throw Failure(TermuxRunResult(error = "termux_copy_unconfirmed",
                detail = "Termux could not return a complete supported tree."))
        }
        return response
    }

    private fun notStarted(detail: String): Nothing =
        throw Failure(TermuxRunResult(error = "termux_copy_not_started", detail = detail))

    private fun encode(data: ByteArray) = Base64.getEncoder().encodeToString(data)
    private fun JsonObject.sha(key: String) = getValue(key).jsonPrimitive.content.also { require(it.matches(SHA)) }
    private fun JsonObject.bytes(key: String, limit: Int) =
        Base64.getDecoder().decode(getValue(key).jsonPrimitive.content).also { require(it.size <= limit) }

    companion object {
        const val ENTRIES = 4096
        const val BYTES = 8 * 1024 * 1024
        const val NAMES = 256 * 1024
        private const val PAGE = 40 * 1024
        private const val WIRE_BYTES = 96 * 1024
        private const val MAX_ARCHIVE = BYTES + NAMES + 1024 * 1024
        private val SHA = Regex("[0-9a-f]{64}")
    }
}
