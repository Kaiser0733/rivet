package com.kaiser.rivet.runtime

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.util.Log
import com.kaiser.rivet.agent.FOREGROUND_COMMAND_TIMEOUT_MS
import com.kaiser.rivet.agent.foregroundCommandTimeout
import com.kaiser.rivet.agent.ActionNoLongerAuthorized
import com.kaiser.rivet.agent.AgentApprovalRequest
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.AgentToolError
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.AgentWorkspaceFailure
import com.kaiser.rivet.agent.PreparedAgentTool
import com.kaiser.rivet.agent.ToolGuidance
import com.kaiser.rivet.agent.requireCurrentAction
import com.kaiser.rivet.agent.markActionDispatched
import com.kaiser.rivet.workspace.GrantPath
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspacePath
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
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

internal class TermuxBridge(context: Context, private val controller: RuntimeController? = null) {
    private val app = context.applicationContext
    private val runtime by lazy { controller ?: RuntimeController(app) }

    fun installed(): Boolean = termuxApp() != null

    @Suppress("DEPRECATION")
    private fun termuxApp(): ApplicationInfo? = try {
        app.packageManager.getApplicationInfo(TermuxCommand.PACKAGE, 0)
    } catch (_: PackageManager.NameNotFoundException) { null }

    fun prepare(
        call: AgentToolCall,
        project: SafWorkspace?,
        resolveGrant: suspend (String) -> SafWorkspace,
    ) = prepare(call, project, fromAlarm = false, resolveGrant)

