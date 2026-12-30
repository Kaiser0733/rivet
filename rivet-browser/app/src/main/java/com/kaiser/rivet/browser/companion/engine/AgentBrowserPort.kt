package com.kaiser.rivet.browser.companion.engine

data class AgentShot(val width: Int, val height: Int, val base64Webp: String)

sealed class EvalOutcome {
    class Value(val text: String?) : EvalOutcome()
    class Failed(val code: String, val detail: String) : EvalOutcome()
}

/** Main-thread async page primitives backed by the live Gecko session. */
internal interface AgentBrowserPort {
    fun evalJs(script: String, mainWorld: Boolean = false, completed: (String?) -> Unit)
    fun evalJsOutcome(script: String, mainWorld: Boolean = false, completed: (EvalOutcome) -> Unit) {
        evalJs(script, mainWorld) { raw ->
            if (raw == null) completed(EvalOutcome.Failed("browser_eval_failed", "The page script didn't finish in Rivet Browser."))
            else completed(EvalOutcome.Value(raw))
        }
    }
    fun probeBridge(completed: (Boolean, String?) -> Unit) {
        evalJsOutcome("(function(){return 'rivet_ok'})()", false) { outcome ->
            when (outcome) {
                is EvalOutcome.Value -> completed(true, null)
                is EvalOutcome.Failed -> completed(false, outcome.detail)
            }
        }
    }
    fun respawnRenderer(completed: (Boolean) -> Unit) = completed(false)
    fun keyEvent(keyCode: Int, metaState: Int, action: String, holdMs: Int, completed: (Boolean) -> Unit)
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, completed: (Boolean) -> Unit)
    fun screenshot(maxWidth: Int, completed: (AgentShot?) -> Unit)
    fun clearSiteData(completed: (Boolean) -> Unit)
    fun viewportSize(): Pair<Int, Int>
}
