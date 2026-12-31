package com.kaiser.rivet.agent

import com.kaiser.rivet.workspace.GrantPath
import com.kaiser.rivet.workspace.WorkspacePath
import kotlinx.serialization.Serializable

internal const val PRESENT_DELIVERABLES_RULE =
    "Before your final reply, use present for finished files the user asked you to deliver, such as documents, pages and code files. Leave out scratch files, build artifacts and incidental project edits."

@Serializable
data class PresentedFile(
    val path: String,
    val description: String,
    val sha256: String? = null,
    val unchanged: Boolean = false,
)

@Serializable
internal data class RequestedFile(val path: String, val description: String)

@Serializable
internal data class PresentArguments(val files: List<RequestedFile>)

internal fun String.presentsFiles() = this == "present" || this == "phone_shot"

internal fun List<AgentMessage>.recordedPresentationsAt(index: Int): List<PresentedFile> {
    val row = this[index]
    if (row.role != AgentRole.Tool || row.internalContext != null ||
        row.toolResults.none { it.presentedFiles.isNotEmpty() }) return emptyList()

    var owner = index - 1
    while (owner >= 0 && (this[owner].internalContext != null ||
            this[owner].role == AgentRole.Context || this[owner].role == AgentRole.Tool)) owner--
    if (owner < 0 || this[owner].role != AgentRole.Assistant) return emptyList()
    val receipts = receiptsForCallsAt(owner)
    // A replay can be equal to the original receipt without belonging to its call.
    return row.toolResults.filter { !it.error && it.name.presentsFiles() && receipts[it.callId] === it }
        .flatMap { it.presentedFiles }
}

internal class PresentationHistory(private val previousHash: suspend (String) -> String?) {
    private val seen = mutableMapOf<String, String?>()

    suspend fun mark(result: AgentToolResult): AgentToolResult {
        if (result.error || result.presentedFiles.isEmpty()) return result
        return result.copy(presentedFiles = result.presentedFiles.map { file ->
            val previous = if (file.path in seen) seen[file.path] else previousHash(file.path)
            seen[file.path] = file.sha256
            file.copy(unchanged = file.sha256 != null && file.sha256 == previous)
        })
    }
}

internal fun presentablePath(value: String): WorkspacePath {
    var normalized = value
    while (normalized.startsWith("./")) normalized = normalized.removePrefix("./")
    val path = WorkspacePath.parse(normalized)
    require(!path.isRoot && !GrantPath.isExternal(normalized))
    return path
}

internal suspend fun verifyPresentedFiles(
    entries: List<RequestedFile>,
    contentHash: suspend (String) -> String,
    resolvePath: (String) -> WorkspacePath = ::presentablePath,
    stat: suspend (String) -> AgentWorkspaceEntry,
): List<PresentedFile> {
    require(entries.size in 1..4 && entries.map { it.path }.distinct().size == entries.size)
    entries.forEach { file ->
        resolvePath(file.path)
        require(file.description.isNotBlank() && file.description.length <= 200 &&
            file.description.none(Char::isISOControl))
    }
    return entries.map { file ->
        val entry = try {
            stat(file.path)
        } catch (failure: AgentWorkspaceFailure) {
            throw PresentationFailure(failure.code, file.path)
        }
        if (entry.directory) throw PresentationFailure("not_file", file.path)
        val hash = try { contentHash(entry.path) } catch (failure: AgentWorkspaceFailure) {
            if (failure.code == "missing" || failure.code == "not_file") throw PresentationFailure(failure.code, file.path)
            null
        }
        PresentedFile(entry.path, file.description, hash)
    }
}

internal class PresentationFailure(val code: String, val path: String) : Exception(code)
