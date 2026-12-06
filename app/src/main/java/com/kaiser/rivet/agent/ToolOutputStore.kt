package com.kaiser.rivet.agent

import java.io.File
import java.util.UUID

/** App-private full tool output, addressable by the id left in a trimmed transcript result. */
class ToolOutputStore(private val directory: File) {
    fun save(content: String): String {
        directory.mkdirs()
        val id = UUID.randomUUID().toString()
        File(directory, "$id.txt").writeText(content, Charsets.UTF_8)
        return id
    }

    fun read(id: String): String? {
        if (!ID.matches(id)) return null
        val file = File(directory, "$id.txt")
        if (!file.isFile) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    private companion object {
        val ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
