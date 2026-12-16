package com.kaiser.rivet.runtime

// Android's non-interactive mksh aliases history to a disabled fc. Run controls
// inside the approved shell so pipelines, command -v and && keep shell semantics.
internal fun shellControls(state: ProjectShell.State?, names: List<String>): String {
    val records = state?.history?.joinToString("\n") ?: "No saved history for this one-off command."
    val message = if (state == null) "No saved state for this one-off command." else "Shell reset. Session off."
    val unset = if (names.isEmpty()) "" else "unset " + names.joinToString(" ")
    return """
        _rivet_change=
        _rivet_records='$records'
        _rivet_history() {
            case "${'$'}{1-}" in
                '') if [ -n "${'$'}_rivet_records" ]; then command -p printf '%s\n' "${'$'}_rivet_records"; fi ;;
                -c) _rivet_records=; [ "${'$'}_rivet_change" = reset ] || _rivet_change=clear ;;
                *[!0-9]*) return 2 ;;
                *) _rivet_history | command -p tail -n "${'$'}1" ;;
            esac
        }
        _rivet_reset() {
            [ "${'$'}#" -eq 0 ] || return 2
            command cd "${'$'}RIVET_WORKSPACE" || return 1
            $unset
            _rivet_change=reset
            _rivet_records=
            command -p printf '%s\n' '$message'
        }
        _rivet_session() {
            command -p printf '%s\n' 'Run rivet-session alone in a project chat.' >&2
            return 2
        }
        alias history=_rivet_history rivet-reset=_rivet_reset rivet-session=_rivet_session
    """.trimIndent() + "\n"
}
