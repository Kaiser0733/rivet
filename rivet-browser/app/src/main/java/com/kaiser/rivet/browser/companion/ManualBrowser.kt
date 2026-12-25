package com.kaiser.rivet.browser.companion

import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.control.BrowserControl.Owner
import com.kaiser.rivet.browser.companion.control.BrowserLease
import com.kaiser.rivet.browser.companion.control.BrowserPage
import com.kaiser.rivet.browser.companion.control.PageClass
import com.kaiser.rivet.browser.companion.control.Revocation
import com.kaiser.rivet.browser.companion.engine.BrowserIdleController
import com.kaiser.rivet.browser.companion.engine.BrowserProfileStore
import com.kaiser.rivet.browser.companion.engine.BrowserTabs
import com.kaiser.rivet.browser.companion.engine.Load
import com.kaiser.rivet.browser.companion.engine.ManualBrowserPort
import com.kaiser.rivet.browser.companion.engine.Navigation
import com.kaiser.rivet.browser.companion.engine.Navigation.History
import com.kaiser.rivet.browser.companion.engine.TabVisit

internal class ManualBrowser(
    private val control: BrowserControl,
    private val port: ManualBrowserPort,
    restored: BrowserProfileStore.Layout? = null,
    private val idle: BrowserIdleController = BrowserIdleController(),
    private val visibleToAndroid: () -> Boolean = { false }
) {
    enum class Notice {
        READY, UNAVAILABLE, RESTORE, BUSY, FAILED, INVALID, FULL, STOPPED, PRIVATE, PRESSURE, HELD,
        BLOCKED, POPUP, REPOST, LOST, CANCELLED, DENIED, FILE_LIMIT
    }

    private val tabs = BrowserTabs(port, restored)
    private var current: Load? = null
    private var history = emptySet<History>()
    var loading = false
        private set
    var foreground = true
        private set
    private var media = false
    private var downloading = false
    private enum class OffReason { Idle, Pressure }
    private class OffFence(val reason: OffReason)
    private var offFence: OffFence? = null

    var changed: () -> Unit = {}
    private val observers = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    fun addObserver(observer: () -> Unit) {
        observers.addIfAbsent(observer)
    }

    fun removeObserver(observer: () -> Unit) {
        observers.remove(observer)
    }

    private fun notifyChanged() {
        changed()
        for (observer in observers) observer()
    }
    var origin: String? = null
        private set
    var address: String? = null
        private set
    var title: String? = null
        private set
    val parkedHome get() = tabs.home
    val live get() = tabs.live

    var notice = when {
        !port.available -> Notice.UNAVAILABLE
        restored != null -> Notice.RESTORE
        else -> Notice.READY
    }
        private set

    val slot get() = tabs.current
    val selected get() = tabs.selected
    val count get() = tabs.count
    val chrome get() = control.chrome(tabs.current)
    val manual get() = offFence == null && port.available && control.humanInputAllowed()
    val personalOnly get() = control.statusOnly
    val agentDriving get() = chrome.owner == Owner.AGENT
    val sessionActive get() = chrome.owner != Owner.OFF && offFence == null

    fun publicViewFor(visit: TabVisit): BrowserPage? =
        control.currentPage()?.takeIf { tabs.live === visit && it.tab == tabs.current }

    fun noteLocation(visit: TabVisit, target: BrowserAddressPolicy.Target?) {
        if (visit !== tabs.live || target == null) return
        address = target.address
        origin = target.origin
    }
    val needsRestart get() = !port.available && port.resident && control.humanInputAllowed()
    val closing get() = chrome.owner == Owner.OFF && tabs.live != null

    fun layout() = tabs.layout()
    fun can(action: History) = manual && !loading && !chrome.checkResult && action in history

    fun go(text: String) {
        if (!manual || loading || text.isBlank()) return
        val target = BrowserAddressPolicy.commit(text) ?: return show(Notice.INVALID)
        begin(Navigation.Go(target))
    }

    fun cancelLoad() {
        val load = current ?: return
        if (!manual) return
        port.cancelLoad(load.visit)
        forgetView()
        show(if (tabs.release()) Notice.CANCELLED else Notice.HELD)
    }

    fun history(action: History): Boolean {
        if (!can(action)) return false
        begin(action)
        return true
    }

    private fun begin(command: Navigation) {
        control.manual {
            if (command is History && !can(command)) return@manual
            val visit = tabs.activate() ?: return@manual show(Notice.UNAVAILABLE)
            tabs.rememberHome(visit, null)
            forgetView()
            val load = Load(visit)
            current = load
            loading = true
            notice = Notice.BUSY
            if (!tabs.begin(load, command) && current === load) {
                current = null
                loading = false
                notice = Notice.FAILED
            }
        }
        notifyChanged()
    }

    fun transition(visit: TabVisit): Load? {
        if (visit !== tabs.live || chrome.owner == Owner.OFF) return null
        tabs.rememberHome(visit, null)
        forgetView()
        val load = Load(visit)
        current = load
        loading = true
        show(Notice.BUSY)
        return load
    }

    // Only a settled, current public view can supply a local origin or history controls.
    fun settled(load: Load, page: BrowserPage?, site: BrowserAddressPolicy.Target?, safe: Set<History>,
                fallbackNotice: Notice = Notice.FAILED) {
        if (load !== current || load.visit !== tabs.live) return
        current = null
        loading = false
        val valid = page?.takeIf { it.tab == tabs.current }
        val public = valid?.privacy == PageClass.PUBLIC && site != null
        history = if (public) safe.toSet() else emptySet()
        origin = if (public) site?.origin else null
        address = if (public) site?.address else null
        notice = when {
            valid == null -> fallbackNotice
            !public -> Notice.PRIVATE
            else -> Notice.READY
        }
        control.observe(valid)?.let(::drain)
        notifyChanged()
    }

    fun titleChanged(visit: TabVisit, value: String?) {
        if (visit !== tabs.live || chrome.owner == Owner.OFF) return
        title = value
        notifyChanged()
    }

    fun agentGo(text: String, newTab: Boolean = false): Boolean {
        if (!agentDriving || offFence != null || !port.available || text.isBlank()) return false
        val target = BrowserAddressPolicy.commit(text) ?: run { show(Notice.INVALID); return false }
        if (newTab) {
            val added = tabs.add()
            if (added != BrowserTabs.Result.CHANGED && added != BrowserTabs.Result.SAME) {
                show(if (added == BrowserTabs.Result.FULL) Notice.FULL else Notice.HELD)
                return false
            }
        }
        val visit = tabs.live ?: tabs.activate() ?: run { show(Notice.UNAVAILABLE); return false }
        if (loading) port.cancelLoad(visit)
        tabs.rememberHome(visit, null)
        forgetView()
        val load = Load(visit)
        current = load
        loading = true
        notice = Notice.BUSY
        val ok = tabs.begin(load, Navigation.Go(target))
        if (!ok && current === load) {
            current = null
            loading = false
            notice = Notice.FAILED
        }
        notifyChanged()
        return ok
    }

    fun agentHistory(action: History): Boolean {
        if (!agentDriving || offFence != null || loading) return false
        if (action != History.RELOAD && action !in history) return false
        val visit = tabs.live ?: return false
        forgetView()
        val load = Load(visit)
        current = load
        loading = true
        notice = Notice.BUSY
        if (!tabs.begin(load, action)) {
            current = null
            loading = false
            notice = Notice.FAILED
            notifyChanged()
            return false
        }
        notifyChanged()
        return true
    }

    fun agentCancelLoad() {
        val load = current ?: return
        if (!agentDriving) return
        port.cancelLoad(load.visit)
        forgetView()
        show(Notice.CANCELLED)
    }

    fun agentEndTask() {
        if (chrome.owner != Owner.AGENT) return
        control.revoke(stop = true)?.let(::drain)
    }

    // Personal chrome is local. Even a public-looking URL can carry an existing login.
    fun personal(load: Load, site: BrowserAddressPolicy.Target?, safe: Set<History>, why: Notice = Notice.FAILED) {
        if (current !== load || load.visit !== tabs.live || !manual) return
        current = null
        loading = false
        address = site?.address
        origin = site?.origin
        history = if (site != null) safe.toSet() else emptySet()
        // Park the site, not its path, and never offer a callback or search as a retry.
        val home = site?.takeUnless { '?' in it.address || '#' in it.address }?.origin
        tabs.rememberHome(load.visit, home)
        control.observe(null)?.let(::drain)
        show(if (site == null) why else Notice.PRIVATE)
    }

    fun historyChanged(visit: TabVisit, safe: Set<History>) {
        if (visit !== tabs.live || address == null || !manual || loading) return
        history = safe.toSet()
        notifyChanged()
    }

    fun discardForMemory() {
        if (!foreground || chrome.owner != Owner.USER || live == null) return
        // Invalidate the current load before disposal, including late progress callbacks.
        forgetView()
        show(if (tabs.release()) Notice.PRESSURE else Notice.HELD)
    }

    fun rendererLost(visit: TabVisit) {
        if (visit !== tabs.live) return
        forgetView()
        show(if (tabs.release()) Notice.LOST else Notice.HELD)
    }

    fun blocked(visit: TabVisit, reason: Notice) {
        if (visit === tabs.live && (manual || agentDriving)) show(reason)
    }

    fun add() = changeTab { tabs.add() }
    fun close() = changeTab { tabs.close() }
    fun select(index: Int) = changeTab { tabs.select(index) }

    private fun changeTab(operation: () -> BrowserTabs.Result) {
        if (!manual && !agentDriving) return
        control.manual {
            when (operation()) {
                BrowserTabs.Result.SAME -> return@manual
                BrowserTabs.Result.FULL -> notice = Notice.FULL
                BrowserTabs.Result.HELD -> notice = Notice.HELD
                BrowserTabs.Result.CHANGED -> {
                    forgetView()
                    notice = if (tabs.unavailable) Notice.RESTORE else Notice.READY
                }
            }
        }
        notifyChanged()
    }

    private fun forgetView() {
        current = null
        origin = null
        address = null
        title = null
        history = emptySet()
        loading = false
        media = false
        control.observe(null)?.let(::drain)
    }

    fun take() {
        if (chrome.owner == Owner.AGENT || chrome.owner == Owner.HAND_BACK) control.revoke()?.let(::drain)
    }

    fun stop() {
        if (chrome.paused) control.revoke(stop = true)?.let {
            notice = Notice.STOPPED
            drain(it)
        }
    }

    fun handBack() {
        val live = tabs.live ?: return
        val request = control.resume(live.tab) ?: return
        notifyChanged()
        port.freshPublicView(live) { observation ->
            control.fullSnapshot(request, observation)
            notifyChanged()
        }
    }

    fun drainRevocation(ticket: Revocation) = drain(ticket)

    private fun drain(ticket: Revocation) {
        notifyChanged()
        port.drainInput { finishFence(ticket) }
    }

    private fun finishFence(ticket: Revocation) {
        if (!control.fenced(ticket)) return
        if (ticket.turnOff) {
            forgetView()
            if (!tabs.release()) notice = Notice.BUSY
        }
        notifyChanged()
    }

    fun off(pressure: Boolean = false) {
        if (pressure && !foreground && chrome.owner == Owner.USER) {
            deferBackgroundOff(OffReason.Pressure)
            return
        }
        offFence = null
        if (pressure) notice = Notice.PRESSURE
        control.revoke(turnOff = true)?.let(::drain)
    }

    fun activity(visible: Boolean) {
        foreground = visible
        if (visible) offFence = null
        notifyChanged()
    }

    fun playing(value: Boolean) = busy(value, downloading)
    fun transferring(value: Boolean) = busy(media, value)

    fun busy(playing: Boolean, activeDownload: Boolean) {
        media = playing
        downloading = activeDownload
        notifyChanged()
    }

    fun requestIdle(lease: BrowserLease, minutes: Int): Boolean {
        val request = lease.request
        if (control.current(request.binding, request.task, lease.token, lease.row) !== lease) return false
        return idle.requestNext(minutes)
    }

    fun remaining(): Long? {
        if (offFence != null || chrome.owner == Owner.OFF || (tabs.live == null && !port.resident)) return null
        return idle.remaining(foreground, chrome.owner != Owner.USER, loading, media, downloading)
    }

    fun checkIdle() {
        if (remaining() != 0L) return notifyChanged()
        deferBackgroundOff(OffReason.Idle)
    }

    private fun deferBackgroundOff(reason: OffReason) {
        if (offFence?.reason == reason || offFence?.reason == OffReason.Pressure) return
        val ticket = OffFence(reason)
        offFence = ticket
        notifyChanged()
        port.drainInput {
            if (offFence !== ticket) return@drainInput
            offFence = null
            // Android may promote an opening task before delivering onStart.
            if (foreground || visibleToAndroid()) {
                idle.cancelDeadline()
                return@drainInput notifyChanged()
            }
            val pressure = reason == OffReason.Pressure
            if (!pressure && remaining() != 0L) return@drainInput notifyChanged()
            if (pressure) notice = Notice.PRESSURE
            control.revoke(turnOff = true)?.let(::finishFence) ?: notifyChanged()
        }
    }

    private fun show(reason: Notice) {
        notice = reason
        notifyChanged()
    }
}
