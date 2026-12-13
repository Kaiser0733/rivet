package com.kaiser.rivet.browser.companion.engine

import com.kaiser.rivet.browser.companion.BrowserAddressPolicy
import com.kaiser.rivet.browser.companion.ManualBrowser
import com.kaiser.rivet.browser.companion.ManualBrowser.Notice
import com.kaiser.rivet.browser.companion.engine.Navigation.History

// Session-bound reducer. A start URL alone never identifies the visible document.
internal class BrowserDocument(
    private val browser: ManualBrowser,
    private val visit: TabVisit
) {
    private var load: Load? = null
    private var started = false
    private var committed: BrowserAddressPolicy.Target? = null
    private val history = mutableSetOf(History.RELOAD)
    private val active get() = visit === browser.live && browser.manual
    val pending get() = active && load != null

    fun begin(command: Load) {
        if (active && command.visit === visit) {
            load = command
            started = false
            committed = null
        }
    }

    fun start() {
        if (!active) return
        if (load == null) load = browser.transition(visit)
        started = true
        committed = null
    }

    fun location(uri: String?): Boolean {
        if (!active) return false
        val site = BrowserAddressPolicy.web(uri) ?: return false
        committed = site
        if (!started) {
            // Fragment changes and history traversal can commit without a progress event.
            if (load == null) load = browser.transition(visit)
            finish(true)
        }
        return true
    }

    fun changed(action: History, enabled: Boolean) {
        if (!active) return
        if (enabled) history.add(action) else history.remove(action)
        browser.historyChanged(visit, history)
    }

    fun stop(success: Boolean) {
        // Opening a fresh session can yield a blank-page stop before the first requested start.
        if (started) finish(success)
    }

    fun finish(success: Boolean, error: Notice = Notice.FAILED) {
        val current = load ?: return
        load = null
        started = false
        if (active) browser.personal(current, committed.takeIf { success }, history, error)
        committed = null
    }

    fun refuse(reason: Notice) {
        if (pending) finish(false, reason) else if (active) browser.blocked(visit, reason)
    }
}
