package com.kaiser.rivet.browser

import android.app.Application
import com.kaiser.rivet.local.LocalModelManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Process-wide owner for the single browser session used by the foreground chat. */
object BrowserRuntime {
    @Volatile private var current: BrowserSession? = null
    private val projects = mutableMapOf<String, BrowserSession>()

    private var owner: Application? = null
    private lateinit var route: BrowserBackendRouter
    private var drivingLink: CompanionDrivingLink? = null

    @Synchronized
    internal fun companionLink(app: Application): CompanionDrivingLink {
        val existing = drivingLink
        if (existing != null) return existing
        return CompanionDrivingLink(app).also { drivingLink = it }
    }

    @Synchronized
    internal fun router(app: Application): BrowserBackendRouter {
        if (owner !== app) {
            drivingLink?.close()
            drivingLink = null
            current = null
            projects.clear()
            route = BrowserBackendRouter.forApp(app, CompanionBrowserClient(app), ::closeBuiltIn)
            owner = app
        }
        return route
    }

    private suspend fun closeBuiltIn(): Boolean {
        val sessions = synchronized(this) { listOfNotNull(current) + projects.values }
        if (sessions.any { it.state.value.agentRunActive }) return false
        sessions.forEach { session ->
            val state = session.state.value
            if (state.visible || state.rendererVisible || state.chatPage != null || state.pageReady)
                session.endSession()
        }
        return withTimeoutOrNull(4_000) {
            sessions.forEach { it.state.first { state -> !state.rendererVisible && !state.teardownRequested } }
            true
        } ?: false
    }

    @Synchronized
    fun forApp(app: Application, models: LocalModelManager?): BrowserSession {
        router(app)
        return current ?: BrowserSession(app, models).also { current = it }
    }

    /**
     * One session per project. Each session owns its URL, tabs, reader cache, and
     * renderer handshake; only the viewed project's session is attached to the UI.
     */
    fun forProject(app: Application, models: LocalModelManager?, key: String): BrowserSession {
        val identity = key.ifBlank { "unbound" }
        if (identity == "unbound") return forApp(app, models)
        synchronized(this) {
            router(app)
            projects[identity]?.let { return it }
            return BrowserSession(app, models)
                .also { it.bindProject(identity); projects[identity] = it }
        }
    }

    internal fun evictClosedProjects(open: Set<String>) {
        val closed = synchronized(this) {
            (projects.keys - open).mapNotNull(projects::remove)
        }
        closed.forEach(BrowserSession::dispose)
    }

    fun peek(): BrowserSession? = current
}
