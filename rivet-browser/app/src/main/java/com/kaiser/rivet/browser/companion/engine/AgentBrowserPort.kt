package com.kaiser.rivet.browser.companion.engine

data class AgentShot(val width: Int, val height: Int, val base64Webp: String)

/** Main-thread async page primitives backed by the live Gecko session. */
internal interface AgentBrowserPort {
    fun evalJs(script: String, mainWorld: Boolean = false, completed: (String?) -> Unit)
    fun keyEvent(keyCode: Int, metaState: Int, action: String, holdMs: Int, completed: (Boolean) -> Unit)
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, completed: (Boolean) -> Unit)
    fun screenshot(maxWidth: Int, completed: (AgentShot?) -> Unit)
    fun clearSiteData(completed: (Boolean) -> Unit)
    fun viewportSize(): Pair<Int, Int>
}
