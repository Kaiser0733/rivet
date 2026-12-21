package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.InputModality
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.security.MessageDigest

@Serializable
enum class AgentRole {
    @SerialName("user") User,
    @SerialName("assistant") Assistant,
    @SerialName("tool") Tool,
    @SerialName("context") Context,
}

@Serializable
data class AgentToolCall(
    val id: String,
    val name: String,
    val arguments: String,
)

@Serializable
data class AgentToolResult(
    val callId: String,
    val name: String,
    val content: String,
    val error: Boolean = false,
    val summary: String = name,
    /** Screenshot path only; image bytes are hydrated into the transient wire request. */
    val imagePath: String? = null,
    val imageMime: String? = null,
    val presentedFiles: List<PresentedFile> = emptyList(),
    val projectImages: List<ProjectImageInput> = emptyList(),
    val videoFrames: List<ProjectImageInput> = emptyList(),
    val mediaInputs: List<MediaInput> = emptyList(),
)

@Serializable
data class ProjectImageInput(val path: String, val cachePath: String)

@Serializable
data class MediaInput(val modality: InputModality, val path: String, val mime: String, val extractedTrack: Boolean = false)

@Serializable
data class GoalRoundSource(val number: Int, val maxRounds: Int, val startedAtMillis: Long? = null) {
    val label: String get() = "Goal round $number/$maxRounds"
}

@Serializable
data class GoalCreated(val objective: String, val maxRounds: Int)

@Serializable
data class AgentReasoningBlock(
    val text: String,
    /** Provider signature/opaque payload. Empty text with a signature is redacted thinking. */
    val signature: String? = null,
    val redacted: Boolean = false,
)

/** Provider-attributed reasoning attached to the assistant message that produced it. */
@Serializable
data class AgentReasoning(
    val provider: String,
    val model: String,
    val blocks: List<AgentReasoningBlock>,
) {
    val text: String get() = blocks.filterNot { it.redacted }.joinToString("") { it.text }
}

@Serializable
enum class MessageProvenance {
    @SerialName("evidence") Evidence,
    @SerialName("observation") Observation,
    @SerialName("delegated") Delegated,
    @SerialName("goal") Goal,
}

@Serializable
enum class ComposerProjectScope { ChatOnly, BoundProject }

/** A receipt for the route chosen in the native composer. It is not a permission token. */
@Serializable
data class ComposerRoutePin(
    val providerId: String,
    val modelId: String,
    val transportFingerprint: String,
)

@Serializable
data class AgentMessage(
    val role: AgentRole,
    val text: String = "",
    val toolCalls: List<AgentToolCall> = emptyList(),
    val toolResults: List<AgentToolResult> = emptyList(),
    val transportState: String? = null,
    val internalContext: InternalContext? = null,
    val userImagePath: String? = null,
    val userImagePaths: List<String> = emptyList(),
    val mediaInputs: List<MediaInput> = emptyList(),
    val videoAttachments: List<VideoAttachment> = emptyList(),
    val goalRound: GoalRoundSource? = null,
    val goalCreated: GoalCreated? = null,
    val reasoning: AgentReasoning? = null,
    val interrupted: Boolean = false,
    // Attributes a locally built compatibility frame without making it a user gesture.
    val provenance: MessageProvenance? = null,
    val composerProjectScope: ComposerProjectScope? = null,
    val composerAttachmentPaths: List<String> = emptyList(),
    val attachmentObservations: List<String> = emptyList(),
    val composerRoute: ComposerRoutePin? = null,
    val composerWorkspaceId: String? = null,
    val composerPack: String? = null,
    val composerSkillRevision: String? = null,
    val composerTurnId: String? = null,
) {
    val imagePaths: List<String> get() = listOfNotNull(userImagePath) + userImagePaths

    companion object {
        fun user(text: String) = AgentMessage(AgentRole.User, text = text)

        fun assistant(
            text: String,
            toolCalls: List<AgentToolCall> = emptyList(),
            transportState: String? = null,
            reasoning: AgentReasoning? = null,
            interrupted: Boolean = false,
        ) = AgentMessage(
            AgentRole.Assistant,
            text = text,
            toolCalls = toolCalls,
            transportState = transportState,
            reasoning = reasoning,
            interrupted = interrupted,
        )

        fun tools(results: List<AgentToolResult>) =
            AgentMessage(AgentRole.Tool, toolResults = results)
    }
}

internal fun List<AgentMessage>.receiptsForCallsAt(index: Int): Map<String, AgentToolResult> {
    val calls = this[index].toolCalls.associateBy { it.id }
    val receipts = mutableMapOf<String, AgentToolResult>()
    for (i in index + 1 until size) {
        val row = this[i]
        if (row.internalContext != null || row.role == AgentRole.Context) continue
        if (row.role != AgentRole.Tool) break
        for (receipt in row.toolResults) {
            if (calls[receipt.callId]?.name == receipt.name) receipts.putIfAbsent(receipt.callId, receipt)
        }
        if (receipts.size == calls.size) break
    }
    return receipts
}

data class AgentToolDefinition(
    val name: String,
    val description: String,
    val parameters: JsonObject,
    // Cross-call guidance that belongs in the prompt only while this tool is visible.
    val guidance: String = "",
)

data class AgentResponse(
    val text: String = "",
    val toolCalls: List<AgentToolCall> = emptyList(),
    val transportState: String? = null,
    val usage: AgentUsage? = null,
    val reasoning: AgentReasoning? = null,
)

