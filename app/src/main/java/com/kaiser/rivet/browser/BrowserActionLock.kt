package com.kaiser.rivet.browser

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

internal class BrowserActionLock(private val backend: BrowserBackendRouter? = null) {
    private val mutex = Mutex()

    suspend inline fun <T> withLock(action: () -> T): T {
        val owner = Any()
        backend?.enter()
        try {
            withTimeoutOrNull(5_000) { mutex.lock(owner); true }
                ?: throw BrowserFailure("browser_busy", "Another browser action is still running after 5s. Try again when it finishes.")
            return action()
        } finally {
            if (mutex.holdsLock(owner)) mutex.unlock(owner)
            backend?.leave()
        }
    }
}
