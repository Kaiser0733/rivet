package com.kaiser.rivet.browser.ipc

import java.util.UUID

internal object BrowserWire {
    const val VERSION = 1
    const val STATUS_ONLY = 1
    const val DRIVING = 2
    const val FEATURES = STATUS_ONLY or DRIVING
    const val MAX_BYTES = 1024
    const val MAX_COMMAND_BYTES = 128 * 1024
    const val MAX_REPLY_BYTES = 768 * 1024
    const val MAX_BODY_CHARS = 300_000

    fun compatible(version: Int, features: Int) =
        version == VERSION && (features == STATUS_ONLY || features == FEATURES)

    enum class State(val code: Int) {
        DETACHED(0), USER(1), WATCH(2), PAUSED(3), PRIVATE(4), CHECK_RESULT(5)
    }

    class Channel(val id: UUID = UUID.randomUUID()) {
        private var last = 0L

        fun accept(channel: UUID, sequence: Long): Boolean {
            if (channel != id || sequence <= 0 || sequence != last + 1) return false
            last = sequence
            return true
        }
    }
}
