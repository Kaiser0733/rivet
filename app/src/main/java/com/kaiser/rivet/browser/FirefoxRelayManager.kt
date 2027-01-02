package com.kaiser.rivet.browser

import android.app.Application
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Process-wide owner of the foreground relay service and its observable pairing state. */
internal object FirefoxRelayManager {
    private val lock = Any()
    private var server: FirefoxRelayServer? = null
    private var ownedBy: Application? = null
    private var activeUses = 0
    private val _state = MutableStateFlow(FirefoxRelayState())
    val state: StateFlow<FirefoxRelayState> = _state.asStateFlow()

    internal fun server(): FirefoxRelayServer? = synchronized(lock) { server }

    /** A browser tool call or the Browser settings pairing screen holds the relay awake. */
    internal fun beginUse(context: Context) {
        synchronized(lock) { activeUses++ }
        ensureStarted(context)
    }

    internal fun endUse() {
        synchronized(lock) { if (activeUses > 0) activeUses-- }
    }

    internal fun isInUse(): Boolean = synchronized(lock) { activeUses > 0 }

    internal fun ensureStarted(context: Context) {
        val app = context.applicationContext as? Application ?: return
        synchronized(lock) {
            ownedBy = app
            if (server != null) return
        }
        runCatching {
            val intent = Intent(app, FirefoxRelayService::class.java)
                .setAction(FirefoxRelayService.ACTION_START)
            if (android.os.Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent)
        }
    }

    internal fun stop(context: Context) {
        val app = context.applicationContext as? Application ?: return
        val current = synchronized(lock) {
            val value = server
            server = null
            activeUses = 0
            if (ownedBy === app) ownedBy = null
            value
        }
        current?.close()
        runCatching { app.stopService(Intent(app, FirefoxRelayService::class.java)) }
        _state.value = FirefoxRelayState()
    }

    internal fun attached(app: Application, value: FirefoxRelayServer) {
        synchronized(lock) {
            ownedBy = app
            server = value
        }
        _state.value = value.refreshState()
    }

    /** Only accept ordered state from the currently attached server instance. */
    internal fun published(source: FirefoxRelayServer, value: FirefoxRelayState) {
        synchronized(lock) {
            if (server !== source) return
            if (value.revision < _state.value.revision) return
            _state.value = value
        }
    }

    internal fun detached(app: Application, value: FirefoxRelayServer) {
        synchronized(lock) {
            if (server === value) server = null
            if (ownedBy === app && server == null) ownedBy = null
        }
        if (server == null) _state.value = FirefoxRelayState()
    }
}
