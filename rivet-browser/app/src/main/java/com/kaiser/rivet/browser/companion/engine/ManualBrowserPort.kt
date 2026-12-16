package com.kaiser.rivet.browser.companion.engine

import com.kaiser.rivet.browser.companion.BrowserAddressPolicy
import com.kaiser.rivet.browser.companion.control.BrowserPage
import java.util.UUID

internal class TabVisit(val tab: UUID)
internal class Load(val visit: TabVisit)

internal sealed interface Navigation {
    class Go(val target: BrowserAddressPolicy.Target) : Navigation
    enum class History : Navigation { BACK, FORWARD, RELOAD }
}

// Commands are local nonblocking handoffs. A closed tab must stop before another can open.
internal interface ManualBrowserPort {
    val available: Boolean
    val resident: Boolean get() = false
    fun cancelLoad(visit: TabVisit) {}
    fun openBlank(visit: TabVisit): Boolean
    fun release(visit: TabVisit): Boolean
    fun navigate(load: Load, command: Navigation): Boolean
    fun drainInput(completed: () -> Unit)
    fun freshPublicView(visit: TabVisit, completed: (BrowserPage?) -> Unit)
}

internal object UnavailableBrowser : ManualBrowserPort {
    override val available = false
    override fun openBlank(visit: TabVisit) = false
    override fun release(visit: TabVisit) = true
    override fun navigate(load: Load, command: Navigation) = false
    override fun drainInput(completed: () -> Unit) = completed()
    override fun freshPublicView(visit: TabVisit, completed: (BrowserPage?) -> Unit) = completed(null)
}
