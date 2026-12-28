package com.kaiser.rivet.browser

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Process
import com.kaiser.rivet.browser.ipc.BRIDGE
import com.kaiser.rivet.browser.ipc.BROWSER
import com.kaiser.rivet.browser.ipc.BrowserPeerIdentity
import com.kaiser.rivet.browser.ipc.IRivetBrowser
import com.kaiser.rivet.browser.ipc.RIVET
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Platform edges that verify and bind Rivet Browser. Injectable for JVM tests. */
internal interface CompanionPlatform {
    val bridge: ComponentName
    fun verify(): BrowserLink
    fun bind(connection: ServiceConnection, autoCreate: Boolean): Boolean
    fun unbind(connection: ServiceConnection)
    fun isPeer(uid: Int): Boolean
    suspend fun probeRunning(): Boolean
}

internal class AndroidCompanionPlatform(private val app: Application) : CompanionPlatform {
    override val bridge = ComponentName(BROWSER, BRIDGE)

    override fun verify(): BrowserLink = verifyCompanionPackage(app)

    override fun bind(connection: ServiceConnection, autoCreate: Boolean): Boolean = try {
        app.bindService(
            Intent().setComponent(bridge),
            connection,
            if (autoCreate) Context.BIND_AUTO_CREATE else 0,
        )
    } catch (_: RuntimeException) {
        false
    }

    override fun unbind(connection: ServiceConnection) {
        runCatching { app.unbindService(connection) }
    }

    override fun isPeer(uid: Int): Boolean {
        val pair = BrowserPeerIdentity.onDevice(app) ?: return false
        return pair.accepts(uid, Process.myUid(), RIVET)
    }

    // Flags=0 only delivers onServiceConnected when the companion process is already alive.
    override suspend fun probeRunning(): Boolean = withContext(Dispatchers.Main.immediate) {
        val reply = CompletableDeferred<Boolean>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                if (IRivetBrowser.Stub.asInterface(service) != null && !reply.isCompleted) {
                    reply.complete(true)
                }
            }

            override fun onServiceDisconnected(name: ComponentName) {}

            override fun onBindingDied(name: ComponentName) {}

            override fun onNullBinding(name: ComponentName) {
                if (!reply.isCompleted) reply.complete(false)
            }
        }
        if (!bind(connection, autoCreate = false)) return@withContext false
        try {
            withTimeoutOrNull(400) { reply.await() } ?: false
        } finally {
            unbind(connection)
        }
    }
}
