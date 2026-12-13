package com.kaiser.rivet.browser.companion.semantics.guest

import java.util.UUID

// Only the reviewed local catalogue can supply text. No label comes from a renderer reply.
internal class GuestField(val role: Role, val label: String) {
    enum class Role { HEADING, TEXT, BUTTON }
}

internal class VisibleField(val field: GuestField, val state: State) {
    enum class State { SHOWN, DISABLED }
}

internal data class ViewKey(val display: UUID, val revision: Long)
internal class ExternalEvidence(val key: ViewKey, val text: String)

internal class GuestCatalog private constructor(private val fields: List<GuestField>) {
    companion object {
        // Reject an unsupported surface as a whole rather than silently dropping a row.
        private const val MAX_ROWS = 24
        private const val MAX_LABEL_BYTES = 96

        fun review(fields: List<GuestField>): GuestCatalog? {
            if (fields.size !in 1..MAX_ROWS) return null
            val copy = fields.toList()
            if (copy.distinct().size != copy.size) return null
            for (field in copy) {
                val label = field.label
                if (label.length > MAX_LABEL_BYTES || label.isBlank()) return null
                if (label.any { it.isISOControl() || it == '\u2028' || it == '\u2029' }) return null
                val bytes = label.toByteArray()
                if (bytes.size > MAX_LABEL_BYTES || bytes.toString(Charsets.UTF_8) != label) return null
            }
            return GuestCatalog(copy)
        }
    }

    fun snapshot(key: ViewKey, visible: Array<VisibleField>): SemanticSnapshot? {
        if (visible.size > fields.size) return null
        val rows = sortedMapOf<Int, String>()
        for ((index, row) in visible.withIndex()) {
            val field = row.field
            val handle = fields.indexOf(field) + 1
            if (handle == 0 || handle in rows) return null
            if (row.state == VisibleField.State.DISABLED && field.role != GuestField.Role.BUTTON) return null
            rows[handle] = "$handle\t$index\t${field.role}\t${row.state}\t${field.label}"
        }
        return SemanticSnapshot(key, rows)
    }
}

internal class SemanticSnapshot(val key: ViewKey, private val rows: Map<Int, String>) {
    fun matches(other: SemanticSnapshot?) = other != null && key == other.key && rows == other.rows

    fun row(handle: Int): ExternalEvidence? = rows[handle]?.let { ExternalEvidence(key, it) }

    fun encode(base: SemanticSnapshot?): ExternalEvidence {
        val body = buildString {
            if (base == null) {
                append("full ").append(key.display).append(' ').append(key.revision)
                for (row in rows.values) append('\n').append(row)
            } else {
                append("delta ").append(base.key.revision).append(' ').append(key.revision)
                for (id in base.rows.keys) if (id !in rows) append("\n-").append(id)
                for ((id, row) in rows) if (row != base.rows[id]) append('\n').append(row)
            }
        }
        return ExternalEvidence(key, body)
    }
}
