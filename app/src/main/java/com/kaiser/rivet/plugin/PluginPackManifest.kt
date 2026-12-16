package com.kaiser.rivet.plugin

internal class PackProblem(message: String) : Exception(message)

internal fun checkPack(condition: Boolean, message: String = "Invalid pack format.") {
    if (!condition) throw PackProblem(message)
}

internal data class PluginPackManifest(
    val packId: String,
    val version: String,
    val label: String,
    val publisher: String,
    val description: String?,
    val tools: List<PackTool>,
    val skills: List<PackSkill>,
    val resources: List<String>,
)

internal data class PackSkill(val id: String, val resources: List<String>)

internal data class PackTool(val id: String, val description: String, val steps: List<PackRead>)

internal sealed interface PackRead {
    data class TopLevel(val limit: Int) : PackRead
    data class Summary(val projection: Projection) : PackRead
}

internal enum class Projection(val id: String) {
    Android("android"), Node("node")
}

private val segment = Regex("[a-z][a-z0-9]*(?:-[a-z0-9]+)*")
private val release = Regex("(?:0|[1-9][0-9]{0,5})(?:\\.(?:0|[1-9][0-9]{0,5})){2}")

internal fun validPackId(id: String): Boolean {
    if (id.length !in 3..64) return false
    val parts = id.split('.')
    return parts.size == 2 && parts.all(segment::matches)
}

internal fun validLocalId(id: String): Boolean = id.length in 1..40 && segment.matches(id)
internal fun validVersion(version: String): Boolean = version.length <= 20 && release.matches(version)

internal fun validLabel(value: String, limit: Int): Boolean =
    value.length in 1..limit && value.isNotBlank() && value == value.trim() && value.codePoints().noneMatch {
        Character.isISOControl(it) || Character.getType(it) in hidden
    }

private val hidden = setOf(
    CharCategory.FORMAT.value, CharCategory.LINE_SEPARATOR.value, CharCategory.PARAGRAPH_SEPARATOR.value,
)
