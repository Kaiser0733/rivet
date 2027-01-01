package com.kaiser.rivet.browser

import kotlinx.coroutines.delay

/**
 * Keeps agent-driven Firefox actions at a human-ish pace and caps sustained action
 * bursts per session. Read-only tools and screenshots do not go through this pacer.
 */
internal class FirefoxRelayPacer(
    private val minGapMs: Long = 350L,
    private val windowMs: Long = 60_000L,
    private val maxActionsPerWindow: Int = 60,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val jitterMs: () -> Long = { (0L..150L).random() },
) {
    private var lastActionAt = 0L
    private val actionTimes = ArrayDeque<Long>()

    suspend fun beforeAction() {
        val now = clock()
        while (actionTimes.isNotEmpty() && now - actionTimes.first() >= windowMs) actionTimes.removeFirst()
        if (actionTimes.size >= maxActionsPerWindow) {
            throw BrowserFailure("browser_rate_limited",
                "Too many browser actions in a short time. Pause and let the page settle, or ask the user before continuing.")
        }
        val wait = (lastActionAt + minGapMs + jitterMs() - now).coerceAtLeast(0L)
        if (wait > 0L) sleep(wait)
        val stamp = clock()
        lastActionAt = stamp
        actionTimes.addLast(stamp)
    }
}
