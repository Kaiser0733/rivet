package com.kaiser.rivet.storage

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal enum class UserPromptMode { Defaults, Blank, Custom }

/** Blank is a saved preference; absence is the only implicit Defaults. */
@Serializable
internal data class UserPromptChoice(
    val mode: UserPromptMode,
    val text: String = "",
    val presetRevision: String? = null,
) {
    init {
        require((mode == UserPromptMode.Custom) == text.isNotEmpty())
        require(presetRevision == null || presetRevision.matches(Regex("[a-f0-9]{64}")))
        require(text.length <= MAX_BYTES && '\u0000' !in text &&
            StandardCharsets.UTF_8.newEncoder().canEncode(text) &&
            text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
    }

    // This is a local content key, not a grant. Do not log it or the personal text.
    fun revision(): String = MessageDigest.getInstance("SHA-256")
        .digest(when (presetRevision) {
            null -> "rivet-user-prompt/v1:${mode.name}:$text"
            else -> "rivet-user-prompt/preset-v1:$presetRevision:${mode.name}:$text"
        }.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    fun encoded(): String = Json.encodeToString(serializer(), this)
    override fun toString(): String = "UserPromptChoice(${mode.name})"

    companion object {
        const val MAX_BYTES = 4096
        val Defaults = UserPromptChoice(UserPromptMode.Defaults)
        val Blank = UserPromptChoice(UserPromptMode.Blank)

        fun edited(mode: UserPromptMode, text: String): UserPromptChoice = when {
            mode == UserPromptMode.Defaults -> Defaults
            mode == UserPromptMode.Blank || text.isEmpty() -> Blank
            else -> UserPromptChoice(UserPromptMode.Custom, text)
        }

        fun decode(raw: String): UserPromptChoice = Json.decodeFromString(serializer(), raw)
    }
}