    internal fun prepare(
        call: AgentToolCall,
        project: SafWorkspace?,
        fromAlarm: Boolean,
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
                "\nThis runs with full Termux-user powers, outside Rivet's sandbox. For a cloud folder, Rivet copies the selected cwd into Termux.",
            dangerous = true), requiresNativeConsent = fromAlarm) {
            var target: Location? = null
            val result = try {
                if (!installed()) TermuxRunResult(error = "termux_missing")
                else {
                    val location = location(args.cwd, project, resolveGrant)
                    target = location
                    val files = location.files
                    val copy = location.copy
                    if (copy != null) {
                        runtime.withTermuxWorkspaces(identities(copy.workspace, project)) {
                            var received = false
                            copy.run(args.command, OUTPUT_BYTES) { wrapper ->
                                try { execute(args, location, wrapper).also { received = true } }
                                catch (e: ActionNoLongerAuthorized) {
                                    if (!received) throw e
                                    // Cleanup must not erase the first command's result.
                                    TermuxRunResult(error = e.code)
                                }
                            }
                        }
                    } else if (files == null) execute(args, location) else {
                        val run: suspend () -> TermuxRunResult = {
                            location.checkAccess()
                            requireCurrentAction()
                            files.prepare()
                            files.verify(execute(args, location))
                        }
                        runtime.withTermuxWorkspaces(identities(files.workspace, project), run)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: ActionNoLongerAuthorized) { throw e }
            catch (e: AgentWorkspaceFailure) { TermuxRunResult(error = e.code) }
            catch (e: MirrorFailure) { TermuxRunResult(error = e.code, detail = e.path) }
            catch (e: WorkspaceFailure) { TermuxRunResult(error = "termux_cwd_unavailable", detail = e.reason.message) }
            catch (_: Exception) { TermuxRunResult(error = "termux_unavailable") }
            toolResult(call, result, target)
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
        val lostProject = currentCoroutineContext()[TurnRunContext]?.initialWorkspaceId.takeIf { project == null }
        var aliasToVerify: String? = null
        val route = if (cwd.startsWith('/')) {
            if (lostProject != null) return guardedPrivateCwd(cwd, Uri.parse(lostProject), afterLoss = true)
            val root = project?.let(::sharedRoot)
            val primary = Environment.getExternalStorageDirectory()
            val path = root?.let {
                val relative = TermuxWorkspace.relative(it.directory, cwd, primary)
                    ?: it.pickerPaths.firstNotNullOfOrNull { picker -> TermuxWorkspace.relative(picker, cwd) }
                if (relative != null && it.picked != null) aliasToVerify = cwd
                relative ?: termuxApp()?.dataDir
                    ?.let { data -> TermuxWorkspace.termuxSubfolder(cwd.trimEnd('/'), data, primary) }
                    ?.takeIf { alias -> alias.projectedStorage }
                    ?.let { alias -> TermuxWorkspace.relative(it.directory, alias.directory.path)?.also { aliasToVerify = cwd } }
            } ?: return guardedPrivateCwd(cwd, project?.tree)
            GrantPath(null, path)
        } else GrantPath.parse(if (cwd == ".") "" else cwd.removePrefix("./"))
        if (route.readOnly) throw AgentWorkspaceFailure("termux_workspace_read_only")
        val workspace = route.grantId?.let { resolveGrant(it) } ?: project
        if (workspace == null) {
            if (lostProject != null) throw AgentWorkspaceFailure("workspace_unavailable")
            throw AgentWorkspaceFailure("termux_workspace_not_shared")
        }
        val directory = workspace.stat(route.path)
        if (!directory.directory) throw WorkspaceFailure(WorkspaceFailure.Reason.NOT_DIRECTORY)
        if (!directory.capabilities.create) throw AgentWorkspaceFailure("termux_workspace_read_only")
        val checkAccess: suspend () -> Unit = {
            val grantId = route.grantId
            if (grantId != null) {
                val current = try { resolveGrant(grantId) }
                    catch (e: AgentWorkspaceFailure) { throw ActionNoLongerAuthorized(e.code) }
                if (current.tree != workspace.tree) throw ActionNoLongerAuthorized("grant_revoked")
            }
            if (app.contentResolver.persistedUriPermissions.none {
                    it.uri == workspace.tree && it.isReadPermission && it.isWritePermission
                }) {
                throw ActionNoLongerAuthorized(if (grantId == null) "workspace_changed" else "grant_revoked")
            }
        }
        val root = sharedRoot(workspace)
        if (root == null) {
            if (workspace.tree.authority == TERMUX_DOCUMENTS) throw AgentWorkspaceFailure("termux_project_subfolder_required")
            return Location("", toolRoot = route.qualify(route.path.value).ifEmpty { "." },
                copy = TermuxFolderCopy(app, workspace, route.path, checkAccess, ::termuxProjects), checkAccess = checkAccess)
        }
        val local = if (route.path.isRoot) root.directory else File(root.directory, route.path.value)
        val token = UUID.randomUUID().toString()
        val path = route.path.child(".rivet-termux").child(token)
        val folder = File(local, ".rivet-termux/$token")
        val files = OutputFiles(workspace, path, route.qualify(path.value), folder.path, token)
        return Location(local.path, files, root.directory.path, route.prefix ?: ".",
            sharedRoot = root, aliasCwd = aliasToVerify?.takeUnless { it == local.path }, checkAccess = checkAccess)
    }

    private fun termuxProjects(): List<String>? = buildList {
        for (permission in app.contentResolver.persistedUriPermissions) {
            if (!permission.isReadPermission || permission.uri.authority != TERMUX_DOCUMENTS) continue
            // Only the installed Termux provider's own paths can be checked inside its UID.
            val root = runCatching { sharedRoot(permission.uri) }.getOrNull() ?: return null
            add(root.selected.path)
        }
    }

    private fun guardedPrivateCwd(cwd: String, project: Uri?, afterLoss: Boolean = false): Location {
        val refusal = if (afterLoss) "workspace_unavailable" else "termux_workspace_alias_mismatch"
        val trees = buildSet {
            project?.let(::add)
            for (grant in app.contentResolver.persistedUriPermissions) {
                if (grant.isReadPermission && grant.uri.authority in LOCAL_TREE_AUTHORITIES) add(grant.uri)
            }
        }
        val paths = trees.flatMap { tree ->
            val root = sharedRoot(tree) ?: throw AgentWorkspaceFailure(refusal)
            // Check both the projected path and the actual picker path. The
            // latter can have been retargeted or physically alias another tree.
            listOfNotNull(root.directory.path, root.picked?.path)
        }
        val privateCwd = if (afterLoss) TermuxPrivateCwd.outsideProject(cwd, termuxApp()?.dataDir, paths)
            else TermuxPrivateCwd.outsideWorkspaces(cwd, paths)
        if (privateCwd == null) throw AgentWorkspaceFailure(refusal)
        return Location(privateCwd.path, privateCwd = privateCwd)
    }

    private fun identities(workspace: SafWorkspace, project: SafWorkspace?): List<String> {
        val selected = workspace.tree.toString()
        val grantRoot = sharedRoot(workspace)?.directory?.toPath()
        fun overlaps(other: java.nio.file.Path) =
            grantRoot != null && (other.startsWith(grantRoot) || grantRoot.startsWith(other))
        return buildSet {
            add(selected)
            if (project != null) {
                val other = sharedRoot(project)?.directory?.toPath()
                // Opaque IDs need not encode the relationship to the active project.
                if (project.tree.authority == TERMUX_DOCUMENTS || other == null || grantRoot == null || overlaps(other)) {
                    add(project.tree.toString())
                }
            }
            // A grant can be used without a project, then its parent reopened from another chat.
            if (grantRoot != null) for (permission in app.contentResolver.persistedUriPermissions) {
                if (!permission.isReadPermission || permission.uri.toString() in this) continue
                // An alternate Termux picker URI can already have a live
                // sandbox writer. Its symlink target is not readable by Rivet.
                if (permission.uri.authority == TERMUX_DOCUMENTS) {
                    add(permission.uri.toString())
                    continue
                }
                val other = sharedRoot(permission.uri)?.directory?.toPath() ?: continue
                if (overlaps(other)) add(permission.uri.toString())
            }
        }.toList()
    }

    private fun sharedRoot(workspace: SafWorkspace): TermuxWorkspace.Root? = sharedRoot(workspace.tree)

    @Suppress("DEPRECATION")
    private fun sharedRoot(tree: Uri): TermuxWorkspace.Root? {
        if (tree.scheme != "content" || tree.pathSegments.size != 2 || !DocumentsContract.isTreeUri(tree) ||
            tree.encodedQuery != null || tree.encodedFragment != null) return null
        val treeId = DocumentsContract.getTreeDocumentId(tree)
        if (tree.authority == TERMUX_DOCUMENTS) {
            // Only Termux's own DocumentsProvider defines its IDs as absolute paths.
            val provider = app.packageManager.resolveContentProvider(TERMUX_DOCUMENTS, 0) ?: return null
            if (provider.packageName != TermuxCommand.PACKAGE) return null
            return TermuxWorkspace.termuxSubfolder(treeId, provider.applicationInfo?.dataDir ?: return null,
                Environment.getExternalStorageDirectory())
        }
        return TermuxWorkspace.storageRoot(tree.authority, treeId) { id ->
            if (id == "primary") Environment.getExternalStorageDirectory()
            else if (Build.VERSION.SDK_INT >= 30) app.getSystemService(StorageManager::class.java)
                ?.storageVolumes?.firstOrNull { it.uuid != null && it.uuid.equals(id, ignoreCase = true) }?.directory
            else null
        }
    }

    private suspend fun execute(args: Arguments, location: Location, wrapper: String? = null): TermuxRunResult = withContext(Dispatchers.Main.immediate) {
        val fallback = location.files
        val returned = CompletableDeferred<TermuxRunResult>()
        val runToken = UUID.randomUUID().toString()
        val id = runToken
        val action = app.packageName + ".TERMUX_RESULT." + id
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val callback = PendingIntent.getBroadcast(app, 0,
            Intent(app, TermuxResultReceiver::class.java).setAction(action)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
            PendingIntent.FLAG_ONE_SHOT or mutable)
        val registry = controller?.processRegistry
        val runJob = Job()
        val killRequested = AtomicBoolean(false)
        fun requestKill() {
            if (killRequested.compareAndSet(false, true)) {
                runCatching { app.startForegroundService(killTermuxRun(runToken)) }
            }
        }
        val workspaceIdentity = location.files?.workspace?.tree?.toString()
            ?: location.copy?.workspace?.tree?.toString().orEmpty()
        val projectLabel = location.root?.let { File(it).name }?.takeIf { it.isNotBlank() } ?: "Termux"
        val processId = registry?.registerCommand(args.command, location.cwd, workspaceIdentity, projectLabel,
            runJob, started = false)
        runJob.invokeOnCompletion { cause ->
            if (cause != null) {
                requestKill()
                returned.complete(TermuxRunResult(error = "interrupted"))
            }
        }
        var killNeeded = false
        var finished: TermuxRunResult? = null
        try {
            val privateCwd = location.privateCwd
            TermuxResultReceiver.register(action) { outcome ->
                val result = outcome.toResult(fallback != null)
                returned.complete(if (privateCwd != null && privateCwd.wasRefused(result, id)) {
                    TermuxRunResult(error = privateCwd.refusalCode)
                } else result)
            }
            val command = wrapper?.let { TermuxCommand.bridgeWrapper(it, runToken) }
                ?: fallback?.let {
                    TermuxCommand.inSharedDirectory(args.command, requireNotNull(location.root), location.cwd,
                        it.absolute, it.token, OUTPUT_BYTES, location.sharedRoot, location.aliasCwd,
                        runToken = runToken)
                } ?: privateCwd?.command(args.command, id, runToken)
                ?: TermuxCommand.inTermuxOnlyDirectory(args.command, location.cwd, runToken)
            // Enter cwd in the shell: a missing workdir must never send a project command to HOME.
            val spec = buildRunCommandIntent(args.command, "")
            val intent = Intent(spec.action).setClassName(TermuxCommand.PACKAGE, spec.service)
                .putExtra("com.termux.RUN_COMMAND_PATH", spec.path)
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf(spec.arguments.first(), command))
                .putExtra("com.termux.RUN_COMMAND_WORKDIR", spec.cwd)
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", spec.background)
                .putExtra("com.termux.RUN_COMMAND_RUNNER", "app-shell")
                .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", callback)
            location.checkAccess()
            requireCurrentAction()
            markActionDispatched()
            if (app.startForegroundService(intent) == null) {
                finished = TermuxRunResult(error = "termux_missing")
            } else {
                processId?.let { registry?.markCommandRunning(it) }
                finished = if (fallback == null) {
                    val value = withTimeoutOrNull(args.timeout) { returned.await() }
                    if (value == null) {
                        killNeeded = true
                        termuxTimeout()
                    } else value
                } else {
                    val value = TermuxFileWait(fallback.outputPath, fallback::completedResult, onReadOutcome = { outcome ->
                        Log.d("RivetTermux", "Saved command output: $outcome")
                    }).await(returned, args.timeout)
                    if (value.error == "termux_timeout") killNeeded = true
                    value
                }
            }
        } catch (e: CancellationException) {
            killNeeded = true
            throw e
        } catch (_: SecurityException) {
            finished = TermuxRunResult(error = "termux_permission_required")
        } catch (_: IllegalStateException) {
            finished = TermuxRunResult(error = "termux_unavailable")
        } finally {
            callback.cancel()
            TermuxResultReceiver.unregister(action)
            if (killNeeded) requestKill()
            runJob.complete()
            if (processId != null) {
                val result = finished
                if (result != null) {
                    registry.finishCommand(processId, RuntimeCommandResult(
                        exitCode = result.exitCode,
                        stdout = result.stdout,
                        stderr = result.stderr,
                        timedOut = result.error == "termux_timeout",
                        error = result.error,
                        stderrPresent = result.stderr.isNotEmpty(),
                        sync = "not_applicable",
                    ))
                } else {
                    registry.failCommand(processId)
                }
            }
        }
        finished ?: TermuxRunResult(error = "termux_unavailable")
    }

    private fun killTermuxRun(runToken: String): Intent {
        val script = killScript(runToken)
        val spec = buildRunCommandIntent(script, "")
        return Intent(spec.action).setClassName(TermuxCommand.PACKAGE, spec.service)
            .putExtra("com.termux.RUN_COMMAND_PATH", spec.path)
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf(spec.arguments.first(), script))
            .putExtra("com.termux.RUN_COMMAND_WORKDIR", spec.cwd)
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", spec.background)
            .putExtra("com.termux.RUN_COMMAND_RUNNER", "app-shell")
    }

    private fun killScript(runToken: String): String {
        val token = TermuxCommand.safeRunToken(runToken)
        return """
            rundir="${'$'}{HOME:-/tmp}/.rivet-runs/$token"
            rivet_kill() {
                local pid="${'$'}1" sig="${'$'}2" child
                for child in ${'$'}(cat /proc/${'$'}pid/task/*/children 2>/dev/null); do rivet_kill "${'$'}child" "${'$'}sig"; done
                kill -"${'$'}sig" "${'$'}pid" 2>/dev/null
            }
            for file in child.pid outer.pid; do
                if [ -f "${'$'}rundir/${'$'}file" ]; then
                    pid=${'$'}(cat "${'$'}rundir/${'$'}file" 2>/dev/null)
                    case "${'$'}pid" in
                        ''|*[!0-9]*) ;;
                        *) rivet_kill "${'$'}pid" TERM; rivet_kill "${'$'}pid" KILL ;;
                    esac
                fi
            done
            rm -rf -- "${'$'}rundir" 2>/dev/null || true
            rmdir -- "${'$'}{HOME:-/tmp}/.rivet-runs" 2>/dev/null || true
            true
        """.trimIndent()
    }

    private class OutputFiles(
        val workspace: SafWorkspace,
        val path: WorkspacePath,
        val toolPath: String,
        val absolute: String,
        val token: String,
    ) {
        val outputPath = "$toolPath/out.txt"
        private val proof = path.child("access.txt")

        suspend fun prepare() {
            val created = workspace.createToolFile(proof, "$token\n")
            if (created.entry.path != proof) throw WorkspaceFailure(WorkspaceFailure.Reason.WRITE)
        }

        suspend fun verify(result: TermuxRunResult): TermuxRunResult {
            if (result.exitCode == null || result.error != null) return result
            val verified = try {
                workspace.readProjectInstruction(proof, 128) == "seen:$token\n"
            } catch (_: WorkspaceFailure) { false }
            if (verified) return result
            if (result.exitCode == 125 && result.stderr.lineSequence().any { it == TermuxCommand.aliasMismatchMessage(token) }) {
                return TermuxRunResult(error = "termux_workspace_alias_mismatch")
            }
            if (result.exitCode == 125 && result.stderr.lineSequence().any { it == TermuxCommand.deniedMessage(token) }) {
                return result.copy(error = "termux_workspace_permission")
            }
            return TermuxRunResult(error = "termux_workspace_unconfirmed")
        }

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

    private data class Location(
        val cwd: String, val files: OutputFiles? = null, val root: String? = null, val toolRoot: String? = null,
        val copy: TermuxFolderCopy? = null, val sharedRoot: TermuxWorkspace.Root? = null,
        val aliasCwd: String? = null, val privateCwd: TermuxPrivateCwd? = null,
        val checkAccess: suspend () -> Unit = {},
    )
    private data class Arguments(val command: String, val cwd: String, val timeout: Long)
    private fun TermuxOutcome.toResult(filePreview: Boolean) = TermuxRunResult(
        stdout = stdout, stderr = stderr, exitCode = exitCode, error = error,
        detail = detail, capturedBothStreams = capturedBothStreams, truncated = truncated || filePreview &&
            (stdout.toByteArray(Charsets.UTF_8).size > OUTPUT_BYTES || stderr.toByteArray(Charsets.UTF_8).size > OUTPUT_BYTES),
    )

    private fun failure(call: AgentToolCall, code: String) = toolResult(call, TermuxRunResult(error = code))

    private fun toolResult(call: AgentToolCall, result: TermuxRunResult, location: Location? = null): AgentToolResult {
        val failure = result.failureCode
        var limit = OUTPUT_BYTES
        var content: String
        do {
            content = buildJsonObject {
                if (location?.copy != null) {
                    if (result.error == null) {
                        put("workspace", "Synced private copy.")
                        put("file_tool_root", location.toolRoot)
                    }
                    if (result.error in setOf("termux_copy_pending", "termux_copy_unconfirmed", "termux_copy_retained")) {
                        put("recovery_path", location.copy.recoveryPath)
                    }
                } else if (location?.privateCwd != null && result.error == null && result.exitCode != null) {
                    put("workspace", "Not shared. This cwd is Termux-only. For project files, omit cwd or use grants/<id>. " +
                        "If no project is bound, use Projects → Move this chat and select the existing folder.")
                } else if (location?.root != null && result.exitCode != null && result.error == null) {
                    put("workspace_path", location.root)
                    put("file_tool_root", location.toolRoot)
                }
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
            "termux_copy_not_started" -> result.detail ?: "Termux command not started."
            "termux_copy_pending", "termux_copy_unconfirmed", "termux_copy_retained" ->
                listOfNotNull(AgentToolError.action(failure), location?.copy?.recoveryPath).joinToString(" ")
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
        private const val TERMUX_DOCUMENTS = "com.termux.documents"
        private val LOCAL_TREE_AUTHORITIES = setOf(TERMUX_DOCUMENTS,
            "com.android.externalstorage.documents", "com.android.providers.downloads.documents")
        private const val OUTPUT_BYTES = AgentLoop.MAX_TOOL_RESULT_BYTES / 4
        val definition = AgentToolDefinition(
            "termux_command",
            "Termux, no Undo. Use run_command unless the user asks for Termux. Default cwd: chat project. Shared: \$RIVET_WORKSPACE = workspace_path; file tools use file_tool_root. " +
                "Cloud cwd is a temp copy. Absolute cwd outside project is Termux-only. Timeout won't stop Termux.",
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
