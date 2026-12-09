package com.kaiser.rivet.ui.chat

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.PresentedFile
import com.kaiser.rivet.agent.receiptsForCallsAt
import com.kaiser.rivet.agent.presentsFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal data class TurnDeliverable(val path: String, val description: String, val inlineImage: Boolean = false)

/** Keyed by the user message that opened the turn, or null for an initial assistant turn. */
internal fun presentedFilesForTurns(messages: List<AgentMessage>): Map<Int?, List<TurnDeliverable>> {
    val files = mutableMapOf<Int?, LinkedHashMap<String, TurnDeliverable>>()
    val lastHash = mutableMapOf<String, String?>()
    var turn: Int? = null
    messages.forEachIndexed { index, message ->
        if (message.internalContext != null) return@forEachIndexed
        if (message.role == AgentRole.User) turn = index
        if (message.role != AgentRole.Assistant ||
            message.toolCalls.none { it.name.presentsFiles() }) return@forEachIndexed

        val receipts = messages.receiptsForCallsAt(index)
        for (call in message.toolCalls) {
            val receipt = receipts[call.id] ?: continue
            if (receipt.error) continue
            val screenshot = call.name == "phone_shot"
            val entries = when (call.name) {
                "present" -> receipt.presentedFiles
                "phone_shot" -> receipt.presentedFiles.ifEmpty { listOfNotNull(receipt.legacyScreenshot()) }
                else -> continue
            }
            for (file in entries) {
                val previous = lastHash.put(file.path, file.sha256)
                val sameVersion = file.unchanged || (file.sha256 != null && file.sha256 == previous)
                val onThisTurn = files[turn]?.get(file.path)
                if (onThisTurn == null && sameVersion) continue
                if (onThisTurn?.inlineImage == true && !screenshot &&
                    (sameVersion || previous == null || file.sha256 == null)) continue
                files.getOrPut(turn, ::LinkedHashMap)[file.path] =
                    TurnDeliverable(file.path, file.description, inlineImage = screenshot)
            }
        }
    }
    return files.mapValues { (_, entries) -> entries.values.toList() }
}

private fun AgentToolResult.legacyScreenshot(): PresentedFile? {
    val path = runCatching {
        Json.parseToJsonElement(content).jsonObject["path"]?.jsonPrimitive?.contentOrNull
    }.getOrNull()?.takeIf(String::isNotBlank) ?: return null
    return PresentedFile(path, "Phone screenshot")
}
