package com.kaiser.rivet.agent

import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.WorkspaceEntry
import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspacePath
import java.io.File
import java.util.TreeSet
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

@kotlinx.serialization.Serializable
data class ProjectInstructionFile(val path: String, val content: String, val order: Int)
data class ProjectInstructionSet(val text: String, val files: List<String>, val limited: Boolean,
                                 val entries: List<ProjectInstructionFile> = emptyList(),
                                 val notices: List<String> = emptyList())

/** Loads the user-global file, then the directory chains the agent has touched. */
class ProjectInstructions(
    private val workspace: SafWorkspace,
    private val globalFile: File? = null,
) {
    suspend fun load(
        targets: Map<WorkspacePath, Boolean>,
        omittedObservedPaths: Boolean = false,
    ): ProjectInstructionSet {
        val directories = TreeSet<WorkspacePath>(compareBy<WorkspacePath> { it.segments.size }.thenBy { it.value })
        directories += WorkspacePath.ROOT
        var limited = omittedObservedPaths
        var limitedDepth = false
        targets.forEach { (target, directory) ->
            val segments = (if (directory) target else target.parent()).segments
            if (segments.size > MAX_DEPTH) limitedDepth = true
            var current = WorkspacePath.ROOT
            segments.take(MAX_DEPTH).forEach { segment ->
                current = current.child(segment)
                directories += current
            }
        }
        val sections = mutableListOf<String>()
        val files = mutableListOf<String>()
        val entries = mutableListOf<ProjectInstructionFile>()
        val notices = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        var bytes = 0
        fun add(path: String, raw: String, order: Int) {
            val content = raw.trim()
            if (content.isEmpty() || !seen.add(content)) return
            val size = content.toByteArray(Charsets.UTF_8).size
            if (files.size >= MAX_FILES || bytes + size > TOTAL_BYTES) {
                limited = true
                notices += "[$path: skipped; project instruction limit reached]"
                sections += notices.last()
                return
            }
            files += path
            entries += ProjectInstructionFile(path, content, order)
            bytes += size
            sections += "$path:\n$content"
        }
        if (omittedObservedPaths) notices += "[Project instructions omitted for older tool paths.]"
        if (limitedDepth) notices += "[Project instructions omitted below directory depth $MAX_DEPTH.]"
        if (directories.size > MAX_DIRECTORIES) {
            notices += "[Project instructions omitted for ${directories.size - MAX_DIRECTORIES} directories.]"
        }
        if (notices.isNotEmpty()) {
            limited = true
            sections += notices
        }
        globalFile?.let { file ->
            val path = GLOBAL_PATH
            when {
                !file.isFile -> Unit
                file.length() > PER_FILE_BYTES -> {
                    limited = true
                    notices += "[$path: skipped; exceeds $PER_FILE_BYTES bytes]"
                    sections += notices.last()
                }
                else -> try {
                    add(path, file.readText(), 0)
                } catch (_: Exception) {
                    limited = true
                    notices += "[$path: unreadable]"
                    sections += notices.last()
                }
            }
        }
        val targeted = directories.take(MAX_DIRECTORIES)
        val childSegments = HashMap<WorkspacePath, MutableSet<String>>()
        for (directory in targeted) {
            if (!directory.isRoot) {
                childSegments.getOrPut(directory.parent()) { mutableSetOf() } += directory.name
            }
        }
        val resolvedDirs = HashMap<WorkspacePath, Pair<WorkspaceEntry, Set<String>>>()
        val unreadableDirs = HashSet<WorkspacePath>()
        try {
            val root = workspace.stat(WorkspacePath.ROOT)
            if (root.directory) resolvedDirs[WorkspacePath.ROOT] = root to setOf(root.documentId)
        } catch (error: WorkspaceFailure) {
            if (error.reason != WorkspaceFailure.Reason.MISSING &&
                error.reason != WorkspaceFailure.Reason.NOT_DIRECTORY) {
                unreadableDirs += WorkspacePath.ROOT
            }
        }
        for (directory in targeted) {
            if (directory in unreadableDirs) {
                val label = directory.value.ifEmpty { CANDIDATES.first() }
                notices += "[$label: unreadable]"
                sections += notices.last()
                continue
            }
            val (entry, ancestors) = resolvedDirs[directory] ?: continue
            val neededSegments = childSegments[directory].orEmpty()
            val wantedNames = HashSet<String>(CANDIDATES.size + neededSegments.size).apply {
                addAll(CANDIDATES)
                addAll(neededSegments)
            }
            val matches = try {
                workspace.matchingChildren(entry, wantedNames)
            } catch (error: WorkspaceFailure) {
                if (error.reason != WorkspaceFailure.Reason.MISSING &&
                    error.reason != WorkspaceFailure.Reason.NOT_DIRECTORY) {
                    val label = directory.value.ifEmpty { CANDIDATES.first() }
                    notices += "[$label: unreadable]"
                    sections += notices.last()
                }
                continue
            }
            val byName = matches.groupBy { it.path.name }
            for (segment in neededSegments) {
                val childPath = directory.child(segment)
                val found = byName[segment].orEmpty()
                when {
                    found.isEmpty() -> Unit
                    found.size > 1 -> unreadableDirs += childPath
                    else -> {
                        val child = found.single()
                        if (child.directory) {
                            if (child.documentId in ancestors) unreadableDirs += childPath
                            else resolvedDirs[childPath] = child to (ancestors + child.documentId)
                        }
                    }
                }
            }
            CANDIDATES.forEachIndexed { index, name ->
                val found = byName[name].orEmpty()
                if (found.isEmpty()) return@forEachIndexed
                val file = directory.child(name)
                if (found.size > 1) {
                    notices += "[${file.value}: unreadable]"
                    sections += notices.last()
                    return@forEachIndexed
                }
                val candidate = found.single()
                if (candidate.documentId in ancestors) {
                    notices += "[${file.value}: unreadable]"
                    sections += notices.last()
                    return@forEachIndexed
                }
                try {
                    val content = workspace.readProjectInstruction(candidate, PER_FILE_BYTES)
                    add(file.value, content, directory.segments.size * CANDIDATES.size + index + 1)
                } catch (error: WorkspaceFailure) {
                    when (error.reason) {
                        WorkspaceFailure.Reason.MISSING, WorkspaceFailure.Reason.NOT_DIRECTORY -> Unit
                        WorkspaceFailure.Reason.TOO_LARGE -> {
                            limited = true
                            notices += "[${file.value}: skipped; exceeds $PER_FILE_BYTES bytes]"
                            sections += notices.last()
                        }
                        else -> {
                            notices += "[${file.value}: unreadable]"
                            sections += notices.last()
                        }
                    }
                }
            }
        }
        return ProjectInstructionSet(sections.joinToString("\n\n"), files, limited, entries, notices)
    }

    fun targets(call: AgentToolCall): Map<WorkspacePath, Boolean> = Companion.targets(call)

    companion object {
        const val PER_FILE_BYTES = 8 * 1024
        const val TOTAL_BYTES = 32 * 1024
        const val MAX_FILES = 8
        const val GLOBAL_PATH = "user/AGENTS.md"
        private val CANDIDATES = listOf("AGENTS.md", "CLAUDE.md", "AGENTS.local.md", "CLAUDE.local.md")
        private const val MAX_DEPTH = 32
        private const val MAX_DIRECTORIES = 64
        private const val MAX_OBSERVED_PATHS = 16

        internal fun observe(
            observed: LinkedHashMap<WorkspacePath, Boolean>,
            additions: Map<WorkspacePath, Boolean>,
        ): Boolean {
            for ((path, directory) in additions) {
                if (path == WorkspacePath.ROOT) continue
                observed.remove(path)
                observed[path] = directory
            }
            val omitted = observed.size > MAX_OBSERVED_PATHS
            while (observed.size > MAX_OBSERVED_PATHS) {
                observed.remove(observed.keys.first { it != WorkspacePath.ROOT })
            }
            return omitted
        }

        private const val MAX_ARGUMENT_CHARS = 1_200_000
        private val PATH_TOOLS = setOf("read_file", "list_directory", "search_files", "write_file",
            "apply_patch", "create_file", "create_directory", "rename_path", "move_path",
            "delete_path", "run_command", "download_file", "git_diff")
        private val DIRECTORY_TOOLS = setOf("list_directory", "search_files", "create_directory")

        fun targets(call: AgentToolCall): Map<WorkspacePath, Boolean> {
            if (call.name !in PATH_TOOLS || call.arguments.length > MAX_ARGUMENT_CHARS) return emptyMap()
            val fields = try { Json.parseToJsonElement(call.arguments).jsonObject }
                catch (_: Exception) { return emptyMap() }
            val paths = linkedMapOf<WorkspacePath, Boolean>()
            for (key in listOf("path", "destination", "cwd")) {
                val raw = (fields[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                val path = try { WorkspacePath.parse(raw) } catch (_: WorkspaceFailure) { continue }
                paths[path] = key != "path" || call.name in DIRECTORY_TOOLS
            }
            return paths
        }
    }
}
