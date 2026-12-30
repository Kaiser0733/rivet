package com.kaiser.rivet.agent


import com.kaiser.rivet.runtime.MirrorFailure
import com.kaiser.rivet.runtime.ProjectDeadlineExceeded
import com.kaiser.rivet.runtime.RuntimeCommandResult
import com.kaiser.rivet.runtime.RepositoryDiff
import com.kaiser.rivet.runtime.RepositoryStatus
import com.kaiser.rivet.runtime.ManagedProcessStatus
import com.kaiser.rivet.runtime.ManagedProcessKind
import com.kaiser.rivet.runtime.ManagedProcesses
import com.kaiser.rivet.runtime.CommandOutputCache
import com.kaiser.rivet.runtime.CommandOutputSlicer
import com.kaiser.rivet.runtime.code
import com.kaiser.rivet.runtime.BackgroundLaunch
import com.kaiser.rivet.runtime.ProcessOutputSnapshot
import com.kaiser.rivet.runtime.PreviewPaths
import com.kaiser.rivet.runtime.PreviewLaunch
import com.kaiser.rivet.runtime.ProjectDownloader
import com.kaiser.rivet.runtime.DownloadFailure
import com.kaiser.rivet.runtime.isVcsPath
import com.kaiser.rivet.workspace.ExternalDeleteFailure
import com.kaiser.rivet.workspace.ExternalDeleteGuard
import com.kaiser.rivet.workspace.ExternalDeleteProtection
import com.kaiser.rivet.workspace.GrantPath
import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspaceStructuralStamp
import java.io.InputStream
import java.io.FileInputStream
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import com.kaiser.rivet.runtime.PhoneCaptureTool
import com.kaiser.rivet.shizuku.ShizukuShellException
import com.kaiser.rivet.runtime.ShellUserDirectory
import com.kaiser.rivet.runtime.PhoneIntents
import com.kaiser.rivet.runtime.TermuxBridge
import com.kaiser.rivet.subagent.FileScopeRegistry
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class AgentWorkspaceEntry(val path: String, val directory: Boolean, val size: Long?)
data class AgentFileSnapshot(val path: String, val text: String, val sha256: String, val size: Long)
// `start`/`end` are absolute byte offsets in the document, so a caller can resume
// from `end` and can tell a mid-character offset from a real one.
data class AgentFileRegion(val path: String, val text: String, val sha256: String, val size: Long,
                           val start: Long, val end: Long)
data class AgentCreatedFile(val path: String, val sha256: String? = null, val size: Long? = null,
    val inspectionError: String? = null)
data class AgentSearchHit(val path: String, val line: Int?, val context: String)
data class AgentSearchReport(
    val hits: List<AgentSearchHit>,
    val limited: Boolean,
    val filesScanned: Int,
    val entriesVisited: Int,
    val bytesScanned: Long,
    val skipped: Int,
)
data class AgentTextEdit(val oldText: String, val newText: String)

data class ShizukuFileCommand(
    val action: String,
    val path: String,
    val target: String? = null,
    val content: ByteArray? = null,
    val offset: Long = 0,
    val maxBytes: Int = 16 * 1024,
    val recursive: Boolean = false,
    val overwrite: Boolean = false,
    val append: Boolean = false,
)

class AgentWorkspaceFailure(val code: String) : Exception(code)

interface AgentWorkspace {
    suspend fun stat(path: String): AgentWorkspaceEntry
    suspend fun observeStructural(path: String, recursive: Boolean): WorkspaceStructuralStamp
    suspend fun list(path: String): List<AgentWorkspaceEntry>
    suspend fun listPage(path: String, offset: Int, limit: Int): List<AgentWorkspaceEntry> =
        list(path).asSequence().drop(offset).take(limit).toList()
    suspend fun read(path: String): AgentFileSnapshot
    suspend fun contentHash(path: String): String = read(path).sha256
    // Bounded region read so a document larger than Rivet's in-memory edit bound can
    // still be paged by offset. Implementations that can stream override this; the
    // default keeps the whole-file behaviour for everyone else.
    suspend fun readRegion(path: String, offset: Long, maxBytes: Int): AgentFileRegion {
        val file = read(path)
        val bytes = file.text.toByteArray(Charsets.UTF_8)
        val size = bytes.size.toLong()
        // Advance past a partial character instead of silently serving from the middle
        // of one. The caller sees start != offset and reports invalid_offset.
        var start = offset.coerceAtMost(size).toInt()
        while (start < bytes.size && bytes[start].toInt() and 0xC0 == 0x80) start++
        var end = minOf(start + maxBytes, bytes.size)
        while (end > start && end < bytes.size && bytes[end].toInt() and 0xC0 == 0x80) end--
        if (end < start) end = start
        return AgentFileRegion(path, bytes.copyOfRange(start, end).toString(Charsets.UTF_8),
            file.sha256, size, start.toLong(), end.toLong())
    }
    suspend fun search(path: String, query: String): AgentSearchReport
    suspend fun write(path: String, content: String, expectedHash: String): AgentFileSnapshot
    suspend fun writeDownloaded(path: String, input: InputStream, expectedExistingHash: String?): AgentFileSnapshot =
        throw AgentWorkspaceFailure("unsupported")
    suspend fun patch(path: String, expectedHash: String, edits: List<AgentTextEdit>): AgentFileSnapshot
    suspend fun createFile(path: String): AgentCreatedFile
    // Creates missing parent directories first. The default keeps the old
    // single-file behaviour for implementations that do not model parents.
    suspend fun createFileWithParents(path: String): AgentCreatedFile = createFile(path)
    suspend fun createFileWithParents(path: String, content: String?): AgentCreatedFile {
        val created = createFileWithParents(path)
        if (content == null) return created
        val hash = created.sha256 ?: read(created.path).sha256
        val written = write(created.path, content, hash)
        return created.copy(path = written.path, sha256 = written.sha256, size = written.size)
    }
    suspend fun createDirectory(path: String): AgentWorkspaceEntry
    suspend fun rename(path: String, newName: String, approved: WorkspaceStructuralStamp): AgentWorkspaceEntry
    suspend fun move(path: String, destination: String, approvedSource: WorkspaceStructuralStamp,
                     approvedDestination: WorkspaceStructuralStamp): AgentWorkspaceEntry
    suspend fun delete(path: String, approved: WorkspaceStructuralStamp)
}

