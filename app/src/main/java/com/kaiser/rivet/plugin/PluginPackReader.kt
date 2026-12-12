package com.kaiser.rivet.plugin

import com.kaiser.rivet.agent.Skill
import com.kaiser.rivet.agent.SkillParseResult
import com.kaiser.rivet.agent.parseSkill
import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspaceText
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.CharacterCodingException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

internal class CheckedPack private constructor(
    val manifest: PluginPackManifest,
    private val bytes: ByteArray,
    private val skills: Map<String, Skill>,
    private val references: Map<String, String>,
) {
    val digest = WorkspaceText.sha256(bytes)
    fun writeTo(output: OutputStream) = output.write(bytes)

    fun skill(id: String): Skill? = skills[id]

    fun reference(skillId: String, id: String): String? =
        if (manifest.skills.any { it.id == skillId && id in it.resources }) references[id] else null

    companion object {
        fun read(input: InputStream, checkCancelled: () -> Unit = {}): CheckedPack {
            val bytes = try {
                WorkspaceText.readBounded(input, 512 * 1024, checkCancelled)
            } catch (_: WorkspaceFailure) {
                throw PackProblem("Pack exceeds 512 KiB.")
            }
            return try {
                val json = PackJson(bytes.decodeToString(throwOnInvalidSequence = true)).read()
                val skills = mutableMapOf<String, Skill>()
                val refs = mutableMapOf<String, String>()
                CheckedPack(manifest(json, skills, refs), bytes, skills, refs)
            } catch (_: CharacterCodingException) {
                throw PackProblem("Invalid UTF-8 or Unicode in pack.")
            }
        }
    }
}

private fun manifest(json: JsonObject, bodies: MutableMap<String, Skill>,
                     references: MutableMap<String, String>): PluginPackManifest {
    json.only("formatVersion", "packId", "label", "publisher", "description", "version",
        "hostProtocol", "tools", "skills", "resources")
    checkPack(json.number("formatVersion") == 1, "Unsupported pack format.")
    val id = json.text("packId")
    checkPack(validPackId(id), "Invalid publisher.pack ID.")
    val version = json.text("version")
    checkPack(validVersion(version), "Expected a release version like 1.0.0.")
    val host = json["hostProtocol"].fields("min", "max")
    checkPack(host.number("min") == 1 && host.number("max") in 1..255,
        "This pack doesn't support host protocol 1.")

    val ids = mutableSetOf<String>()
    fun newId(item: JsonObject): String {
        val value = item.text("id")
        checkPack(validLocalId(value), "Invalid local ID.")
        checkPack(ids.add(value), "Duplicate local ID.")
        return value
    }

    val tools = json.items("tools", 4).map {
        val tool = it.fields("id", "description", "steps")
        val name = newId(tool)
        checkPack(name !in setOf("skill", "remember", "present"), "Reserved tool name.")
        val steps = tool.items("steps", 4).map(::readStep)
        checkPack(steps.isNotEmpty(), "Tool needs a read step.")
        PackTool(name, tool.label("description", 240), steps)
    }
    val resources = json.items("resources", 16).map {
        val resource = it.fields("id", "text")
        checkPack(resource.text("text").isNotBlank(), "Empty resource.")
        newId(resource).also { id -> references[id] = resource.text("text") }
    }
    val skills = json.items("skills", 8).map {
        val entry = it.fields("id", "markdown", "resources")
        val name = newId(entry)
        val refs = entry.items("resources", 16).map { ref -> ref.text() }
        checkPack(refs.distinct().size == refs.size && resources.containsAll(refs),
            "Missing or duplicate local resource.")
        val parsed = parseSkill(entry.text("markdown"))
        checkPack(parsed is SkillParseResult.Parsed && parsed.skill.name == name && parsed.skill.body.isNotBlank(),
            "Invalid SKILL.md or skill name doesn't match its ID.")
        bodies[name] = (parsed as SkillParseResult.Parsed).skill
        PackSkill(name, refs)
    }
    checkPack(tools.isNotEmpty() || skills.isNotEmpty(), "Pack has no tools or skills.")
    return PluginPackManifest(id, version, json.label("label", 64), json.label("publisher", 80),
        if ("description" in json) json.label("description", 240) else null,
        tools, skills, resources)
}

private fun readStep(item: JsonElement): PackRead {
    val step = item.fields("operation", "version", "input")
    checkPack(step.number("version") == 1, "Unknown operation version.")
    return when (step.text("operation")) {
        "project.listTopLevel" -> {
            val limit = step["input"].fields("limit").number("limit")
            checkPack(limit in 1..32, "A listing can request up to 32 names.")
            PackRead.TopLevel(limit)
        }
        "project.manifestSummary" -> {
            val kind = step["input"].fields("projection").text("projection")
            PackRead.Summary(Projection.entries.firstOrNull { it.id == kind }
                ?: throw PackProblem("Unknown manifest projection."))
        }
        else -> throw PackProblem("Unknown read operation.")
    }
}

private fun JsonElement?.fields(vararg names: String): JsonObject =
    (this as? JsonObject)?.also { it.only(*names) } ?: throw PackProblem("Expected an object.")

private fun JsonObject.only(vararg names: String) {
    checkPack(keys.all { it in names }, "Unknown pack field.")
}

private fun JsonElement?.text(): String =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw PackProblem("Expected text.")

private fun JsonObject.text(key: String) = get(key).text()

private fun JsonObject.label(key: String, limit: Int): String = text(key).also {
    checkPack(validLabel(it, limit), "Invalid or oversized $key.")
}

private fun JsonObject.number(key: String): Int =
    (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        ?: throw PackProblem("Expected an integer for $key.")

private fun JsonObject.items(key: String, limit: Int): List<JsonElement> {
    val value = get(key) ?: return emptyList()
    checkPack(value is JsonArray && value.size <= limit, "Invalid or oversized $key list.")
    return value as JsonArray
}
