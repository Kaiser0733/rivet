package com.kaiser.rivet.ui.chess

import com.kaiser.rivet.chess.ChessAccount
import com.kaiser.rivet.chess.Opponent
import com.kaiser.rivet.ui.chat.displayModelName
import java.util.Locale

private val alias = Regex("[\\p{L}\\p{M}\\p{N} _+.:@-]{1,50}")
private val opaque = Regex("(?i)(?:^| )(?:(?:sk|pk|rk|api)[-_][a-z0-9_-]{6,}|bearer |[a-f0-9]{12,}|[a-z0-9]{24,})(?: |$)")
private val domain = Regex("(?i)\\b[a-z0-9-]+\\.(?:com|net|org|ai|io|app|dev|local|cloud|in|co)(?:\\b|$)")

private fun safeAlias(label: String, fallback: String): String = label.trim()
    .takeIf { alias.matches(it) && !opaque.containsMatchIn(it) && !domain.containsMatchIn(it) }
    ?: fallback

// The API label binds the saved route. Only its user-chosen name can be displayed.
private fun accountTitle(label: String) = safeAlias(
    label.substringBeforeLast(" · ").substringBeforeLast(" · "), "Saved API"
)

private fun modelTitle(model: String) = safeAlias(displayModelName(model), "Saved model").replaceFirstChar {
    if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
}

private fun distinctTitles(titles: List<String>): List<String> {
    val groups = titles.groupingBy { it.lowercase(Locale.ROOT) }.eachCount()
    val issued = mutableMapOf<String, Int>()
    return titles.map { name ->
        val key = name.lowercase(Locale.ROOT)
        if (groups.getValue(key) == 1) name
        else "$name · ${issued.merge(key, 1, Int::plus)}"
    }
}

internal fun chessAccountTitles(accounts: List<ChessAccount>) = distinctTitles(accounts.map { accountTitle(it.label) })

internal fun chessModelTitles(ids: List<String>) = distinctTitles(ids.map(::modelTitle))

internal fun chessOpponentTitle(opponent: Opponent, accounts: List<ChessAccount>): Pair<String, String> {
    val index = accounts.indexOfFirst {
        it.pin.providerId == opponent.route.providerId && it.pin.transportFingerprint == opponent.route.transportFingerprint
    }
    val provider = chessAccountTitles(accounts).getOrNull(index) ?: accountTitle(opponent.label)
    val ids = accounts.getOrNull(index)?.models.orEmpty()
    val model = chessModelTitles(ids).getOrNull(ids.indexOf(opponent.route.modelId)) ?: modelTitle(opponent.route.modelId)
    return model to provider
}
