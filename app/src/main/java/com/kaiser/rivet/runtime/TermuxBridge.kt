package com.kaiser.rivet.runtime

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.util.Log
import com.kaiser.rivet.agent.FOREGROUND_COMMAND_TIMEOUT_MS
import com.kaiser.rivet.agent.foregroundCommandTimeout
import com.kaiser.rivet.agent.AgentApprovalRequest
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.AgentToolError
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.AgentWorkspaceFailure
import com.kaiser.rivet.agent.PreparedAgentTool
import com.kaiser.rivet.agent.ToolGuidance
import com.kaiser.rivet.workspace.GrantPath
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspacePath
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal class TermuxBridge(context: Context) {
    private val app = context.applicationContext

    fun installed(): Boolean = try {
        @Suppress("DEPRECATION")
        app.packageManager.getApplicationInfo(TermuxCommand.PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) { false }

    fun prepare(
        call: AgentToolCall,
        project: SafWorkspace?,
        resolveGrant: suspend (String) -> SafWorkspace,
    ): PreparedAgentTool {
        val objectArgs = runCatching { Json.parseToJsonElement(call.arguments).jsonObject }.getOrNull()
        val args = runCatching {
            val json = requireNotNull(objectArgs)
            require(json.keys.all { it in setOf("command", "cwd", "timeout_ms") })
            val command = string(json, "command") ?: error("Command is required")
            val cwd = string(json, "cwd").orEmpty()
            val millis = (json["timeout_ms"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            require("timeout_ms" !in json || millis != null)
            buildRunCommandIntent(command, cwd)
            Arguments(command, cwd, foregroundCommandTimeout(millis))
        }.getOrNull() ?: return PreparedAgentTool(call, null, effect = com.kaiser.rivet.agent.AgentToolEffect.ReadOnly) {
            failure(call, "invalid_arguments")
        }
        return PreparedAgentTool(call, AgentApprovalRequest(call, "Run in Termux?",
            args.command + (if (args.cwd.isEmpty()) "" else "\nIn folder: ${args.cwd}") +
                "\nThis command runs with full Termux-user powers, outside Rivet's sandbox.",
            dangerous = true)) {
            val result = try {
                if (!installed()) TermuxRunResult(error = "termux_missing")
                else execute(args, location(args.cwd, project, resolveGrant))
            } catch (e: CancellationException) { throw e }
            catch (e: AgentWorkspaceFailure) { TermuxRunResult(error = e.code) }
            catch (_: WorkspaceFailure) { TermuxRunResult(error = "termux_cwd_unavailable") }
            catch (_: Exception) { TermuxRunResult(error = "termux_unavailable") }
            toolResult(call, result)
        }
    }

    suspend fun test(): String {
        if (!installed()) return requireNotNull(AgentToolError.action("termux_missing"))
        val result = execute(Arguments("echo rivet-ok", "", 10_000), Location(""))
        return result.failureCode?.let { code ->
            listOfNotNull(AgentToolError.action(code), result.detail?.takeIf { it.isNotBlank() })
                .joinToString("\n")
        } ?: listOf(result.stdout, result.stderr)
            .filter { it.isNotBlank() }.joinToString("\n").trim()
            .ifBlank { "Termux returned no text (exit ${result.exitCode ?: "unknown"})." }
    }

    private suspend fun location(
        cwd: String,
        project: SafWorkspace?,
        resolveGrant: suspend (String) -> SafWorkspace,
    ): Location {
        val absolute = cwd.startsWith('/')
        val route = GrantPath.parse(if (absolute) "" else cwd)
        if (route.readOnly) throw AgentWorkspaceFailure("termux_cwd_unavailable")
        val workspace = route.grantId?.let { resolveGrant(it) } ?: project
        if (workspace == null) {
            if (cwd.isEmpty() || absolute) return Location(cwd)
            throw AgentWorkspaceFailure("termux_cwd_unavailable")
        }
        val root = workspace.stat(if (absolute) WorkspacePath.ROOT else route.path)
        val localPath = if (root.directory) sharedStoragePath(workspace, root.documentId) else null
        if (!absolute && localPath == null) throw AgentWorkspaceFailure("termux_cwd_unavailable")
        val providerCanWrite = root.capabilities.create && app.contentResolver.persistedUriPermissions.any {
            it.uri == workspace.tree && it.isWritePermission
        }
        val fallback = if (localPath != null && providerCanWrite) {
            val relative = (if (absolute) WorkspacePath.ROOT else route.path)
                .child(".rivet-termux").child(UUID.randomUUID().toString())
            val toolPrefix = route.qualify(relative.value)
            OutputFiles(workspace, relative, toolPrefix, File(localPath, relative.parent().name + "/" + relative.name).path)
        } else null
        return Location(if (absolute) cwd else localPath.orEmpty(), fallback)
    }

    @Suppress("DEPRECATION")
    private fun sharedStoragePath(workspace: SafWorkspace, documentId: String): String? {
        if (workspace.tree.authority != "com.android.externalstorage.documents" ||
            !DocumentsContract.isTreeUri(workspace.tree) || !documentId.startsWith("primary:")) return null
        val path = runCatching { WorkspacePath.parse(documentId.removePrefix("primary:")) }.getOrNull() ?: return null
        return File(Environment.getExternalStorageDirectory(), path.value).path
    }

    private suspend fun execute(args: Arguments, location: Location): TermuxRunResult = withContext(Dispatchers.Main.immediate) {
        val fallback = location.files
        val returned = CompletableDeferred<TermuxRunResult>()
        val id = UUID.randomUUID().toString()
        val action = app.packageName + ".TERMUX_RESULT." + id
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val callback = PendingIntent.getBroadcast(app, 0,
            Intent(app, TermuxResultReceiver::class.java).setAction(action)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
            PendingIntent.FLAG_ONE_SHOT or mutable)
        try {
            TermuxResultReceiver.register(action) { outcome ->
                returned.complete(outcome.toResult(fallback != null))
            }
            val command = fallback?.let { TermuxCommand.withFileOutput(args.command, it.absolute, OUTPUT_BYTES) } ?: args.command
            val spec = buildRunCommandIntent(args.command, location.cwd)
            val intent = Intent(spec.action).setClassName(TermuxCommand.PACKAGE, spec.service)
                .putExtra("com.termux.RUN_COMMAND_PATH", spec.path)
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf(spec.arguments.first(), command))
                .putExtra("com.termux.RUN_COMMAND_WORKDIR", spec.cwd)
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", spec.background)
                .putExtra("com.termux.RUN_COMMAND_RUNNER", "app-shell")
                .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", callback)
            if (app.startForegroundService(intent) == null) return@withContext TermuxRunResult(error = "termux_missing")

            if (fallback == null) {
                withTimeoutOrNull(args.timeout) { returned.await() } ?: termuxTimeout()
            } else {
                TermuxFileWait(fallback.outputPath, fallback::completedResult, onReadOutcome = { outcome ->
                    Log.d("RivetTermux", "Saved command output: $outcome")
                }).await(returned, args.timeout)
            }
        } catch (_: SecurityException) {
            TermuxRunResult(error = "termux_permission_required")
        } catch (_: IllegalStateException) {
            TermuxRunResult(error = "termux_unavailable")
        } finally {
            callback.cancel()
            TermuxResultReceiver.unregister(action)
        }
    }

    private class OutputFiles(
        val workspace: SafWorkspace,
        val path: WorkspacePath,
        val toolPath: String,
        val absolute: String,
    ) {
        val outputPath = "$toolPath/out.txt"
        private var readFailure: WorkspaceFailure.Reason? = null

        suspend fun completedResult(): TermuxFileRead {
            readFailure = null
            val code = read { workspace.readTextFile(path.child("code")).text.trim().toIntOrNull() }
            return code?.let { result(it) }?.let { TermuxFileRead.Done(it) }
                ?: readFailure?.let { TermuxFileRead.Failed(it) } ?: TermuxFileRead.Missing
        }

        private suspend fun result(exitCode: Int): TermuxRunResult? {
            val output = read { workspace.readTextRegion(path.child("out.txt"), 0, OUTPUT_BYTES) }
            val errors = read { workspace.readTextRegion(path.child("err.txt"), 0, OUTPUT_BYTES) }
            if (output == null || errors == null) return null
            return TermuxRunResult(
                stdout = output.text,
                stderr = errors.text,
                exitCode = exitCode,
                outputPath = outputPath,
                truncated = output.end < output.size || errors.end < errors.size,
            )
        }

        private suspend fun <T> read(block: suspend () -> T): T? =
            try {
                block()
            } catch (failure: WorkspaceFailure) {
                if (readFailure?.retryableTermuxRead() != false) readFailure = failure.reason
                null
            }
    }

    private data class Location(val cwd: String, val files: OutputFiles? = null)
    private data class Arguments(val command: String, val cwd: String, val timeout: Long)
    private fun TermuxOutcome.toResult(filePreview: Boolean) = TermuxRunResult(
        stdout = stdout, stderr = stderr, exitCode = exitCode, error = error,
        detail = detail, capturedBothStreams = capturedBothStreams, truncated = truncated || filePreview &&
            (stdout.toByteArray(Charsets.UTF_8).size > OUTPUT_BYTES || stderr.toByteArray(Charsets.UTF_8).size > OUTPUT_BYTES),
    )

    private fun failure(call: AgentToolCall, code: String) = toolResult(call, TermuxRunResult(error = code))

    private fun toolResult(call: AgentToolCall, result: TermuxRunResult): AgentToolResult {
        val failure = result.failureCode
        var limit = OUTPUT_BYTES
        var content: String
        do {
            content = buildJsonObject {
                failure?.let { code ->
                    put("error", code)
                    AgentToolError.action(code)?.let { put("required_action", it) }
                    result.detail?.let { put("detail", it.take(400)) }
                }
                result.exitCode?.let { put("exit_code", it) }
                if (result.error == "termux_timeout") put("timed_out", true)
                put("stdout", result.stdout.take(limit).dropLastWhile { it.isHighSurrogate() })
                put("stderr", result.stderr.take(limit).dropLastWhile { it.isHighSurrogate() })
                val truncated = result.truncated || result.stdout.length > limit || result.stderr.length > limit
                put("truncated", truncated)
                result.outputPath?.let {
                    put("output_path", it)
                    if (truncated) put("paging", "Use read_file with output_path and its next_offset.")
                }
            }.toString()
            limit /= 2
        } while (content.toByteArray(Charsets.UTF_8).size > AgentLoop.MAX_TOOL_RESULT_BYTES && limit > 0)
        val summary = when (failure) {
            null -> "Termux command finished"
            "termux_nonzero_exit" -> "Termux exited with code ${result.exitCode}"
            else -> AgentToolError.action(failure) ?: failure
        }
        return AgentToolResult(call.id, call.name, content, error = failure != null, summary = summary)
    }

    private fun string(json: JsonObject, key: String): String? {
        val value = json[key] ?: return null
        require(value is JsonPrimitive && value.isString)
        return value.contentOrNull
    }

    companion object {
        private const val OUTPUT_BYTES = AgentLoop.MAX_TOOL_RESULT_BYTES / 4
        val definition = AgentToolDefinition(
            "termux_command",
            "Run a shell command with the Termux user's permissions outside Rivet's sandbox. " +
                "Use cwd for a project-relative, granted-folder, or absolute Termux directory. " +
                "Wait up to two minutes. A timeout ends Rivet's wait. The command may keep running in Termux. This command has no Rivet Undo.",
            buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("command", buildJsonObject { put("type", "string") })
                    put("cwd", buildJsonObject { put("type", "string") })
                    put("timeout_ms", buildJsonObject { put("type", "integer"); put("minimum", 1); put("maximum", FOREGROUND_COMMAND_TIMEOUT_MS) })
                })
                put("required", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("command")) })
                put("additionalProperties", false)
            },
            guidance = ToolGuidance.EXIT_CODE,
        )
    }
}
