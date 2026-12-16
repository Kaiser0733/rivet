package com.kaiser.rivet.browser.companion.ipc

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import com.kaiser.rivet.browser.companion.BrowserProcess
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.privacy.SafeBrowserDiagnostics
import com.kaiser.rivet.browser.companion.privacy.SafeBrowserDiagnostics.Event
import com.kaiser.rivet.browser.ipc.BRIDGE
import com.kaiser.rivet.browser.ipc.BROWSER
import com.kaiser.rivet.browser.ipc.BrowserInbox
import com.kaiser.rivet.browser.ipc.BrowserPeerIdentity
import com.kaiser.rivet.browser.ipc.BrowserWire
import com.kaiser.rivet.browser.ipc.IBrowserClientEvents
import com.kaiser.rivet.browser.ipc.IRivetBrowser
import com.kaiser.rivet.browser.ipc.PERMISSION
import com.kaiser.rivet.browser.ipc.fitsBrowserWire
import java.util.UUID

class BrowserBridgeService : Service() {
    private var endpoint: BrowserEndpoint? = null

    override fun onBind(intent: Intent): IBinder? {
        if (!BrowserProcess.bridgeEnabled) return null
        val target = intent.component ?: return null
        if (target.packageName != BROWSER || target.className != BRIDGE) return null
        val pair = BrowserPeerIdentity.onDevice(this) ?: return null
        return BrowserEndpoint(BrowserProcess.control) { uid ->
            checkPermission(PERMISSION, -1, uid) == PackageManager.PERMISSION_GRANTED &&
                pair.accepts(uid, Process.myUid(), BROWSER)
        }.also { endpoint = it }
    }

    override fun onUnbind(intent: Intent): Boolean {
        endpoint?.close()
        endpoint = null
        return false
    }

    override fun onDestroy() {
        endpoint?.close()
        super.onDestroy()
    }
}

internal class BrowserEndpoint(
    private val control: BrowserControl,
    private val isRivet: (Int) -> Boolean
) : IRivetBrowser.Stub(), AutoCloseable {
    private val diagnostics = SafeBrowserDiagnostics()
    private val inbox = BrowserInbox { detach() }
    private val death = IBinder.DeathRecipient { close() }
    private var closed = false
    private var events: IBrowserClientEvents? = null
    private val channel = BrowserWire.Channel()
    private var confirmed = false

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (!data.fitsBrowserWire()) {
            diagnostics.record(Event.MALFORMED_REQUEST)
            return false
        }
        return super.onTransact(code, data, reply, flags)
    }

    override fun connect(
        version: Int, features: Int, clientHi: Long, clientLo: Long, events: IBrowserClientEvents?
    ) {
        val uid = Binder.getCallingUid()
        inbox.post {
            if (!isRivet(uid)) return@post reject()
            if (events == null || !BrowserWire.compatible(version, features)) {
                diagnostics.record(Event.MALFORMED_REQUEST)
                return@post
            }
            synchronized(this) {
                if (closed || this.events != null) return@post
                events.asBinder().linkToDeath(death, 0)
                this.events = events
                events.connected(
                    version, features, clientHi, clientLo,
                    channel.id.mostSignificantBits, channel.id.leastSignificantBits
                )
            }
        }
    }

    override fun status(channelHi: Long, channelLo: Long, sequence: Long) {
        val uid = Binder.getCallingUid()
        inbox.post {
            if (!isRivet(uid)) return@post reject()
            synchronized(this) {
                val sink = events ?: return@post
                if (closed || !channel.accept(UUID(channelHi, channelLo), sequence)) {
                    diagnostics.record(Event.STALE_CALLBACK)
                    return@post
                }
                // A callback reference alone isn't proof of possession by the intended caller.
                if (!confirmed) confirmed = control.attach(channel.id)
                if (confirmed) sink.state(channelHi, channelLo, sequence, control.state().code)
            }
        }
    }

    private fun reject() {
        diagnostics.record(Event.PEER_REJECTED)
        close()
    }

    @Synchronized
    private fun detach() {
        closed = true
        // This status-only binding has no renderer or pending local input queue to drain.
        control.disconnect(channel.id)?.let(control::fenced)
        events?.let { runCatching { it.asBinder().unlinkToDeath(death, 0) } }
        events = null
    }

    override fun close() = inbox.close()
}
