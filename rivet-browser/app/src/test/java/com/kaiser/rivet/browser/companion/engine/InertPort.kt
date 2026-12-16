package com.kaiser.rivet.browser.companion.engine

import com.kaiser.rivet.browser.companion.control.BrowserPage

internal class InertPort : ManualBrowserPort {
    override val available = true
    var active: TabVisit? = null
    var rejectRelease = false
    var rejectNavigation = false
    var opened = 0
    var released = 0
    val requests = mutableListOf<Navigation>()
    lateinit var load: Load
    val barriers = mutableListOf<() -> Unit>()
    val snapshots = mutableListOf<(BrowserPage?) -> Unit>()

    override fun openBlank(visit: TabVisit): Boolean {
        check(active == null)
        active = visit
        opened++
        return true
    }

    override fun release(visit: TabVisit): Boolean {
        check(active === visit)
        if (rejectRelease) return false
        active = null
        released++
        return true
    }

    override fun navigate(load: Load, command: Navigation): Boolean {
        check(load.visit === active)
        this.load = load
        requests.add(command)
        return !rejectNavigation
    }

    override fun drainInput(completed: () -> Unit) {
        barriers.add(completed)
    }

    override fun freshPublicView(visit: TabVisit, completed: (BrowserPage?) -> Unit) {
        check(visit === active)
        snapshots.add(completed)
    }
}
