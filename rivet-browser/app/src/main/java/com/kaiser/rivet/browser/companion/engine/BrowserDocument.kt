package com.kaiser.rivet.browser.companion.engine

import com.kaiser.rivet.browser.companion.BrowserAddressPolicy
import com.kaiser.rivet.browser.companion.ManualBrowser
import com.kaiser.rivet.browser.companion.ManualBrowser.Notice
import com.kaiser.rivet.browser.companion.control.BrowserPage
import com.kaiser.rivet.browser.companion.control.PageClass
import com.kaiser.rivet.browser.companion.engine.Navigation.History
import java.util.UUID

// Session-bound reducer. A start URL alone never identifies the visible document.
internal class BrowserDocument(
    private val browser: ManualBrowser,
    private val visit: TabVisit
) {
    private var load: Load? = null
    private var started = false
    private var committed: BrowserAddressPolicy.Target? = null
    private var rawUri: String? = null
    private var documentId = UUID.randomUUID()
    private var revision = 0L
    private val history = mutableSetOf(History.RELOAD)
    private val active get() = visit === browser.live && browser.sessionActive
    val pending get() = active && load != null

    fun begin(command: Load) {
        if (active && command.visit === visit) {
            load = command
            started = false
            committed = null
            rawUri = null
            documentId = UUID.randomUUID()
        }
    }

    fun start(uri: String? = null) {
        if (!active) return
        if (load == null) load = browser.transition(visit)
        started = true
        committed = null
        if (uri != null) rawUri = uri
    }

    fun location(uri: String?): Boolean {
        if (!active) return false
        rawUri = uri
        val site = BrowserAddressPolicy.web(uri) ?: return false
        committed = site
        browser.noteLocation(visit, site)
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
        if (started) finish(success)
    }

    private fun page(kind: PageClass, site: BrowserAddressPolicy.Target? = null) = BrowserPage(
        tab = browser.slot,
        document = documentId,
        revision = ++revision,
        scope = site?.let { UUID.nameUUIDFromBytes(it.origin.toByteArray()) } ?: visit.tab,
        privacy = kind,
    )

    fun finish(success: Boolean, error: Notice = Notice.FAILED) {
        val current = load ?: return
        load = null
        started = false
        val committedNow = committed
        committed = null
        if (browser.personalOnly) {
            browser.personal(current, committedNow.takeIf { success }, history, error)
            return
        }
        val site = committedNow.takeIf { success }
        when {
            site != null -> browser.settled(current, page(PageClass.PUBLIC, site), site, history)
            rawUri != null && BrowserAddressPolicy.web(rawUri) == null ->
                browser.settled(current, page(PageClass.PRIVATE), null, emptySet())
            else -> browser.settled(current, null, null, history, error)
        }
    }

    fun refuse(reason: Notice) {
        if (pending) finish(false, reason) else if (active) browser.blocked(visit, reason)
    }
}