private val OUTPUT_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
private const val MAX_FETCH_CHARS = 16_000
class AgentToolExecutor(
    private val workspace: AgentWorkspace,
    private val runCommand: (suspend (String, String, Long) -> RuntimeCommandResult)? = null,
    private val runShellUserCommand: (suspend (String, String, Long) -> RuntimeCommandResult)? = null,
    private val shellUserReady: (() -> Boolean)? = null,
    private val shellIdentity: (() -> String?)? = null,
    private val shizukuFile: (suspend (ShizukuFileCommand) -> String)? = null,
    private val spawnShellUserProcess: (suspend (String, String, Long, String?) -> BackgroundLaunch)? = null,
    private val gitStatus: (suspend () -> RepositoryStatus)? = null,
    private val gitDiff: (suspend (String) -> RepositoryDiff)? = null,
    private val managedProcesses: ManagedProcesses? = null,
    private val startPreview: (suspend (String, String) -> PreviewLaunch)? = null,
    private val downloader: ProjectDownloader? = null,
    private val currentWorkspaceIdentity: suspend () -> String? = { null },
    // The turn's skill catalog snapshot; null when no project session is open.
    private val skills: SkillCatalog? = null,
    // Skills a `/name` gesture already loaded for this turn; the tool must not repeat them.
    private val loadedSkills: Set<String> = emptySet(),
    private val readCommandOutput: (suspend (String, String?) -> CommandOutputCache.CachedOutput?)? = null,
    private val readToolOutput: (suspend (String) -> String?)? = null,
    private val readProcessOutput: (suspend (String, String?, Int?, Int?, String?, Int?) -> ProcessOutputSnapshot?)? = null,
    private val spawnProcess: (suspend (String, String, Long, String?) -> BackgroundLaunch)? = null,
    private val worker: Boolean = false,
    private val preparePhoneShot: ((AgentToolCall) -> PreparedAgentTool)? = null,
    private val prepareTermuxCommand: ((AgentToolCall) -> PreparedAgentTool)? = null,
    private val preparePhoneIntent: ((AgentToolCall) -> PreparedAgentTool?)? = null,
    private val readProjectImage: (suspend (String) -> ProjectImageRead)? = null,
    private val readProjectVideo: (suspend (String) -> ProjectVideoRead)? = null,
    // External-grant deletes are copied into app storage before the provider removes
    // them, because the project checkpoint never sees a grant tree.
    private val externalDeletes: ExternalDeleteGuard? = null,
    private val currentSessionId: () -> String? = { null },
    private val currentTurnId: String? = null,
    private val loadSkill: (suspend (AgentToolCall, String) -> AgentToolResult)? = null,
    private val pluginRead: ((AgentToolCall) -> PreparedAgentTool)? = null,
) {
    suspend fun prepare(call: AgentToolCall): PreparedAgentTool {
        if (worker && call.name in FileScopeRegistry.SHELL_TOOLS) {
            return invalid(call, FileScopeRegistry.WORKER_SHELL_SCOPE_UNAVAILABLE)
        }
        if (call.arguments.toByteArray().size > MAX_ARGUMENT_BYTES) return invalid(call, "arguments_too_large")
        return try {
            when (call.name) {
                "git_status" -> {
                    val args = json.decodeFromString<GitStatusArgs>(call.arguments)
                    val path = path(args.path, root = true)
                    readOnly(call) {
                        val status = if (workspace is RoutedAgentWorkspace && GrantPath.isExternal(path)) {
                            GrantPath.parse(path)
                            RepositoryStatus(present = false)
                        } else gitStatus?.invoke() ?: throw AgentWorkspaceFailure("runtime_unavailable")
                        success(call, boundedGitStatus(status), "Git status")
                    }
                }
                "git_diff" -> {
                    val args = json.decodeFromString<GitDiffArgs>(call.arguments)
                    val path = path(args.path, root = true)
                    readOnly(call) {
                        val diff = if (workspace is RoutedAgentWorkspace && GrantPath.isExternal(path)) {
                            GrantPath.parse(path)
                            RepositoryDiff(present = false, text = "", limited = false, files = 0)
                        } else gitDiff?.invoke(path) ?: throw AgentWorkspaceFailure("runtime_unavailable")
                        var text = diff.text
                        var value = gitDiffValue(diff, text)
                        val totalLines = diff.text.lineSequence().count()
                        while (value.toString().toByteArray(Charsets.UTF_8).size > AgentLoop.MAX_TOOL_RESULT_BYTES) {
                            val half = text.take(text.length / 2).dropLastWhile { it.isHighSurrogate() }
                            text = half.substringBeforeLast('\n', half)
                            value = gitDiffValue(diff, text, extraLimit = true, totalLines = totalLines)
                        }
                        success(call, value, "Git diff")
                    }
                }
                "list_directory" -> {
                    val args = json.decodeFromString<ListArgs>(call.arguments)
                    val path = path(args.path, root = true)
                    require(args.offset in 0..(Int.MAX_VALUE - MAX_LIST_ENTRIES))
                    readOnly(call) {
                        val page = try {
                            workspace.listPage(path, args.offset, MAX_LIST_ENTRIES + 1)
                        } catch (error: AgentWorkspaceFailure) {
                            return@readOnly failure(call, error.code, subject = args.path)
                        } catch (error: WorkspaceFailure) {
                            return@readOnly failure(call, error.reason.name.lowercase(), subject = args.path)
                        }
                        val encoded = mutableListOf<JsonObject>()
                        var remainingBytes = 20 * 1024 - path.toByteArray().size
                        for (entry in page.take(MAX_LIST_ENTRIES)) {
                            val row = buildJsonObject {
                                put("name", entry.path.substringAfterLast('/'))
                                put("path", entry.path)
                                put("type", if (entry.directory) "directory" else "file")
                                if (!entry.directory) entry.size?.let { put("size", it) }
                            }
                            remainingBytes -= row.toString().toByteArray().size + 1
                            if (remainingBytes < 0 && encoded.isNotEmpty()) break
                            encoded += row
                        }
                        success(call, buildJsonObject {
                            put("path", path)
                            put("entries", JsonArray(encoded))
                            put("limited", page.size > encoded.size)
                            if (page.size > encoded.size) put("next_offset", args.offset + encoded.size)
                        }, "Listed  ${path.ifEmpty { "." }}")
                    }
                }
                "read_file" -> {
                    val args = readFileArguments(call.arguments)
                    val path = path(args.path)
                    readOnly(call) {
                        var length = MAX_READ_CHUNK_BYTES
                        var region = workspace.readRegion(path, args.offset, length)
                        if (args.offset > region.size || region.start != args.offset) {
                            throw AgentWorkspaceFailure("invalid_offset")
                        }
                        var value = readRegionValue(path, region)
                        while (value.toString().toByteArray(Charsets.UTF_8).size > AgentLoop.MAX_TOOL_RESULT_BYTES) {
                            if (length <= 1) throw AgentWorkspaceFailure("output_limit")
                            length /= 2
                            region = workspace.readRegion(path, args.offset, length)
                            if (region.start != args.offset) throw AgentWorkspaceFailure("invalid_offset")
                            value = readRegionValue(path, region)
                        }
                        success(call, value, "Read  $path")
                    }
                }
                "read_video" -> {
                    val read = readProjectVideo ?: return invalid(call, "unknown_tool")
                    val path = presentablePath(readFileArguments(call.arguments).path).value
                    readOnly(call) {
                        val result = read(path)
                        success(call, buildJsonObject {
                            put("path", path)
                            put("video_input", result.note)
                            result.size?.let { put("size", it) }
                        }, "Read video $path").copy(videoFrames = result.frames, mediaInputs = result.media)
                    }
                }
                "read_image" -> {
                    val read = readProjectImage ?: return invalid(call, "unknown_tool")
                    val path = presentablePath(readFileArguments(call.arguments).path).value
                    readOnly(call) {
                        val result = read(path)
                        success(call, buildJsonObject {
                            put("path", path)
                            put("image_input", result.note)
                            result.size?.let { put("size", it) }
                        }, "Read image $path").copy(projectImages = listOfNotNull(result.input))
                    }
                }
                "present" -> {
                    if (worker) return invalid(call, "unknown_tool")
                    val args = json.decodeFromString<PresentArguments>(call.arguments)
                    readOnly(call) {
                        val files = try {
                            val resolve = (workspace as? RoutedAgentWorkspace)?.let { it::presentationPath } ?: ::presentablePath
                            verifyPresentedFiles(args.files, workspace::contentHash, resolve, workspace::stat)
                        } catch (error: PresentationFailure) {
                            return@readOnly failure(call, error.code, subject = error.path)
                        } catch (_: IllegalArgumentException) {
                            return@readOnly failure(call, "invalid_arguments")
                        }
                        val images = readProjectImage?.let { read ->
                            files.filterNot { GrantPath.isExternal(it.path) }.mapNotNull { file ->
                                read(file.path).takeIf { it.isImage }?.let { file.path to it }
                            }
                        }.orEmpty()
                        success(call, buildJsonObject {
                            put("presented", files.size)
                            if (images.isNotEmpty()) put("images", buildJsonArray {
                                images.forEach { (path, result) -> add(buildJsonObject {
                                    put("path", path)
                                    put("image_input", result.note)
                                }) }
                            })
                        },
                            "Presented ${files.size} file${if (files.size == 1) "" else "s"}")
                            .copy(presentedFiles = files, projectImages = images.mapNotNull { it.second.input })
                    }
                }
                "search_files" -> {
                    val args = json.decodeFromString<SearchArgs>(call.arguments)
                    val path = path(args.path, root = true)
                    require(args.query.isNotEmpty() && args.query.length <= 256)
                    readOnly(call) {
                        val report = workspace.search(path, args.query)
                        success(call, boundedSearchValue(report), "Searched  \"${args.query.take(48)}\"")
                    }
                }
                "plugin_read" -> if (worker || pluginRead == null) invalid(call, "unknown_tool") else pluginRead.invoke(call)
                "skill" -> {
                    val args = json.decodeFromString<SkillArgs>(call.arguments)
                    require(args.name.isNotBlank() && args.name.length <= 64)
                    PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) {
                        execute(call) {
                            loadSkill?.invoke(call, args.name) ?: skillToolResult(call, skills, args.name, loadedSkills)
                        }
                    }
                }
                "write_file" -> {
                    val args = json.decodeFromString<WriteArgs>(call.arguments)
                    val path = path(args.path); hash(args.expectedSha256)
                    mutation(call, "Edit", path, path.length, modelRequestsApproval = args.askUser) {
                        snapshot(call, workspace.write(path, args.content, args.expectedSha256), "Edited  $path")
                    }
                }
                "apply_patch" -> {
                    val args = json.decodeFromString<PatchArgs>(call.arguments)
                    val path = path(args.path); hash(args.expectedSha256)
                    require(args.edits.isNotEmpty() && args.edits.size <= 100)
                    val edits = args.edits.map { require(it.oldText.isNotEmpty()); AgentTextEdit(it.oldText, it.newText) }
                    mutation(call, "Edit", "$path\n${edits.size} change${if (edits.size == 1) "" else "s"}",
                        path.length, modelRequestsApproval = args.askUser) {
                        snapshot(call, workspace.patch(path, args.expectedSha256, edits), "Edited  $path")
                    }
                }
                "create_file" -> {
                    val args = json.decodeFromString<CreateArgs>(call.arguments); val path = path(args.path)
                    mutation(call, "Create file", path, path.length * 2 + 255,
                        modelRequestsApproval = args.askUser) {
                        val created = workspace.createFileWithParents(path, args.content)
                        success(call, buildJsonObject {
                            put("path", created.path)
                            if (created.path != path) put("requested_path", path)
                            created.sha256?.let { put("sha256", it) }
                            created.size?.let { put("size", it) }
                            if (args.content != null) warnLargeEdit(created.size)
                            created.inspectionError?.let { put("inspection_error", it) }
                        }, "Created  ${created.path}")
                    }
                }
                "create_directory" -> {
                    val args = json.decodeFromString<PathArgs>(call.arguments); val path = path(args.path)
                    mutation(call, "Create folder", path, path.length * 2 + 255,
                        modelRequestsApproval = args.askUser) {
                        val created = workspace.createDirectory(path)
                        success(call, entryValue(created, requestedPath = path), "Created  ${created.path}")
                    }
                }
                "rename_path" -> {
                    val args = json.decodeFromString<RenameArgs>(call.arguments)
                    val path = path(args.path); name(args.newName)
                    val approved = workspace.observeStructural(path, recursive = true)
                    mutation(call, "Rename", "$path\n→ ${args.newName}", path.length * 2 + 765,
                        path, modelRequestsApproval = args.askUser) {
                        val renamed = workspace.rename(path, args.newName, approved)
                        val actualName = renamed.path.substringAfterLast('/')
                        success(call, buildJsonObject {
                            put("source_path", path)
                            put("path", renamed.path)
                            put("new_name", actualName)
                            if (actualName != args.newName) put("requested_name", args.newName)
                            put("type", if (renamed.directory) "directory" else "file")
                        }, "Renamed  ${renamed.path}")
                    }
                }
                "move_path" -> {
                    val args = json.decodeFromString<MoveArgs>(call.arguments)
                    val path = path(args.path); val destination = path(args.destination, root = true)
                    externalTargets(call)
                    val approvedSource = workspace.observeStructural(path, recursive = true)
                    val approvedDestination = workspace.observeStructural(destination, recursive = false)
                    mutation(call, "Move", "$path\n→ ${destination.ifEmpty { "." }}",
                        path.length + destination.length * 2 + 256, path,
                        modelRequestsApproval = args.askUser) {
                        val moved = workspace.move(path, destination, approvedSource, approvedDestination)
                        success(call, buildJsonObject {
                            put("source_path", path)
                            put("destination", destination)
                            put("path", moved.path)
                            put("type", if (moved.directory) "directory" else "file")
                        }, "Moved  ${moved.path}")
                    }
                }
                "delete_path" -> {
                    val args = json.decodeFromString<PathArgs>(call.arguments); val path = path(args.path)
                    val approved = workspace.observeStructural(path, recursive = true)
                    // Decided before the approval so its wording can promise an Undo
                    // only when Rivet can actually keep a copy of the bytes.
                    val protection = externalDeletes
                        ?.takeIf { GrantPath.isExternal(path) && GrantPath.parse(path).grantId != null }
                        ?.plan(path)
                    mutation(call, "Delete", path, path.length, path,
                        modelRequestsApproval = args.askUser, externalProtection = protection) {
                        val staged = if (protection is ExternalDeleteProtection.Available) {
                            externalDeletes?.stage(path, currentSessionId(), currentTurnId)
                        } else null
                        try {
                            workspace.delete(path, approved)
                        } catch (e: Exception) {
                            // A failed provider delete may still have removed part of a
                            // folder. Keep the copy unless the target is provably the same
                            // bytes as when the delete started. This check also has to run
                            // on cancellation, before the staged copy can be cleaned up.
                            withContext(NonCancellable) {
                                val intact = try {
                                    workspace.observeStructural(path, recursive = true) == approved
                                } catch (_: Exception) {
                                    false
                                }
                                if (staged != null && intact) {
                                    runCatching { externalDeletes?.discard(staged) }
                                }
                            }
                            throw e
                        }
                        success(call, buildJsonObject {
                            put("path", path)
                            put("deleted", true)
                            if (protection != null) put("undo_available", staged != null)
                        }, "Deleted  $path")
                    }
                }
                "run_command" -> {
                    val args = json.decodeFromString<CommandArgs>(call.arguments)
                    val hasCommand = args.command.isNotBlank()
                    val outputId = args.outputId?.takeIf(String::isNotBlank)
                    require(hasCommand != (outputId != null)) {
                        "Pass either command or output_id, not both."
                    }
                    require(args.offset == null || args.offset >= 0)
                    require(args.tail == null || args.tail in 1..CommandOutputSlicer.MAX_LINES)
                    require(!(args.offset != null && args.offset > 0 && args.tail != null)) {
                        "Pass either offset or tail, not both."
                    }
                    require(args.maxLines == null || args.maxLines in 1..CommandOutputSlicer.MAX_LINES)
                    require(args.grep == null || args.grep.length <= CommandOutputSlicer.MAX_GREP_CHARS)
                    if (outputId != null) {
                        require(args.byteOffset == null || (args.byteOffset >= 0 &&
                            args.offset == null && args.tail == null && args.grep == null && args.maxLines == null))
                        require(args.outputStream == null ||
                            (args.byteOffset != null && args.outputStream in setOf("stdout", "stderr")))
                        return readOnly(call) {
                            val cached = readCommandOutput?.invoke(outputId, currentWorkspaceIdentity())
                                ?: throw AgentWorkspaceFailure("output_unavailable")
                            if (args.byteOffset != null) {
                                val isStderr = args.outputStream == "stderr"
                                val page = cached.read(args.byteOffset, isStderr)
                                return@readOnly success(call, buildJsonObject {
                                    put("output_id", outputId)
                                    put("output_stream", if (isStderr) "stderr" else "stdout")
                                    put("text", page.text)
                                    put("byte_offset", page.start)
                                    put("total_bytes", page.total)
                                    if (page.end < page.total) put("next_byte_offset", page.end)
                                }, "Paged command output")
                            }
                            val slice = CommandOutputSlicer.slice(
                                cached.stdout, cached.stderr,
                                offset = args.offset, tail = args.tail, grep = args.grep,
                                maxLines = args.maxLines,
                                maxBytes = 18 * 1024,
                            )
                            commandPage(call, outputId, cached.stdoutTruncated, cached.stderrTruncated, slice)
                        }
                    }
                    require(args.byteOffset == null && args.outputStream == null)
                    val shellUser = args.shellUser
                    val shell = com.kaiser.rivet.runtime.currentShell()
                    val reviewed = shell?.state
                    val cwd = if (shellUser) {
                        val requestedCwd = if (args.cwd == ".") "" else args.cwd.orEmpty()
                        require(ShellUserDirectory.validCwd(requestedCwd))
                        if (runShellUserCommand == null || shellUserReady?.invoke() != true) {
                            return invalid(call, "shizuku_not_connected")
                        }
                        requestedCwd
                    } else {
                        val folder = when (args.cwd) {
                            null -> if (args.command.trim() == "rivet-reset") "" else reviewed?.cwd.orEmpty()
                            "." -> ""
                            else -> args.cwd
                        }
                        path(folder, root = true)
                    }
                    val variables = if (shellUser) emptySet() else reviewed?.exports?.keys.orEmpty()
                    val detail = buildString {
                        append(args.command)
                        if (shellUser) append("\nShizuku: ${shellIdentity?.invoke() ?: "connected identity"} outside the project mirror")
                        else if (reviewed?.persistent == true) append("\nShell session: this chat and project")
                        if (cwd.isNotEmpty()) append("\nIn folder: $cwd")
                        if (variables.isNotEmpty()) append("\nSaved variables: " + variables.joinToString())
                    }
                    require(args.timeoutMs >= 1000)
                    PreparedAgentTool(
                        call,
                        AgentApprovalRequest(call, "Run command", detail, dangerous = true),
                        effect = AgentToolEffect.ForegroundCommand,
                        validateTarget = if (shellUser) {
                            { shellUserReady?.invoke() == true }
                        } else {
                            { shell?.state === reviewed }
                        },
                        basicAutonomyRisk = if (!shellUser && variables.isEmpty())
                            ApprovalPolicy.basicCommandRisk(args.command) else BasicAutonomyRisk.Elevated,
                        modelRequestsApproval = args.askUser,
                        blockedReason = if (shellUser) null else ApprovalPolicy.blockedCommandReason(args.command),
                    ) {
                        execute(call) {
                            val result = if (shellUser) {
                                if (shellUserReady?.invoke() != true) throw AgentWorkspaceFailure("shizuku_not_connected")
                                val runner = runShellUserCommand
                                    ?: throw AgentWorkspaceFailure("shizuku_not_connected")
                                runner(args.command, cwd, builtinCommandTimeout(args.timeoutMs.toLong()))
                            } else {
                                if (com.kaiser.rivet.runtime.currentShell() !== shell || shell?.state !== reviewed) {
                                    throw ActionNoLongerAuthorized("approval_changed")
                                }
                                withContext(com.kaiser.rivet.runtime.ShellReview(reviewed)) {
                                    runCommand?.invoke(args.command, cwd, builtinCommandTimeout(args.timeoutMs.toLong()))
                                } ?: throw AgentWorkspaceFailure("runtime_unavailable")
                            }
                            commandResult(call, result, args)
                        }
                    }
                }
                "spawn_process" -> {
                    val args = json.decodeFromString<SpawnProcessArgs>(call.arguments)
                    require(args.command.isNotBlank() && '\u0000' !in args.command &&
                        args.command.toByteArray(Charsets.UTF_8).size <= 8192)
                    require(args.readyWaitMs in 0..10_000)
                    require(args.readyPattern == null || args.readyPattern.length <= 256)
                    val shellUser = args.shellUser
                    val cwd = if (shellUser) {
                        val requested = if (args.cwd == ".") "" else args.cwd
                        require(ShellUserDirectory.validCwd(requested))
                        if (spawnShellUserProcess == null || shellUserReady?.invoke() != true) {
                            return invalid(call, "shizuku_not_connected")
                        }
                        requested
                    } else path(args.cwd, root = true)
                    val detail = buildString {
                        append(args.command)
                        if (shellUser) append("\nShizuku: ${shellIdentity?.invoke() ?: "connected identity"} outside the project mirror")
                        if (cwd.isNotEmpty()) append("\nIn folder: $cwd")
                    }
                    PreparedAgentTool(
                        call,
                        AgentApprovalRequest(call, "Run background command", detail, dangerous = true),
                        effect = AgentToolEffect.PersistentProcess,
                        basicAutonomyRisk = BasicAutonomyRisk.Elevated,
                        modelRequestsApproval = args.askUser,
                        blockedReason = if (shellUser) null else ApprovalPolicy.blockedCommandReason(args.command),
                        validateTarget = if (shellUser) { { shellUserReady?.invoke() == true } } else { { true } },
                    ) {
                        execute(call) {
                            val result = if (shellUser) {
                                if (shellUserReady?.invoke() != true) throw AgentWorkspaceFailure("shizuku_not_connected")
                                spawnShellUserProcess?.invoke(
                                    args.command, cwd, args.readyWaitMs.toLong(), args.readyPattern,
                                ) ?: throw AgentWorkspaceFailure("shizuku_not_connected")
                            } else spawnProcess?.invoke(
                                args.command, cwd,
                                args.readyWaitMs.toLong(), args.readyPattern,
                            ) ?: throw AgentWorkspaceFailure("runtime_unavailable")
                            success(call, buildJsonObject {
                                put("process_id", result.processId)
                                put("status", result.status)
                                if (shellUser) put("shell_user", shellIdentity?.invoke() ?: "adb_shell_uid_2000")
                                result.toolchainWarning?.let { put("toolchain_warning", it) }
                                result.exitCode?.let { put("exit_code", it) }
                                put("stdout", result.stdout)
                                put("stderr", result.stderr)
                                put("stdout_truncated", result.stdoutTruncated)
                                put("stderr_truncated", result.stderrTruncated)
                                if (result.stdoutTruncated) {
                                    put("stdout_earliest_byte", result.stdoutEarliestByte)
                                }
                                if (result.stderrTruncated) {
                                    put("stderr_earliest_byte", result.stderrEarliestByte)
                                }
                                put("stderr_present", result.stderrPresent)
                                result.readyMatched?.let { put("ready_matched", it) }
                                if (result.stdoutTruncated || result.stderrTruncated) {
                                    put("next", "More output may exist. Call process_output with " +
                                        "process_id \"${result.processId}\" to read it with offset, tail, grep, or max_lines.")
                                }
                            }, "Started background process")
                        }
                    }
                }
                "shizuku_file" -> prepareShizukuFile(call)
                "read_tool_output" -> {
                    val args = json.decodeFromString<ReadToolOutputArgs>(call.arguments)
                    require(OUTPUT_ID.matches(args.outputId)) { "invalid output_id" }
                    require(args.offset >= 0) { "offset must be zero or greater" }
                    require(args.limit in 1..MAX_FETCH_CHARS) { "limit is out of range" }
                    readOnly(call) {
                        val full = readToolOutput?.invoke(args.outputId)
                            ?: throw AgentWorkspaceFailure("output_unavailable")
                        val end = minOf(full.length, args.offset + args.limit)
                        val content = if (args.offset >= full.length) "" else full.substring(args.offset, end)
                        success(call, buildJsonObject {
                            put("output_id", args.outputId)
                            put("offset", args.offset)
                            put("content", content)
                            if (end < full.length) put("next_offset", end)
                            put("total_chars", full.length)
                        }, "Read stored tool output")
                    }
                }
                "process_output" -> {
                    val args = json.decodeFromString<ProcessOutputArgs>(call.arguments)
                    val processId = args.processId
                    require(PROCESS_ID.matches(processId))
                    require(args.offset == null || args.offset >= 0)
                    require(args.tail == null || args.tail in 1..CommandOutputSlicer.MAX_LINES)
                    require(!(args.offset != null && args.offset > 0 && args.tail != null)) {
                        "Pass either offset or tail, not both."
                    }
                    require(args.maxLines == null || args.maxLines in 1..CommandOutputSlicer.MAX_LINES)
                    require(args.grep == null || args.grep.length <= CommandOutputSlicer.MAX_GREP_CHARS)
                    readOnly(call) {
                        val identity = currentWorkspaceIdentity()
                            ?: throw AgentWorkspaceFailure("process_unavailable")
                        val output = readProcessOutput?.invoke(
                            processId, identity, args.offset, args.tail, args.grep, args.maxLines,
                        ) ?: throw AgentWorkspaceFailure("process_unavailable")
                        val slice = CommandOutputSlicer.slice(
                            output.stdout, output.stderr,
                            offset = args.offset, tail = args.tail,
                            grep = args.grep, maxLines = args.maxLines,
                            maxBytes = 18 * 1024,
                        )
                        success(call, buildJsonObject {
                            put("process_id", processId)
                            put("status", output.status)
                            put("exit_code", output.exitCode)
                            put("stdout", slice.stdout)
                            put("stderr", slice.stderr)
                            put("stdout_truncated", output.stdoutStart > 0 || slice.stdoutTruncated)
                            put("stderr_truncated", output.stderrStart > 0 || slice.stderrTruncated)
                            put("stdout_earliest_byte", output.stdoutStart)
                            put("stderr_earliest_byte", output.stderrStart)
                            output.stdoutEnd?.let { put("stdout_total_bytes", it) }
                            output.stderrEnd?.let { put("stderr_total_bytes", it) }
                            put("stderr_present", output.stderrPresent || slice.stderrPresent)
                            output.outputId?.let { put("output_id", it) }
                            output.sync?.let { sync ->
                                put("sync", sync.state.code)
                                sync.path?.let { put("sync_path", it) }
                            }
                            put("total_lines", slice.totalLines)
                            put("returned_lines", slice.returnedLines)
                            slice.nextOffset?.let { put("next_offset", it) }
                            slice.matchedLines?.let { put("matched_lines", it) }
                            if (output.stdoutStart > 0 || slice.stdoutTruncated ||
                                output.stderrStart > 0 || slice.stderrTruncated) {
                                put("next", "Call process_output with offset or tail for more; " +
                                    "earlier bytes were evicted from the live ring.")
                            }
                        }, "Read background process output")
                    }
                }
                "list_processes" -> {
                    json.decodeFromString<NoArgs>(call.arguments)
                    PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) {
                        execute(call) {
                        val identity = currentWorkspaceIdentity()
                        val active = managedProcesses?.activeForWorkspace(identity).orEmpty()
                        success(call, buildJsonObject {
                            put("processes", buildJsonArray {
                                active.forEach { process -> add(buildJsonObject {
                                    put("process_id", process.id)
                                    put("type", when (process.kind) {
                                        ManagedProcessKind.Preview -> "preview"
                                        ManagedProcessKind.Background -> "background"
                                        ManagedProcessKind.Command -> "command"
                                    })
                                    put("project", process.projectName.take(100))
                                    put("command", process.label)
                                    put("status", process.status.name.lowercase())
                                    process.url?.let { put("url", it) }
                                }) }
                            })
                        }, "Listed active project operations")
                        }
                    }
                }
                "stop_process" -> {
                    val args = json.decodeFromString<StopProcessArgs>(call.arguments)
                    require(PROCESS_ID.matches(args.processId))
                    val identity = currentWorkspaceIdentity()
                        ?: throw AgentWorkspaceFailure("process_unavailable")
                    val description = managedProcesses?.stopDescription(args.processId, identity)
                        ?: throw AgentWorkspaceFailure("process_unavailable")
                    PreparedAgentTool(call,
                        AgentApprovalRequest(call, "Stop project operation", description),
                        effect = AgentToolEffect.PersistentProcess,
                        basicAutonomyRisk = BasicAutonomyRisk.Routine,
                        modelRequestsApproval = args.askUser,
                    ) {
                        execute(call) {
                            val selected = currentWorkspaceIdentity()
                            requireCurrentAction()
                            if (selected == identity) markActionDispatched()
                            val stopped = selected == identity && managedProcesses?.stop(args.processId, identity) == true
                            if (!stopped) throw AgentWorkspaceFailure("process_unavailable")
                            success(call, buildJsonObject {
                                put("process_id", args.processId)
                                put("stopping", true)
                            }, "Stopped project operation")
                        }
                    }
                }
                "start_preview" -> {
                    val args = json.decodeFromString<PreviewArgs>(call.arguments)
                    val paths = try { PreviewPaths.parse(args.root, args.entry) }
                        catch (_: com.kaiser.rivet.workspace.WorkspaceFailure) { throw InvalidPath() }
                        catch (_: IllegalArgumentException) { throw InvalidPath() }
                    val root = paths.root.value
                    val entry = paths.entry.value
                    PreparedAgentTool(call,
                        AgentApprovalRequest(call, "Start local preview",
                            "$entry\nOnly this device can access it at 127.0.0.1."),
                        effect = AgentToolEffect.Preview,
                        basicAutonomyRisk = BasicAutonomyRisk.Routine,
                        modelRequestsApproval = args.askUser,
                    ) {
                        execute(call) {
                            val started = startPreview?.invoke(root, entry)
                                ?: throw AgentWorkspaceFailure("runtime_unavailable")
                            success(call, buildJsonObject {
                                put("process_id", started.processId)
                                put("url", started.url)
                                put("entry", started.entry)
                                put("reused", started.reused)
                                put("state", "running")
                            }, "Started preview  ${started.entry}")
                        }
                    }
                }
                "download_file" -> {
                    val args = json.decodeFromString<DownloadArgs>(call.arguments)
                    val target = path(args.path)
                    val overwriteHash = args.expectedSha256?.also(::hash)
                    val contentHash = args.contentSha256?.also {
                        if (!CONTENT_SHA.matches(it)) throw AgentWorkspaceFailure("invalid_checksum")
                    }
                    val external = externalTargets(call)
                    val client = downloader ?: throw AgentWorkspaceFailure("runtime_unavailable")
                    val host = client.hostForDisplay(args.url)
                    PreparedAgentTool(call,
                        AgentApprovalRequest(call, if (external) "Download file" else "Download project file",
                            "$target\nFrom $host over HTTPS" + if (external) NO_EXTERNAL_UNDO else ""),
                        resultContentLimitBytes = DOWNLOAD_RESULT_BYTES,
                        validateTarget = { !external || externalTargetsAreCurrent(call) },
                        effect = if (external) AgentToolEffect.WorkspaceMutation else AgentToolEffect.Download,
                        modelRequestsApproval = args.askUser,
                    ) {
                        execute(call) {
                            requireCurrentAction()
                            markActionDispatched()
                            client.download(args.url, contentHash).use { staged ->
                                val saved = FileInputStream(staged.file).use { input ->
                                    workspace.writeDownloaded(target, input, overwriteHash)
                                }
                                if (saved.sha256 != staged.sha256 || saved.size != staged.size) {
                                    throw AgentWorkspaceFailure("conflict")
                                }
                                success(call, buildJsonObject {
                                    put("path", saved.path)
                                    put("sha256", saved.sha256)
                                    put("size", saved.size)
                                    put("created", overwriteHash == null)
                                }, "Downloaded  ${saved.path}")
                            }
                        }
                    }
                }
                "phone_shot" -> preparePhoneShot?.invoke(call) ?: invalid(call, "unknown_tool")
                "termux_command" -> prepareTermuxCommand?.invoke(call) ?: invalid(call, "unknown_tool")
                "open_app", "open_url", "open_file", "share_out", "compose_intent" ->
                    preparePhoneIntent?.invoke(call) ?: invalid(call, "unknown_tool")
                else -> invalid(call, "unknown_tool")
            }
        } catch (_: SerializationException) {
            invalid(call, "invalid_arguments")
        } catch (_: IllegalArgumentException) {
            invalid(call, "invalid_arguments")
        } catch (_: InvalidPath) {
            invalid(call, "invalid_path")
        } catch (e: WorkspaceFailure) {
            invalid(call, e.reason.name.lowercase())
        } catch (e: AgentWorkspaceFailure) {
            invalid(call, e.code)
        } catch (e: DownloadFailure) {
            invalid(call, e.code)
        }
    }

    private fun readOnly(call: AgentToolCall, action: suspend () -> AgentToolResult) =
        PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) {
            execute(call) { action() }
        }

    private suspend fun mutation(
        call: AgentToolCall,
        title: String,
        detail: String,
        resultPathChars: Int,
        destructivePath: String? = null,
        modelRequestsApproval: Boolean = false,
        externalProtection: ExternalDeleteProtection? = null,
        action: suspend () -> AgentToolResult,
    ): PreparedAgentTool {
        val external = externalTargets(call)
        val protected = externalProtection is ExternalDeleteProtection.Available
        val note = when {
            !external -> ""
            protected -> "\nRivet keeps a copy in app storage so this delete can be undone."
            externalProtection is ExternalDeleteProtection.TooLarge -> {
                val bytes = "%,d".format(Locale.US, externalProtection.bytes)
                val limit = "%,d".format(Locale.US, externalProtection.limitBytes)
                "\nThis is outside the project and is too large to keep a copy of ($bytes bytes; the limit is $limit), so this delete cannot be undone."
            }
            externalProtection is ExternalDeleteProtection.Unreadable ->
                "\nThis is outside the project and Rivet could not read it to keep an Undo copy, so this delete cannot be undone."
            else -> NO_EXTERNAL_UNDO
        }
        return PreparedAgentTool(
            call, AgentApprovalRequest(call, title, detail + note,
                destructivePath, undoable = !external || protected),
            // Paths contain no controls: three UTF-8 bytes per UTF-16 unit covers
            // their JSON representation. Fixed fields, hashes and numbers fit in 512.
            resultContentLimitBytes = minOf(AgentLoop.MAX_TOOL_RESULT_BYTES, 512 + resultPathChars * 3),
            effect = if (external || destructivePath == null) AgentToolEffect.WorkspaceMutation
                else AgentToolEffect.DestructiveWorkspaceMutation,
            basicAutonomyRisk = if (destructivePath == null && !external) BasicAutonomyRisk.Routine
                else BasicAutonomyRisk.Elevated,
            modelRequestsApproval = modelRequestsApproval,
            validateTarget = { !external || externalTargetsAreCurrent(call) },
        ) { execute(call) { action() } }
    }

    private suspend fun externalTargetsAreCurrent(call: AgentToolCall): Boolean =
        try { externalTargets(call) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { false }

    private suspend fun externalTargets(call: AgentToolCall): Boolean {
        val router = workspace as? RoutedAgentWorkspace ?: return false
        val targets = FileScopeRegistry.mutationPaths(call).map { router.grantAlias(it.value) }
        val external = targets.filter(GrantPath::isExternal)
        if (external.isEmpty()) return false
        if (call.name == "move_path" && targets.map { GrantPath.parse(it).prefix }.distinct().size > 1) {
            throw AgentWorkspaceFailure("cross_folder_move")
        }
        external.forEach { router.checkWrite(it) }
        return true
    }

    suspend fun describeDestructive(request: AgentApprovalRequest): AgentApprovalRequest {
        val target = request.destructivePath ?: return request
        val entry = try { workspace.stat(target) } catch (e: CancellationException) { throw e
        } catch (_: AgentWorkspaceFailure) { null }
        val kind = when (entry?.directory) { true -> "folder"; false -> "file"; null -> "path" }
        val verb = when (request.call.name) {
            "delete_path" -> "Delete"
            "rename_path" -> "Rename"
            else -> "Move"
        }
        val size = entry?.takeIf { !it.directory }?.size?.let { "\n%,d bytes".format(java.util.Locale.US, it) } ?: ""
        val warning = if (request.call.name == "delete_path") {
            when {
                // A granted folder is not in the project tree, so its Undo comes
                // from the copy Rivet staged in app storage, not the checkpoint.
                GrantPath.isExternal(target) && request.undoable ->
                    "This is outside the project. Undo restores it from the copy Rivet kept in app storage."
                GrantPath.isExternal(target) ->
                    "This may be one of your existing files. Deletion is permanent."
                !request.undoable -> "This may be one of your existing files. Deletion is permanent."
                // Rivet never mirrors repository metadata into the project folder, so the
                // checkpoint holds no copy of it. Say that instead of promising an Undo
                // that cannot bring it back.
                isVcsPath(target) ->
                    "This may be one of your existing files. Rivet keeps no copy of repository metadata such as .git, so this cannot be undone."
                // Ignored build folders are left out of the snapshot to stay inside the
                // checkpoint limits, and a symlink is not regular content, so an Undo
                // cannot bring either back.
                else -> "This may be one of your existing files. Undo is available only for the most recent 3 turns, and does not cover ignored build folders or symlinks."
            }
        } else "This may be one of your existing files."
        return request.copy(title = "$verb ${if (entry == null) "unverified" else "existing"} $kind?",
            detail = "${request.detail}$size\n$warning", dangerous = true)
    }

    private suspend fun execute(call: AgentToolCall, action: suspend () -> AgentToolResult): AgentToolResult = try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (e: ActionNoLongerAuthorized) {
        throw e
    } catch (e: WorkspaceFailure) {
        failure(call, e.reason.name.lowercase())
    } catch (e: AgentWorkspaceFailure) {
        failure(call, e.code)
    } catch (e: ExternalDeleteFailure) {
        failure(call, e.code)
    } catch (e: ShizukuShellException) {
        failure(call, e.code)
    } catch (e: MirrorFailure) {
        failure(call, e.code, subject = e.path)
    } catch (e: DownloadFailure) {
        failure(call, e.code, e.statusCode)
    } catch (e: ProjectDeadlineExceeded) {
        failure(call, if (call.name == "termux_command") "termux_timeout" else "command_timeout")
    } catch (e: Exception) {
        runCatching { android.util.Log.w("RivetTools", "Tool failed", e) }
        failure(call, "workspace_error")
    }

    private suspend fun prepareShizukuFile(call: AgentToolCall): PreparedAgentTool {
        val args = json.decodeFromString<ShizukuFileArgs>(call.arguments)
        val action = args.action.lowercase(Locale.ROOT)
        require(action in SHIZUKU_FILE_ACTIONS)
        require(devicePathValue(args.path))
        require(args.to == null || devicePathValue(args.to))
        if (action in setOf("copy", "move")) require(args.to != null)
        require(args.offset >= 0)
        require(args.maxBytes in 1..262_144)
        if (action == "write") {
            require((args.content?.toByteArray(Charsets.UTF_8)?.size ?: 0) <= 262_144)
        }
        if (shizukuFile == null || shellUserReady?.invoke() != true) return invalid(call, "shizuku_not_connected")
        val reading = action in setOf("stat", "list", "read")
        val identity = shellIdentity?.invoke() ?: "adb_shell_uid_2000"
        val detail = buildString {
            append(action).append(' ').append(args.path)
            if (action in setOf("copy", "move") && args.to != null) append(" -> ").append(args.to)
            if (args.recursive) append("\nRecursive")
            append("\nShizuku: ").append(identity).append(" outside the project mirror. No Undo.")
        }
        val approval = AgentApprovalRequest(call, if (reading) "Read device files" else "Change device file",
            detail, dangerous = !reading)
        return PreparedAgentTool(
            call,
            approval,
            effect = AgentToolEffect.ForegroundCommand,
            basicAutonomyRisk = BasicAutonomyRisk.Elevated,
            validateTarget = { shellUserReady?.invoke() == true },
        ) {
            execute(call) {
                val runner = shizukuFile ?: throw AgentWorkspaceFailure("shizuku_not_connected")
                val raw = runner(ShizukuFileCommand(
                    action = action,
                    path = args.path,
                    target = args.to,
                    content = args.content?.toByteArray(Charsets.UTF_8),
                    offset = args.offset,
                    maxBytes = args.maxBytes,
                    recursive = args.recursive,
                    overwrite = args.overwrite,
                    append = args.append,
                ))
                val reply = runCatching { json.readTreeOrNull(raw) }.getOrNull()
                    ?: return@execute deviceFileFailure(call, "device_file_io_error",
                        "Shizuku returned an unreadable file reply.")
                if (!replyFlag(reply, "ok")) {
                    val failureCode = deviceFileErrorCode(replyText(reply, "error"))
                    return@execute deviceFileFailure(call, failureCode,
                        replyText(reply, "detail").ifBlank { "The device file operation failed." })
                }
                if (action == "read") {
                    val bytes = runCatching {
                        java.util.Base64.getDecoder().decode(replyText(reply, "data"))
                    }.getOrNull() ?: return@execute deviceFileFailure(call, "device_file_io_error",
                        "Shizuku returned invalid file bytes.")
                    val text = String(bytes, Charsets.UTF_8)
                    val textLike = bytes.none { it == 0.toByte() } && '\uFFFD' !in text
                    val offset = replyNumber(reply, "offset")
                    val read = replyNumber(reply, "bytes_read")
                    val total = replyNumber(reply, "total_size")
                    val truncated = replyFlag(reply, "truncated")
                    return@execute success(call, buildJsonObject {
                        put("path", replyText(reply, "path"))
                        put("size", total)
                        put("offset", offset)
                        put("bytes_read", read)
                        put("total_size", total)
                        put("truncated", truncated)
                        put("shizuku_identity", identity)
                        if (textLike) put("text", text) else put("base64", replyText(reply, "data"))
                        if (truncated) put("next", "Read more with offset ${offset + read}.")
                    }, "Read device file")
                }
                val body = buildJsonObject {
                    reply.forEach { (key, value) -> if (key != "ok") put(key, value) }
                    put("shizuku_identity", identity)
                }
                success(call, body, when (action) {
                    "list" -> "Listed device folder"
                    "stat" -> "Read device file info"
                    "write" -> "Wrote device file"
                    "mkdir" -> "Created device folder"
                    "copy" -> "Copied device files"
                    "move" -> "Moved device file"
                    "delete" -> "Deleted device file"
                    else -> "Changed device file"
                })
            }
        }
    }

    private fun devicePathValue(raw: String): Boolean =
        raw.isNotBlank() && raw.length <= 4096 && raw.startsWith("/") &&
            '\u0000' !in raw && raw.split('/').none { it == ".." }

    private fun deviceFileErrorCode(raw: String): String = when (raw) {
        "not_found", "permission_denied", "invalid_path", "protected_path", "exists",
        "is_directory", "not_directory", "io_error", "too_large", "invalid_arguments" ->
            "device_file_$raw"
        else -> "device_file_io_error"
    }

    private fun deviceFileFailure(call: AgentToolCall, code: String, detail: String) = AgentToolResult(
        call.id, call.name, buildJsonObject {
            put("error", code)
            put("detail", detail)
            AgentToolError.action(code)?.let { put("required_action", it) }
        }.toString(), true, "Failed  ${call.name}",
    )

    private fun replyText(reply: JsonObject, key: String): String =
        (reply[key] as? JsonPrimitive)?.content.orEmpty()

    private fun replyFlag(reply: JsonObject, key: String): Boolean =
        (reply[key] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false

    private fun replyNumber(reply: JsonObject, key: String): Long =
        (reply[key] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L

    private fun Json.readTreeOrNull(raw: String): JsonObject =
        parseToJsonElement(raw).jsonObject

    private fun invalid(call: AgentToolCall, code: String) =
        PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) { failure(call, code) }

    private fun failure(call: AgentToolCall, code: String, statusCode: Int? = null,
                        subject: String? = null) = AgentToolResult(
        call.id, call.name, if (code == "output_limit") AgentLoop.OUTPUT_LIMIT_CONTENT
        else AgentToolError.content(code, statusCode, subject), true, "Failed  ${call.name}",
    )

    private fun success(call: AgentToolCall, value: JsonObject, summary: String) =
        AgentToolResult(call.id, call.name, value.toString(), summary = summary)

    private fun kotlinx.serialization.json.JsonObjectBuilder.warnLargeEdit(size: Long?) {
        if (size != null && size > com.kaiser.rivet.workspace.WorkspaceText.LARGE_FILE_BYTES) {
            put("warning", "Large text file saved. Read it in pages to keep the reply small.")
        }
    }

    private fun snapshot(call: AgentToolCall, file: AgentFileSnapshot, summary: String) = success(call, buildJsonObject {
        put("path", file.path); put("sha256", file.sha256); put("size", file.size)
        warnLargeEdit(file.size)
    }, summary)

    private fun commandPage(
        call: AgentToolCall,
        outputId: String,
        sourceStdoutTruncated: Boolean,
        sourceStderrTruncated: Boolean,
        slice: CommandOutputSlicer.Slice,
    ) = success(call, buildJsonObject {
        put("stdout", slice.stdout)
        put("stderr", slice.stderr)
        put("stdout_truncated", sourceStdoutTruncated || slice.stdoutTruncated)
        put("stderr_truncated", sourceStderrTruncated || slice.stderrTruncated)
        put("stderr_present", slice.stderrPresent)
        put("total_lines", slice.totalLines)
        put("returned_lines", slice.returnedLines)
        slice.nextOffset?.let { put("next_offset", it) }
        slice.matchedLines?.let { put("matched_lines", it) }
        put("output_id", outputId)
        if (sourceStdoutTruncated || sourceStderrTruncated) {
            put("paging", "Use output_id with byte_offset and output_stream for the full streams.")
        }
        put("sync", "not_started")
    }, "Paged cached command output")

    private fun commandResult(
        call: AgentToolCall,
        result: RuntimeCommandResult,
        args: CommandArgs,
    ): AgentToolResult {
        val slice = CommandOutputSlicer.slice(
            result.stdout, result.stderr,
            offset = args.offset, tail = args.tail, grep = args.grep, maxLines = args.maxLines,
        )
        var stdout = slice.stdout
        var stderr = slice.stderr
        var stdoutCut = result.stdoutTruncated || slice.stdoutTruncated
        var stderrCut = result.stderrTruncated || slice.stderrTruncated
        val observation = RuntimeDiagnostics.command(result)
        val syncDeferred = result.error == "sync_timeout" || result.sync == "deferred"
        val failure = if (syncDeferred && (result.exitCode == null || result.exitCode == 0) && !result.timedOut) {
            null
        } else if (syncDeferred && result.exitCode != null && result.exitCode != 0) {
            "command_failed"
        } else {
            result.error ?: when {
                result.sync == "failed" -> "sync_failed"
                result.sync == "conflict" -> "sync_conflict"
                result.exitCode != null && result.exitCode != 0 -> "command_failed"
                else -> null
            }
        }
        fun value() = buildJsonObject {
            observation?.let { put("runtime_observation", it) }
            if (observation == RuntimeDiagnostics.BATTERY) {
                put("requested_timeout_ms", args.timeoutMs)
                put("effective_timeout_ms", builtinCommandTimeout(args.timeoutMs.toLong()))
            }
            failure?.let {
                put("error", it)
                AgentToolError.action(it)?.let { action -> put("required_action", action) }
            }
            result.exitCode?.let { put("exit_code", it) }
            put("stdout", stdout)
            put("stderr", stderr)
            put("stdout_truncated", stdoutCut)
            put("stderr_truncated", stderrCut)
            put("stderr_present", result.stderrPresent || slice.stderrPresent)
            put("total_lines", slice.totalLines)
            put("returned_lines", slice.returnedLines)
            slice.nextOffset?.let { put("next_offset", it) }
            slice.matchedLines?.let { put("matched_lines", it) }
            result.outputId?.let { put("output_id", it) }
            result.outputWarning?.let { put("output_warning", it) }
            result.undoWarning?.let { put("undo_warning", it) }
            result.processId?.let {
                put("process_id", it)
                put("status", "running_in_background")
            }
            result.toolchainWarning?.let { put("toolchain_warning", it) }
            if (args.shellUser) {
                val identity = shellIdentity?.invoke() ?: "adb_shell_uid_2000"
                put("shell_user", identity)
                put("shell_user_note", "Ran through Shizuku as $identity outside the project mirror and Undo. Approvals still apply.")
            }
            put("timed_out", result.timedOut)
            if (result.tooManyChildren) put("too_many_child_processes", true)
            if (result.memoryLimit) put("memory_limit", true)
            put("cwd", result.cwd)
            put("sync", result.sync)
            if (syncDeferred) {
                put("sync_warning", AgentToolError.action("sync_timeout")
                    ?: "Project sync timed out and is deferred to complete safely in the background.")
            }
            result.vcsNote?.let { put("worktree_vcs", it) }
            result.syncPath?.let { put("sync_path", it) }
            if (result.syncSkipped.isNotEmpty()) put("sync_skipped", buildJsonArray {
                result.syncSkipped.take(20).forEach { add(JsonPrimitive(it)) }
            })
            if (result.syncConflicts.isNotEmpty()) put("sync_conflict_paths", buildJsonArray {
                result.syncConflicts.take(20).forEach { add(JsonPrimitive(it)) }
            })
        }
        var encoded = value()
        while (encoded.toString().toByteArray(Charsets.UTF_8).size > AgentLoop.MAX_TOOL_RESULT_BYTES) {
            if (stdout.length >= stderr.length && stdout.isNotEmpty()) {
                stdout = shorten(stdout)
                stdoutCut = true
            } else if (stderr.isNotEmpty()) {
                stderr = shorten(stderr)
                stderrCut = true
            } else throw AgentWorkspaceFailure("output_limit")
            encoded = value()
        }
        val summary = when {
            syncDeferred && (result.exitCode == null || result.exitCode == 0) && !result.timedOut ->
                "Command exited  ${result.exitCode ?: 0} · project sync deferred"
            result.sync == "failed" || result.sync == "conflict" -> "Project sync failed"
            observation == RuntimeDiagnostics.BATTERY -> "Command not started: low battery"
            observation == RuntimeDiagnostics.SSL_LOADER -> "Command failed: stderr reports Python _ssl load failure"
            result.error != null -> "Failed  run_command"
            result.processId != null -> "Command running in background"
            result.timedOut -> "Command timed out"
            result.sync == "pending" -> "Command exited  ${result.exitCode} · project sync pending"
            else -> "Command exited  ${result.exitCode}"
        }
        return AgentToolResult(call.id, call.name, encoded.toString(), failure != null || result.timedOut, summary)
    }

    private fun boundedGitStatus(status: RepositoryStatus): JsonObject {
        val fields = listOf(
            "staged" to status.staged,
            "modified" to status.modified,
            "deleted" to status.deleted,
            "untracked" to status.untracked,
            "conflicts" to status.conflicts,
        )
        var maxPaths = 100
        while (true) {
            var remaining = maxPaths
            var shown = 0
            val value = buildJsonObject {
                put("repository", status.present)
                status.branch?.let { put("branch", it) }
                status.head?.let { put("head", it) }
                fields.forEach { (name, paths) ->
                    val selected = paths.take(remaining)
                    remaining -= selected.size
                    shown += selected.size
                    put(name, JsonArray(selected.map(::JsonPrimitive)))
                }
                put("limited", fields.sumOf { it.second.size } > shown)
            }
            if (value.toString().toByteArray(Charsets.UTF_8).size <= AgentLoop.MAX_TOOL_RESULT_BYTES || maxPaths == 0) {
                return value
            }
            maxPaths /= 2
        }
    }

    private fun gitDiffValue(diff: RepositoryDiff, text: String, extraLimit: Boolean = false,
                             totalLines: Int? = null) = buildJsonObject {
        put("repository", diff.present)
        val lines = text.lineSequence().count()
        val limited = diff.limited || extraLimit
        val shown = when {
            extraLimit -> text + "\n… [diff truncated: showing lines 1-$lines of ${totalLines ?: lines}; " +
                "call git_diff with a narrower path or read_file for the rest] …"
            diff.limited -> text + "\n… [diff limited by Rivet; call git_diff with a narrower path " +
                "or read_file for the rest] …"
            else -> text
        }
        put("diff", shown)
        put("files", diff.files)
        put("limited", limited)
        if (extraLimit) {
            put("shown_lines", lines)
            put("total_lines", totalLines ?: lines)
        }
    }

    private fun shorten(value: String): String {
        if (value.length <= 64) return value.take(value.length / 2).dropLastWhile { it.isHighSurrogate() }
        val half = value.length / 4
        return value.take(half).dropLastWhile { it.isHighSurrogate() } +
            "\n… [output truncated] …\n" + value.takeLast(half).dropWhile { it.isLowSurrogate() }
    }

    private fun entryValue(entry: AgentWorkspaceEntry, requestedPath: String? = null) = buildJsonObject {
        put("path", entry.path)
        if (requestedPath != null && entry.path != requestedPath) put("requested_path", requestedPath)
        put("type", if (entry.directory) "directory" else "file")
        if (!entry.directory) entry.size?.let { put("size", it) }
    }

    private fun path(raw: String, root: Boolean = false): String {
        var value = (workspace as? RoutedAgentWorkspace)?.grantAlias(raw) ?: raw
        if (root && (value == "." || value == "./")) value = ""
        if (value.isEmpty()) {
            if (root) return value
            throw InvalidPath()
        }
        if (worker && GrantPath.isExternal(value)) throw AgentWorkspaceFailure("outside_file_scope")
        if (value.length > 4096) throw InvalidPath()
        val segments = value.split('/')
        if (segments.size > 64 || segments.any { it.isBlank() || it == "." || it == ".." || it.endsWith('.') || it.length > 255 ||
                it.any { char -> char == '\\' || char.isISOControl() } }) throw InvalidPath()
        return value
    }

    private fun name(value: String) {
        if (value.isBlank() || value.endsWith('.') || value.length > 255 ||
            value.any { it == '/' || it == '\\' || it.isISOControl() }) throw InvalidPath()
    }

    private fun hash(value: String) = require(HASH.matches(value))

    private fun readRegionValue(path: String, region: AgentFileRegion) = buildJsonObject {
        put("path", path)
        put("text", region.text)
        put("sha256", region.sha256)
        put("size", region.size)
        put("offset", region.start)
        put("bytes", region.end - region.start)
        put("eof", region.end == region.size)
        if (region.end < region.size) put("next_offset", region.end)
    }

    private fun boundedSearchValue(report: AgentSearchReport): JsonObject {
        val contextBudget = 240
        val contextMarker = "… [context clipped]"
        val hits = report.hits.map { hit -> buildJsonObject {
            put("path", hit.path)
            hit.line?.let { put("line", it) }
            val context = if (hit.context.length <= contextBudget) hit.context else
                hit.context.take(contextBudget - contextMarker.length).dropLastWhile { it.isHighSurrogate() } + contextMarker
            put("context", context)
        } }
        val total = hits.size
        for (count in total downTo 0) {
            val value = buildJsonObject {
                put("hits", JsonArray(hits.take(count)))
                put("total_hits", total)
                put("shown_hits", count)
                put("limited", report.limited || count < total)
                put("files_scanned", report.filesScanned)
                put("entries_visited", report.entriesVisited)
                put("bytes_scanned", report.bytesScanned)
                put("skipped", report.skipped)
                if (count < total) put("omitted_hits", total - count)
                if (report.limited || count < total) {
                    put("next", "Results are capped. Narrow the path or query to see the rest.")
                }
            }
            if (value.toString().toByteArray(Charsets.UTF_8).size <= AgentLoop.MAX_TOOL_RESULT_BYTES) return value
        }
        throw AgentWorkspaceFailure("output_limit")
    }

    private class InvalidPath : Exception()

    @Serializable private data class ListArgs(val path: String = "", val offset: Int = 0)
    @Serializable private data class PathArgs(val path: String, @kotlinx.serialization.SerialName("ask_user") val askUser: Boolean = false)
    @Serializable private data class CreateArgs(
        val path: String,
        val content: String? = null,
        @kotlinx.serialization.SerialName("ask_user") val askUser: Boolean = false,
    )
    @Serializable private data class SearchArgs(val query: String, val path: String = "")
    @Serializable private data class SkillArgs(val name: String)
    @Serializable private data class WriteArgs(
        val path: String,
        val content: String,
        @kotlinx.serialization.SerialName("expected_sha256") val expectedSha256: String,
        @kotlinx.serialization.SerialName("ask_user") val askUser: Boolean = false,
    )
    @Serializable private data class PatchEdit(
        @kotlinx.serialization.SerialName("old_text") val oldText: String,
        @kotlinx.serialization.SerialName("new_text") val newText: String,
    )
    @Serializable private data class PatchArgs(
        val path: String,
        @kotlinx.serialization.SerialName("expected_sha256") val expectedSha256: String,
        val edits: List<PatchEdit>,
        @kotlinx.serialization.SerialName("ask_user") val askUser: Boolean = false,
    )
    @Serializable private data class RenameArgs(
        val path: String,
        @kotlinx.serialization.SerialName("new_name") val newName: String,
        @kotlinx.serialization.SerialName("ask_user") val askUser: Boolean = false,
    )
    @Serializable private data class MoveArgs(val path: String, val destination: String,
        @kotlinx.serialization.SerialName("ask_user") val askUser: Boolean = false)
    @Serializable private data class GitStatusArgs(val path: String = "")
    @Serializable private class NoArgs
    @Serializable private data class StopProcessArgs(
        @kotlinx.serialization.SerialName("process_id") val processId: String,
        @kotlinx.serialization.SerialName("ask_user") val askUser: Boolean = false,
    )
    @Serializable private data class PreviewArgs(
        val entry: String,
        val root: String = "",
        @kotlinx.serialization.SerialName("ask_user") val askUser: Boolean = false,
    )
    @Serializable private data class SpawnProcessArgs(
        val command: String,
        val cwd: String = "",
        @kotlinx.serialization.SerialName("ttl_ms") val legacyTtlMs: Int? = null,
        @kotlinx.serialization.SerialName("ready_wait_ms") val readyWaitMs: Int = 1_000,
        @kotlinx.serialization.SerialName("ready_pattern") val readyPattern: String? = null,
        @kotlinx.serialization.SerialName("shell_user") val shellUser: Boolean = false,
        @kotlinx.serialization.SerialName("ask_user") val askUser: Boolean = false,
    )
    @Serializable private data class ShizukuFileArgs(
        val action: String,
        val path: String,
        val to: String? = null,
        val content: String? = null,
        val offset: Long = 0,
        @kotlinx.serialization.SerialName("max_bytes") val maxBytes: Int = 16 * 1024,
        val append: Boolean = false,
        val recursive: Boolean = false,
        val overwrite: Boolean = false,
    )
    @Serializable private data class ReadToolOutputArgs(
        @kotlinx.serialization.SerialName("output_id") val outputId: String,
        val offset: Int = 0,
        val limit: Int = 8_000,
    )
    @Serializable private data class ProcessOutputArgs(
        @kotlinx.serialization.SerialName("process_id") val processId: String,
        val offset: Int? = null,
        val tail: Int? = null,
        val grep: String? = null,
        @kotlinx.serialization.SerialName("max_lines") val maxLines: Int? = null,
    )
    @Serializable private data class DownloadArgs(
        val url: String,
        val path: String,
        @kotlinx.serialization.SerialName("expected_sha256") val expectedSha256: String? = null,
        @kotlinx.serialization.SerialName("content_sha256") val contentSha256: String? = null,
        @kotlinx.serialization.SerialName("ask_user") val askUser: Boolean = false,
    )
    @Serializable private data class GitDiffArgs(val path: String = "")
    @Serializable private data class CommandArgs(
        val command: String = "",
        val cwd: String? = null,
        @kotlinx.serialization.SerialName("shell_user") val shellUser: Boolean = false,
        @kotlinx.serialization.SerialName("timeout_ms") val timeoutMs: Int = FOREGROUND_COMMAND_TIMEOUT_MS,
        @kotlinx.serialization.SerialName("ask_user") val askUser: Boolean = false,
        @kotlinx.serialization.SerialName("output_id") val outputId: String? = null,
        val offset: Int? = null,
        val tail: Int? = null,
        val grep: String? = null,
        @kotlinx.serialization.SerialName("max_lines") val maxLines: Int? = null,
        @kotlinx.serialization.SerialName("byte_offset") val byteOffset: Long? = null,
        @kotlinx.serialization.SerialName("output_stream") val outputStream: String? = null,
    )


    companion object {
        private val json = Json { ignoreUnknownKeys = false; isLenient = false }
        private val HASH = Regex("[0-9a-f]{64}")
        private val CONTENT_SHA = Regex("[0-9a-fA-F]{64}")
        private val PROCESS_ID = Regex("[0-9a-fA-F-]{36}")
        private val SHIZUKU_FILE_ACTIONS = setOf("stat", "list", "read", "write", "mkdir", "copy", "move", "delete")
        private const val MAX_ARGUMENT_BYTES = 1_200_000
        private const val MAX_LIST_ENTRIES = 50
        private const val MAX_READ_CHUNK_BYTES = 8 * 1024
        // One confirmed path (up to WorkspacePath's 4096 UTF-16 units), hash, size, and JSON framing.
        private const val DOWNLOAD_RESULT_BYTES = 16 * 1024

        private fun schema(required: List<String>, vararg fields: Pair<String, JsonObject>) = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { fields.forEach { (name, value) -> put(name, value) } })
            // JSON Schema's absent required is the same empty set without paying for it on every turn.
            if (required.isNotEmpty()) put("required", JsonArray(required.map(::JsonPrimitive)))
            put("additionalProperties", false)
        }
        private const val NO_EXTERNAL_UNDO = "\nFiles outside the project have no checkpoint or Undo."
        private val string = buildJsonObject { put("type", "string") }
        private val nonNegativeInteger = buildJsonObject { put("type", "integer"); put("minimum", 0) }
        private val byteOffset = buildJsonObject {
            put("type", "integer"); put("minimum", 0); put("description", "UTF-8 byte offset.")
        }
        private val lineOffset = buildJsonObject {
            put("type", "integer"); put("minimum", 0); put("description", "Line offset.")
        }
        private val lineTail = buildJsonObject {
            put("type", "integer"); put("minimum", 1); put("maximum", 500); put("description", "Last N lines.")
        }
        private val lineLimit = buildJsonObject {
            put("type", "integer"); put("minimum", 1); put("maximum", 500); put("description", "Maximum lines.")
        }
        private val lineGrep = buildJsonObject { put("type", "string"); put("description", "Literal line filter.") }
        private val storedOutput = buildJsonObject {
            put("type", "string"); put("description", "Stored output_id to page instead of running a command.")
        }
        private val outputStream = buildJsonObject {
            put("type", "string")
            put("enum", JsonArray(listOf("stdout", "stderr").map(::JsonPrimitive)))
            put("description", "Stream for byte_offset.")
        }
        private val boolean = buildJsonObject {
            put("type", "boolean")
            put("description", "Ask for confirmation in Basic YOLO.")
        }
        private val shellUser = buildJsonObject {
            put("type", "boolean")
            put("description", "Run through Shizuku as its connected identity (ADB shell UID 2000 or root UID 0). Full device access; commands still need approval.")
        }
        private val trueFalse = buildJsonObject { put("type", "boolean") }
        private val askUser = "ask_user" to boolean
        private val processId = "process_id" to string
        private val entry = "entry" to string
        private val root = "root" to string
        private val url = "url" to string
        private val expectedSha = "expected_sha256" to string
        private val contentSha = "content_sha256" to string
        private val path = "path" to string

        internal val phoneOnlyNames = PhoneIntents.names + setOf("termux_command", "phone_shot", "shizuku_file")

        val definitions = listOf(
            AgentToolDefinition("git_status", "Inspect Git status and conflicts. External folders return repository=false.", schema(emptyList(), path)),
            AgentToolDefinition("git_diff", "Read staged and unstaged Git diffs for tracked files; empty path covers the repo.", schema(emptyList(), path)),
            AgentToolDefinition("list_directory", "List a workspace directory. Empty path means workspace root. Request next_offset to continue.",
                schema(emptyList(), path, "offset" to buildJsonObject { put("type", "integer"); put("minimum", 0) })),
            AgentToolDefinition(
                "read_file",
                "Read a UTF-8 page. Continue at next_offset (bytes). The hash covers the whole file.",
                schema(listOf("path"), path, "offset" to byteOffset),
                guidance = "Read a file before overwriting or patching it, unless you just created or edited it in this session.",
            ),
            AgentToolDefinition("present",
                "Show 1–4 requested deliverables using project-relative paths and short descriptions.",
                schema(listOf("files"), "files" to buildJsonObject {
                    put("type", "array")
                    put("minItems", 1)
                    put("maxItems", 4)
                    put("items", schema(listOf("path", "description"), path, "description" to string))
                }),
                guidance = PRESENT_DELIVERABLES_RULE),
            AgentToolDefinition("read_image", "View an existing image at a project-relative path.",
                schema(listOf("path"), path),
                guidance = "Use present or read_image before showing a project image; describe only the image input."),
            AgentToolDefinition("read_video", "Watch a project video by sampling frames in timeline order.",
                schema(listOf("path"), path)),
            AgentToolDefinition(
                "search_files",
                "Search literally and case-sensitively. A limited result may omit matches; check limited, files_scanned, entries_visited, bytes_scanned, and skipped.",
                schema(listOf("query"), path, "query" to string),
            ),
            AgentToolDefinition("skill", "Load an installed skill before using it. Read resources relative to its returned base.",
                schema(listOf("name"), "name" to string)),
            AgentToolDefinition("write_file", "Replace a text file if its SHA-256 matches.",
                schema(listOf("path", "content", "expected_sha256"), path, "content" to string, "expected_sha256" to string, askUser)),
            AgentToolDefinition("apply_patch", "Apply ordered, exact unique text replacements sequentially; each later edit sees earlier edits, and all edits validate before the final write if the file hash matches.",
                schema(listOf("path", "expected_sha256", "edits"), path, "expected_sha256" to string,
                    "edits" to buildJsonObject { put("type", "array"); put("items", schema(listOf("old_text", "new_text"), "old_text" to string, "new_text" to string)) }, askUser)),
            AgentToolDefinition("create_file", "Create a file and optional content. Use the returned path and hash for later edits.", schema(listOf("path"), path, "content" to string, askUser)),
            AgentToolDefinition("create_directory", "Create a directory.", schema(listOf("path"), path, askUser)),
            AgentToolDefinition("rename_path", "Rename a file or directory. Use the returned path afterward.", schema(listOf("path", "new_name"), path, "new_name" to string, askUser)),
            AgentToolDefinition("move_path", "Move into an existing directory; empty destination means root.", schema(listOf("path", "destination"), path, "destination" to string, askUser)),
            AgentToolDefinition("delete_path", "Delete a non-root path. Inspect it first. Check undo_available in the result.", schema(listOf("path"), path, askUser)),
            AgentToolDefinition("run_command", "Run a foreground command (2 min default, 30 max) or page output_id. Use spawn_process for background work; termux_command only when the user asks for Termux. offset/tail/grep/max_lines select lines. shell_user=true runs through Shizuku as its shell or root identity.",
                schema(emptyList(), "command" to string, "output_id" to storedOutput, "cwd" to string,
                    "shell_user" to shellUser,
                    "timeout_ms" to buildJsonObject { put("type", "integer"); put("minimum", 1000); put("maximum", BUILTIN_COMMAND_MAX_MS) },
                    "offset" to lineOffset,
                    "byte_offset" to buildJsonObject {
                        put("type", "integer"); put("minimum", 0)
                        put("description", "Byte offset into output_id; requires output_id.")
                    },
                    "output_stream" to outputStream,
                    "tail" to lineTail,
                    "grep" to lineGrep,
                    "max_lines" to lineLimit,
                    askUser),
                guidance = ToolGuidance.EXIT_CODE),
            AgentToolDefinition("spawn_process", "Start a stoppable background command. Use ready_pattern and ready_wait_ms to wait for readiness. Use run_command for short foreground commands. shell_user=true runs through Shizuku as its shell or root identity.",
                schema(listOf("command"), "command" to string, "cwd" to string,
                    "ready_wait_ms" to buildJsonObject { put("type", "integer"); put("minimum", 0); put("maximum", 10000) },
                    "ready_pattern" to string, "shell_user" to shellUser, askUser),
                guidance = ToolGuidance.BACKGROUND),
            AgentToolDefinition("read_tool_output", "Read the full stored output named by an output_id from a trimmed tool result. Page with offset and limit.",
                schema(listOf("output_id"), "output_id" to string,
                    "offset" to nonNegativeInteger,
                    "limit" to buildJsonObject { put("type", "integer"); put("minimum", 1); put("maximum", MAX_FETCH_CHARS) })),
            AgentToolDefinition("process_output", "Read background stdout/stderr. offset/tail/grep/max_lines select lines.",
                schema(listOf("process_id"), processId,
                    "offset" to lineOffset,
                    "tail" to lineTail,
                    "grep" to lineGrep,
                    "max_lines" to lineLimit)),
            AgentToolDefinition("list_processes", "List active Rivet operations and their process IDs.", schema(emptyList())),
            AgentToolDefinition("stop_process", "Stop a Rivet operation by process_id.", schema(listOf("process_id"), processId, askUser)),
            AgentToolDefinition("start_preview", "Serve static files on this device at 127.0.0.1. root is project-relative and entry is relative to root. Use the returned URL.", schema(listOf("entry"), entry, root, askUser)),
            AgentToolDefinition("download_file", "Save a bounded HTTPS download. Replacing a file requires expected_sha256. content_sha256 verifies the download. Never executes the file.", schema(listOf("url", "path"), url, path, expectedSha, contentSha, askUser)),
            AgentToolDefinition("shizuku_file",
                "Inspect or change files on the device by absolute path through Shizuku. Requires Shizuku connected. Writes, copies, moves and deletes ask for approval and have no Undo.",
                schema(listOf("action", "path"),
                    "action" to buildJsonObject {
                        put("type", "string")
                        put("enum", JsonArray(listOf("stat", "list", "read", "write", "mkdir", "copy", "move", "delete").map(::JsonPrimitive)))
                    },
                    path, "to" to string,
                    "content" to buildJsonObject { put("type", "string"); put("description", "UTF-8 content for write.") },
                    "offset" to nonNegativeInteger,
                    "max_bytes" to buildJsonObject { put("type", "integer"); put("minimum", 1); put("maximum", 262144) },
                    "append" to trueFalse, "recursive" to trueFalse, "overwrite" to trueFalse)),
        ) + PhoneIntents.definitions + TermuxBridge.definition + PhoneCaptureTool.definition
    }
}
