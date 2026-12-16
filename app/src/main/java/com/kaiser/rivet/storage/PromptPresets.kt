package com.kaiser.rivet.storage

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.kaiser.rivet.agent.InternalContext
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.promptPresetData by preferencesDataStore("prompt-presets")
private fun nameKey(name: String) = Normalizer.normalize(name.trim(), Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT)

@Serializable
internal data class PromptPreset(
    val id: String,
    val name: String,
    val description: String = "",
    val prefix: String = "",
    val suffix: String = "",
) {
    init {
        require((id.startsWith("builtin-") || id.startsWith("custom-")) && id.length <= 64)
        require(name.isNotBlank() && name.length <= 48 && description.length <= 150 &&
            (name + description).none { it.isISOControl() || it.category == CharCategory.FORMAT })
        require(prefix.length + suffix.length <= UserPromptChoice.MAX_BYTES)
        UserPromptChoice.edited(UserPromptMode.Custom, text())
    }

    private fun text() = listOf(prefix, suffix).filter(String::isNotBlank).joinToString("\n\n")

    fun encode(): String = Json.encodeToString(serializer(), this)

    fun revision() = InternalContext.digest("rivet-preset/v1:" + encode())

    fun choice(): UserPromptChoice {
        val selected = when (id) {
            "builtin-standard" -> UserPromptChoice.Defaults
            "builtin-minimal" -> UserPromptChoice.Blank
            else -> UserPromptChoice.edited(UserPromptMode.Custom, text()).also {
                require(it.mode == UserPromptMode.Custom)
            }
        }
        return selected.copy(presetRevision = revision())
    }

    override fun toString() = "PromptPreset"

    companion object {
        fun decode(raw: String): PromptPreset = Json.decodeFromString(serializer(), raw)
        fun custom(id: String?, name: String, description: String, prefix: String, suffix: String) =
            PromptPreset(id ?: "custom-${UUID.randomUUID()}", name.trim(), description.trim(), prefix, suffix).also {
                require(it.id.startsWith("custom-") && it.text().isNotBlank())
            }
    }
}

internal object BuiltInPrompts {
    val entries = listOf(
        PromptPreset("builtin-standard", "Standard", "Rivet’s usual guidance."),
        PromptPreset("builtin-ptc", "PTC", "Batch related work and keep tool results short.",
            "When the task allows, group independent reads, use bounded batches, and filter or summarize repetitive output. " +
                "Verify the result before taking a dependent action."),
        PromptPreset("builtin-minimal", "Minimal", "Keep required rules and omit optional guidance."),
        PromptPreset("builtin-creator", "Creator", "Explore a design, make a small prototype, and refine it.",
            "Start by identifying what the user wants people to see or do. Prefer one small working version, then " +
                "inspect the result and refine it. Use the project's existing design and explain the tradeoffs plainly."),
    )

    internal val reserved = (entries.map { it.name } + "Default").map(::nameKey).toSet()
}

internal data class PromptPresetSession(val preset: PromptPreset?, val locked: Boolean)
internal data class PromptAdmission(val choice: UserPromptChoice, val needsPresetLock: Boolean)
internal class PromptPresetChanged : IllegalArgumentException("The preset changed. Open the picker again.")

internal class PromptPresetStore(context: Context) {
    private companion object { val edits = Mutex() }
    private val data = context.applicationContext.promptPresetData
    private val key = stringPreferencesKey("custom-presets")
    val custom = data.data.map { decode(it[key]) }

    // A stale picker must not adopt a template edited or deleted before the tap.
    // Once selected, the chat holds its own snapshot and doesn't read the registry again.
    suspend fun <T> withCurrent(preset: PromptPreset?, select: suspend () -> T): T = edits.withLock {
        if (preset != null) {
            val current = if (preset.id.startsWith("custom-")) custom.first() else BuiltInPrompts.entries
            if (preset !in current) throw PromptPresetChanged()
        }
        select()
    }

    suspend fun save(preset: PromptPreset, replacingRevision: String?) = edits.withLock {
        require(preset.id.startsWith("custom-"))
        preset.choice()
        data.edit { values ->
            val entries = decode(values[key])
            val old = entries.firstOrNull { it.id == preset.id }
            require(old?.revision() == replacingRevision) { "The preset changed. Open it again." }
            val name = nameKey(preset.name)
            require(name !in BuiltInPrompts.reserved &&
                entries.none { it.id != preset.id && nameKey(it.name) == name }) { "That preset name is already used." }
            require(old != null || entries.size < 24) { "Keep up to 24 custom presets." }
            values[key] = Json.encodeToString(if (old == null) entries + preset else
                entries.map { if (it.id == preset.id) preset else it })
        }
        Unit
    }

    suspend fun remove(id: String, expectedRevision: String) = edits.withLock {
        data.edit { values ->
            val entries = decode(values[key])
            require(entries.any { it.id == id && it.revision() == expectedRevision }) {
                "The preset changed. Open it again."
            }
            values[key] = Json.encodeToString(entries.filterNot { it.id == id })
        }
        Unit
    }

    private fun decode(raw: String?): List<PromptPreset> = raw?.let {
        Json.decodeFromString<List<PromptPreset>>(it).also { entries ->
            require(entries.size <= 24 && entries.all { entry -> entry.id.startsWith("custom-") })
            require(entries.map { entry -> entry.id }.distinct().size == entries.size)
            val keys = entries.map { entry -> nameKey(entry.name) }
            require(keys.distinct().size == keys.size && keys.none { name -> name in BuiltInPrompts.reserved })
        }
    }.orEmpty()
}