data class AgentUsage(
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val cacheReadTokens: Long? = null,
    val reasoningTokens: Long? = null,
    val totalTokens: Long? = null,
    val cacheCreationTokens: Long? = null,
    val reportedCostUsd: Double? = null,
)

data class AgentApprovalRequest(
    val call: AgentToolCall,
    val title: String,
    val detail: String,
    val destructivePath: String? = null,
    val dangerous: Boolean = false,
    val approvalToken: Long = 0L,
    val requester: String? = null,
    /** True when a recent turn checkpoint or a staged external-delete copy can restore this mutation. */
    val undoable: Boolean = false,
    val reviewAtGrant: (suspend () -> Boolean)? = null,
    val sessionId: String? = null,
    val sessionTitle: String? = null,
    val actionReview: ActionReview? = null,
)

internal const val FOREGROUND_COMMAND_TIMEOUT_MS = 120_000
internal const val BUILTIN_COMMAND_MAX_MS = 1_800_000

// The external bridge has a separate wait contract; it cannot stop Termux children.
internal fun builtinCommandTimeout(requested: Long?): Long {
    require(requested == null || requested > 0)
    return (requested ?: FOREGROUND_COMMAND_TIMEOUT_MS.toLong()).coerceAtMost(BUILTIN_COMMAND_MAX_MS.toLong())
}

internal fun foregroundCommandTimeout(requested: Long?): Long {
    require(requested == null || requested > 0)
    return (requested ?: FOREGROUND_COMMAND_TIMEOUT_MS.toLong())
        .coerceAtMost(FOREGROUND_COMMAND_TIMEOUT_MS.toLong())
}

enum class AgentToolEffect(
    val changesWorkspace: Boolean = false,
    val requiresCheckpoint: Boolean = false,
    val requiresRuntimeBlocker: Boolean = false,
) {
    ReadOnly,
    WorkspaceMutation(true, true),
    DestructiveWorkspaceMutation(true, true),
    ForegroundCommand(true, true, true),
    Download(true, true),
    PersistentProcess,
    Preview(false, false, true),
    BrowserAction,
    GoalStateChange,
    AlarmChange,
    Delegation,
}

enum class BasicAutonomyRisk { Routine, Elevated }

enum class AgentToolLifecycleStage {
    Queued, AwaitingApproval, Started, Completed, Failed, Denied, Blocked, Cancelled,
}

data class AgentToolLifecycle(
    val correlationKey: String,
    val stage: AgentToolLifecycleStage,
    val changedAtMillis: Long = System.currentTimeMillis(),
) {
    companion object {
        fun keyFor(callId: String): String = MessageDigest.getInstance("SHA-256")
            .digest(callId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }

        fun groupKeyFor(callIds: Sequence<String>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            callIds.forEach { id ->
                digest.update(id.toByteArray(Charsets.UTF_8))
                digest.update(0.toByte())
            }
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }
}

class PreparedAgentTool(
    val call: AgentToolCall,
    /** Optional human-readable confirmation details, never mutation authority. */
    val approval: AgentApprovalRequest?,
    val resultContentLimitBytes: Int = AgentLoop.MAX_TOOL_RESULT_BYTES,
    val effect: AgentToolEffect = defaultEffect(call.name),
    val basicAutonomyRisk: BasicAutonomyRisk = BasicAutonomyRisk.Elevated,
    val modelRequestsApproval: Boolean = false,
    val blockedReason: String? = null,
    val memoryFact: String? = null,
    val requiresNativeConsent: Boolean = false,
    val replay: ActionReplay = if (effect == AgentToolEffect.ReadOnly) ActionReplay.ReadOnly else ActionReplay.SingleAttempt,
    val validateTarget: suspend () -> Boolean = { true },
    val execute: suspend () -> AgentToolResult,
) {
    /** Preserve every contract field while changing only how the action is executed. */
    fun withExecute(block: suspend () -> AgentToolResult) = PreparedAgentTool(
        call = call,
        approval = approval,
        resultContentLimitBytes = resultContentLimitBytes,
        effect = effect,
        basicAutonomyRisk = basicAutonomyRisk,
        modelRequestsApproval = modelRequestsApproval,
        blockedReason = blockedReason,
        memoryFact = memoryFact,
        requiresNativeConsent = requiresNativeConsent,
        replay = replay,
        validateTarget = validateTarget,
        execute = block,
    )
}

internal fun defaultEffect(name: String): AgentToolEffect = when (name) {
    "write_file", "apply_patch", "create_file", "create_directory" -> AgentToolEffect.WorkspaceMutation
    "rename_path", "move_path", "delete_path" -> AgentToolEffect.DestructiveWorkspaceMutation
    "phone_shot" -> AgentToolEffect.ReadOnly
    "run_command", "termux_command" -> AgentToolEffect.ForegroundCommand
    "download_file" -> AgentToolEffect.Download
    "start_preview" -> AgentToolEffect.Preview
    "spawn_process", "stop_process" -> AgentToolEffect.PersistentProcess
    "open_app", "open_url", "open_file", "compose_intent", "browser_upload" -> AgentToolEffect.BrowserAction
    "spawn_subagent" -> AgentToolEffect.Delegation
    "update_goal" -> AgentToolEffect.GoalStateChange
    else -> AgentToolEffect.ReadOnly
}
