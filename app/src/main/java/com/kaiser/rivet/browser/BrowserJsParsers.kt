package com.kaiser.rivet.browser

import kotlin.math.roundToInt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

data class BrowserClickTarget(
    val found: Boolean,
    val risky: Boolean,
    val description: String,
    val inForm: Boolean = false,
    val tag: String = "",
)

internal object BrowserJsParsers {
    private val RISKY_LABEL_REGEX = Regex("(?i)submit|send|publish|pay|buy|post|delete|confirm")

    fun parseClickTarget(raw: String): BrowserClickTarget {
        val clean = BrowserElementRefs.unwrapJsResult(raw)
        val obj = runCatching { Json.parseToJsonElement(clean) as? JsonObject }.getOrNull()
        val missing = BrowserClickTarget(false, false, "page control")
        fun flag(key: String) = (obj?.get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
        fun label(key: String) = (obj?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
        if (flag("found") != true) return missing
        val description = label("description") ?: return missing
        val risky = flag("risky") ?: return missing
        val inForm = flag("inForm") ?: return missing
        val tag = label("tag") ?: return missing
        return BrowserClickTarget(true, risky || RISKY_LABEL_REGEX.containsMatchIn(description), description, inForm, tag)
    }

    fun parseScrollYValue(raw: String): Int? =
        raw.trim().trim('"').toDoubleOrNull()?.takeIf { it.isFinite() }?.roundToInt()

    fun parseSnapshotScrollY(raw: String): Int {
        val clean = BrowserElementRefs.unwrapJsResult(raw)
        val obj = runCatching { Json.parseToJsonElement(clean) as? JsonObject }.getOrNull()
            ?: return 0
        return (obj["scrollY"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }?.roundToInt() ?: 0
    }
}
