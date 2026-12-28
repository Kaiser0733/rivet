package com.kaiser.rivet.browser.companion.control

import com.kaiser.rivet.browser.ipc.BrowserWire.State
import java.util.UUID

internal class BrowserControl(val statusOnly: Boolean = false) {
    private var binding: UUID? = null
    private var page: BrowserPage? = null

    @Synchronized
    fun state(): State = when {
        binding == null -> State.DETACHED
        statusOnly || page?.privacy != PageClass.PUBLIC -> State.PRIVATE
        else -> State.USER
    }

    fun manual(send: () -> Unit): Boolean {
        send()
        return true
    }

    @Synchronized
    fun attach(channel: UUID): Boolean {
        if (binding != null && binding != channel) return false
        binding = channel
        return true
    }

    @Synchronized
    fun disconnect(channel: UUID) {
        if (binding == channel) binding = null
    }

    @Synchronized
    fun observe(value: BrowserPage?) {
        page = value
    }

    @Synchronized
    fun currentPage(): BrowserPage? {
        val current = page ?: return null
        return current.takeIf { binding != null && it.privacy == PageClass.PUBLIC }
    }

    @Synchronized
    fun attachedChannel(): UUID? = binding
}
