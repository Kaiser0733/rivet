package com.kaiser.rivet.storage

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole

internal const val TRANSCRIPT_PAGE_SIZE = 100

internal data class TranscriptPage(
    val messages: List<AgentMessage>,
    val olderCursor: Long?,
    val latestId: Long,
    val turnsBeforeOpen: Int = 0,
)

internal fun AgentMessage.isComposerPrompt() =
    role == AgentRole.User && internalContext == null && goalRound == null
