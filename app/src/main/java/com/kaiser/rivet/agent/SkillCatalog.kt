package com.kaiser.rivet.agent

import com.kaiser.rivet.workspace.WorkspaceFailure
import com.kaiser.rivet.workspace.WorkspaceText
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One discovered but unusable skill: a malformed SKILL.md, a name that does not match its
 * folder/file, an unreadable file, or a same-root duplicate. Surfaced by the Skills screen
 * (spec §4); never loaded and never injected.
 */
data class SkillError(val displayName: String, val path: String, val reason: String)

/**
 * The result of one discovery pass.
 *
 * [skills] are the winning skills (lowest rank per name), each with its [Skill.source]
 * filled, sorted by name. [errors] are display-only entries sorted by path. [digest] is
 * stable for identical input, so step 3 can republish the Level-1 listing only when the
 * loaded set changes.
 */
data class SkillCatalog(
    val skills: List<Skill>,
    val errors: List<SkillError>,
    val digest: String,
    val shadowedRoots: Map<String, Set<SkillRootKind>> = emptyMap(),
) {
    val isEmpty: Boolean get() = skills.isEmpty() && errors.isEmpty()
}

/**
 * SHA-256 over the winning skills' name, description and source path, in name order, with
 * a NUL separator so no field can bleed into the next one. Errors stay out of the digest:
 * the Level-1 listing only contains loaded skills.
 */
internal fun skillCatalogDigest(skills: List<Skill>): String {
    val canonical = buildString {
        for (skill in skills.sortedBy { it.name }) {
            append(skill.name).append('\u0000')
            append(skill.description).append('\u0000')
            append(skill.source?.baseDir.orEmpty()).append('\u0000')
        }
    }
    return InternalContext.digest(canonical)
}

@Serializable
internal data class BuiltInSkillRef(
    val id: String,
    val title: String,
    val version: String,
    val asset: String,
    val description: String,
    val sha256: String,
)

// The picker can show names without reading every guide.
internal class BuiltInSkillIndex private constructor(
    val entries: List<BuiltInSkillRef>,
    private val open: (String) -> InputStream?,
) {
    suspend fun preview(ref: BuiltInSkillRef): String? = resolve(ref)?.body

    suspend fun resolve(ref: BuiltInSkillRef): Skill? = withContext(Dispatchers.IO) {
        if (ref !in entries) return@withContext null
        val bytes = read(open, ref.asset) ?: return@withContext null
        if (WorkspaceText.sha256(bytes) != ref.sha256) return@withContext null
        val text = decode(bytes) ?: return@withContext null
        val skill = (parseSkill(text) as? SkillParseResult.Parsed)?.skill
        skill?.takeIf { it.name == ref.id && it.description == ref.description && it.body.isNotBlank() }
            ?.copy(source = SkillSource("rivet-skills", SkillRootKind.Bundled), version = ref.version, fileDigest = ref.sha256)
    }

    fun pickerEntry(ref: BuiltInSkillRef): Skill =
        Skill(ref.id, ref.title, "", source = SkillSource("rivet-skills", SkillRootKind.Bundled),
            version = ref.version, fileDigest = ref.sha256, disableModelInvocation = ref.id != "rivet-manual")

    companion object {
        private val ids = setOf("rivet-manual", "review-diff", "diagnose-test-failure")
        private val version = Regex("[0-9]{1,4}\\.[0-9]{1,4}\\.[0-9]{1,4}")
        private val digest = Regex("[0-9a-f]{64}")

        suspend fun load(
            open: (String) -> InputStream? = { SkillDiscovery::class.java.getResourceAsStream("/rivet-skills/$it") },
        ): BuiltInSkillIndex = withContext(Dispatchers.IO) {
            val text = read(open, "built-in-index.json")?.let(::decode)
            val entries = try {
                text?.let { Json.decodeFromString<List<BuiltInSkillRef>>(it) }
            } catch (_: IllegalArgumentException) {
                null
            }
            BuiltInSkillIndex(entries?.takeIf(::valid).orEmpty(), open)
        }

        private fun valid(entries: List<BuiltInSkillRef>): Boolean =
            entries.size == ids.size && entries.map { it.id }.toSet() == ids && entries.all {
                it.asset == "${it.id}.md" && version.matches(it.version) && digest.matches(it.sha256) &&
                    it.title.isNotBlank() && it.title.length <= 64 &&
                    it.description.isNotBlank() && it.description.length <= 256
            }

        private fun read(open: (String) -> InputStream?, file: String): ByteArray? = try {
            open(file)?.use { WorkspaceText.readBounded(it, 8 * 1024) }
        } catch (_: IOException) {
            null
        } catch (_: WorkspaceFailure) {
            null
        }

        private fun decode(bytes: ByteArray): String? = try {
            WorkspaceText.decode(bytes)
        } catch (_: WorkspaceFailure) {
            null
        }
    }
}
