package com.kaiser.rivet.browser

/** Agent visual activity shared by the chat card and sidebar browser button. */
object BrowserVisualPolicy {
    fun visualActive(agentRunActive: Boolean, agentRendererUse: Boolean,
                     rendererAlive: Boolean): Boolean =
        agentRunActive && agentRendererUse && rendererAlive

    fun cardVisible(agentRunActive: Boolean, agentVisualActive: Boolean,
                    watchVisible: Boolean, screenVisible: Boolean): Boolean =
        agentRunActive && agentVisualActive && watchVisible && !screenVisible
}
