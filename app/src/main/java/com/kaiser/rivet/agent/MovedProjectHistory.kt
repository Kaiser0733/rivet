package com.kaiser.rivet.agent

import com.kaiser.rivet.workspace.sameWorkspaceTree

/**
 * A moved conversation still has a chat-wide transcript and archive. Only its current
 * project segment is an input to either model. After compaction the old user rows no
 * longer identify the split in active_events, so persist a payload-free local fence.
 * It is not a transcript row, a human prompt, evidence of a grant, or model content.
 */
internal class MovedProjectHistory(private val workspaceId: String) {
    fun fence() = InternalContext(kind = FENCE, workspaceId = workspaceId,
        digest = InternalContext.digest("")).event()

    // A failed admission saves the prompt, but no provider output. A live segment cannot be repinned.
    fun canConfirmReturn(messages: List<AgentMessage>): Boolean {
        val previous = messages.getOrNull(boundary(messages, workspaceId)) ?: return false
        return previous.isHumanUserTurn && previous.composerWorkspaceId != null &&
            view(messages).all { it.isHumanUserTurn && it.composerWorkspaceId == workspaceId }
    }

    fun view(messages: List<AgentMessage>): List<AgentMessage> {
        val boundary = messages.indexOfLast {
            it.internalContext?.kind == FENCE || it.isHumanUserTurn &&
                (it.composerProjectScope != ComposerProjectScope.BoundProject ||
                    !sameWorkspaceTree(it.composerWorkspaceId, workspaceId))
        }
        // A persisted move can predate tagged prompts. With no old tag, still
        // require the first positively bound prompt before admitting any replies.
        val resumed = messages.getOrNull(boundary)?.validatedContext()?.let {
            it.kind == FENCE && it.workspaceId == workspaceId
        } == true
        // Before a fresh project's first prompt, keep only *its* setup observations.
        // In particular, the last foreign assistant and its tools follow the old prompt.
        val start = if (resumed) boundary + 1 else (boundary + 1 until messages.size)
            .firstOrNull { messages[it].isHumanUserTurn } ?: return emptyList()
        return buildList {
            for (i in boundary + 1 until messages.size) {
                val row = messages[i]
                if (row.role == AgentRole.Context) {
                    val data = row.validatedContext() ?: continue
                    if (data.workspaceId != workspaceId || data.kind == ArchiveRecall.KIND ||
                        data.kind == "summary" && !resumed) continue
                } else if (i < start) continue
                add(row)
            }
        }
    }

    fun summary(messages: List<AgentMessage>): String = view(messages)
        .lastOrNull { it.internalContext?.kind == "summary" }?.internalContext?.content.orEmpty()

    companion object {
        const val FENCE = "project_history_fence"

        fun boundary(messages: List<AgentMessage>, workspaceId: String?): Int = messages.indexOfLast {
            it.internalContext?.kind == FENCE || it.isHumanUserTurn &&
                it.composerProjectScope == ComposerProjectScope.BoundProject &&
                it.composerWorkspaceId != workspaceId && !sameWorkspaceTree(it.composerWorkspaceId, workspaceId)
        }
    }
}
