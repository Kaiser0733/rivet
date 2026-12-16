package com.kaiser.rivet.agent

/** Visible transcript markers for app-owned events; never sent to the model. */
internal object CompactionNotice {
    const val KIND = "compaction_notice"
    const val TEXT = "Conversation compacted"
    private const val LEGACY_TEXT = "Earlier turns were summarised to fit the model's window."

    fun completed(tokens: Long): String = "Compacted to $tokens tokens"

    fun display(text: String): String = if (text == LEGACY_TEXT) TEXT else text

    const val COMMAND_KIND = "command_reply"
    const val APPROVAL_KIND = "approval_reply"
    const val GOAL_UPDATE_KIND = "goal_update"
    const val IMAGE_KIND = "image_notice"

    const val RESTORE_KIND = "restore_notice"
    const val RESTORE_TEXT = "Terminal restarted by restore — earlier scrollback was cleared."

    fun isTranscriptOnly(kind: String?): Boolean =
        kind == COMMAND_KIND || kind == APPROVAL_KIND || kind == GOAL_UPDATE_KIND || kind == IMAGE_KIND

    fun isNotice(kind: String?): Boolean =
        kind == KIND || kind == RESTORE_KIND || kind == COMMAND_KIND || kind == GOAL_UPDATE_KIND ||
            kind == IMAGE_KIND

    fun imageNotice(text: String): AgentMessage =
        InternalContext(kind = IMAGE_KIND, content = text, digest = InternalContext.digest(text)).event()
}

internal fun AgentMessage.isTranscriptEvent(): Boolean {
    if (role != AgentRole.Context) return internalContext == null
    val kind = internalContext?.kind
    return (CompactionNotice.isNotice(kind) || kind == MemoryProposalDeclined.KIND ||
        kind == com.kaiser.rivet.alarm.ALARM_CONTEXT) && validatedContext() != null
}
