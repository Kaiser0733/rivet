package com.kaiser.rivet.browser.companion

import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.control.BrowserPage
import com.kaiser.rivet.browser.companion.control.PageClass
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
        READY, UNAVAILABLE, RESTORE, BUSY, FAILED, INVALID, FULL, PRIVATE, PRESSURE, HELD,
        BLOCKED, POPUP, REPOST, LOST, CANCELLED, DENIED, FILE_LIMIT
    }

    private val tabs = BrowserTabs(port, restored)
    private var current: Load? = null
    private var history = emptySet<History>()
    var loading = false
        private set
    var foreground = false
        private set
    private var media = false
    private var downloading = false
    private var agentWorking = false
    private enum class OffReason { Idle, Pressure, Explicit }
    private class OffFence(val reason: OffReason)
    private var offFence: OffFence? = null

    var changed: () -> Unit = {}
    var onShutdown: () -> Unit = {}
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
    val manual get() = offFence == null && port.available
    val personalOnly get() = control.statusOnly
    val agentAvailable get() = !personalOnly && manual && notice != Notice.PRIVATE
    val sessionActive get() = offFence == null && port.available
    val needsRestart get() = !port.available && port.resident
    val closing get() = offFence != null

    fun layout() = tabs.layout()
    fun can(action: History) = manual && action in history

    fun go(text: String) {
        if (!manual || text.isBlank()) return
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
        if (visit !== tabs.live || !sessionActive) return null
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
        control.observe(valid)
        notifyChanged()
    }

    fun noteLocation(visit: TabVisit, target: BrowserAddressPolicy.Target?) {
        if (visit !== tabs.live || target == null) return
        address = target.address
        origin = target.origin
    }

    fun titleChanged(visit: TabVisit, value: String?) {
        if (visit !== tabs.live || !sessionActive) return
        title = value
        notifyChanged()
    }

    fun agentGo(text: String, newTab: Boolean = false): Boolean {
        if (!agentAvailable || text.isBlank()) return false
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
        if (!agentAvailable) return false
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
        if (!agentAvailable) return
        port.cancelLoad(load.visit)
        forgetView()
        show(Notice.CANCELLED)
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
        control.observe(null)
        show(if (site == null) why else Notice.PRIVATE)
    }

    fun historyChanged(visit: TabVisit, safe: Set<History>) {
        if (visit !== tabs.live || address == null || loading) return
        history = safe.toSet()
        notifyChanged()
    }

    fun discardForMemory() {
        if (!foreground || live == null) return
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
        if (visit === tabs.live) show(reason)
    }

    fun add() = changeTab { tabs.add() }
    fun close() = changeTab { tabs.close() }
    fun select(index: Int) = changeTab { tabs.select(index) }

    private fun changeTab(operation: () -> BrowserTabs.Result) {
        if (!manual) return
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
    }

    fun off(pressure: Boolean = false) {
        if (pressure && !foreground) {
            deferBackgroundOff(OffReason.Pressure)
            return
        }
        beginOff(if (pressure) OffReason.Pressure else OffReason.Explicit)
    }

    private fun beginOff(reason: OffReason) {
        if (offFence != null) return
        val fence = OffFence(reason)
        offFence = fence
        if (reason == OffReason.Pressure) notice = Notice.PRESSURE
        notifyChanged()
        port.drainInput {
            if (offFence !== fence) return@drainInput
            releaseForShutdown()
        }
    }

    private fun releaseForShutdown() {
        forgetView()
        if (!tabs.release()) notice = Notice.HELD
        notifyChanged()
        onShutdown()
    }

    fun activity(visible: Boolean) {
        foreground = visible
        if (visible && offFence?.reason != OffReason.Explicit) offFence = null
        notifyChanged()
    }

    fun playing(value: Boolean) = busy(value, downloading)
    fun transferring(value: Boolean) = busy(media, value)

    fun busy(playing: Boolean, activeDownload: Boolean) {
        media = playing
        downloading = activeDownload
        notifyChanged()
    }

    fun agentWorking(value: Boolean) {
        if (agentWorking == value) return
        agentWorking = value
        notifyChanged()
    }

    fun remaining(): Long? {
        if (agentWorking || offFence != null || (tabs.live == null && !port.resident)) return null
        return idle.remaining(foreground, loading, media, downloading)
    }

    fun checkIdle() {
        if (remaining() != 0L) return notifyChanged()
        deferBackgroundOff(OffReason.Idle)
    }

    private fun deferBackgroundOff(reason: OffReason) {
        val active = offFence
        if (active != null && (active.reason == reason || active.reason == OffReason.Pressure ||
                active.reason == OffReason.Explicit)) return
        val fence = OffFence(reason)
        offFence = fence
        notifyChanged()
        port.drainInput {
            if (offFence !== fence) return@drainInput
            offFence = null
            // Android may promote an opening task before delivering onStart.
            if (foreground || visibleToAndroid()) {
                idle.cancelDeadline()
                return@drainInput notifyChanged()
            }
            val pressure = reason == OffReason.Pressure
            if (!pressure && remaining() != 0L) return@drainInput notifyChanged()
            offFence = fence
            if (pressure) notice = Notice.PRESSURE
            releaseForShutdown()
        }
    }

    private fun show(reason: Notice) {
        notice = reason
        notifyChanged()
    }
}
