package com.kaiser.rivet.browser.companion.ipc

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import com.kaiser.rivet.browser.companion.BrowserProcess
import com.kaiser.rivet.browser.companion.BrowserWarm
import com.kaiser.rivet.browser.companion.CompanionAgentDriver
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.control.Revocation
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
    private val endpoints = mutableListOf<BrowserEndpoint>()

    override fun onBind(intent: Intent): IBinder? {
        if (!BrowserProcess.bridgeEnabled) return null
        val target = intent.component ?: return null
        if (target.packageName != BROWSER || target.className != BRIDGE) return null
        val pair = BrowserPeerIdentity.onDevice(this) ?: return null
        BrowserWarm.start(this)
        val state = BrowserProcess.ensureState(this)
        return BrowserEndpoint(BrowserProcess.control,
            driverFactory = { channel -> BrowserProcess.makeDriver(channel, state) },
            drainRevocation = { ticket -> BrowserProcess.drainRevocation(ticket) },
            isRivet = { uid ->
                checkPermission(PERMISSION, -1, uid) == PackageManager.PERMISSION_GRANTED &&
                    pair.accepts(uid, Process.myUid(), BROWSER)
            }).also {
            endpoints.add(it)
        }
    }

    override fun onUnbind(intent: Intent): Boolean {
        closeEndpoints()
        return false
    }

    override fun onDestroy() {
        closeEndpoints()
        super.onDestroy()
    }

    private fun closeEndpoints() {
        endpoints.toList().forEach { it.close() }
        endpoints.clear()
    }
}

internal class BrowserEndpoint(
    private val control: BrowserControl,
    private val driverFactory: ((UUID) -> CompanionAgentDriver?)? = null,
    private val drainRevocation: ((Revocation) -> Unit)? = null,
    private val isRivet: (Int) -> Boolean,
) : IRivetBrowser.Stub(), AutoCloseable {
    private val diagnostics = SafeBrowserDiagnostics()
    private val inbox = BrowserInbox { detach() }
    private val death = IBinder.DeathRecipient { close() }
    private var closed = false
    private var events: IBrowserClientEvents? = null
    private val channel = BrowserWire.Channel()
    private var confirmed = false
    private var driving = false
    private var lastCommandSequence = 0L
    private var statePushSequence = 0L
    private var driver: CompanionAgentDriver? = null

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        val cap = if (code == COMMAND_TRANSACTION) BrowserWire.MAX_COMMAND_BYTES else BrowserWire.MAX_BYTES
        if (!data.fitsBrowserWire(cap)) {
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
                driving = features and BrowserWire.DRIVING != 0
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

    override fun command(channelHi: Long, channelLo: Long, sequence: Long, op: String?, argsJson: String?) {
        val uid = Binder.getCallingUid()
        inbox.post {
            if (!isRivet(uid)) return@post reject()
            val accepted = synchronized(this) {
                if (closed || events == null || UUID(channelHi, channelLo) != channel.id ||
                    sequence <= lastCommandSequence) {
                    diagnostics.record(Event.STALE_CALLBACK)
                    false
                } else {
                    if (!confirmed) confirmed = control.attach(channel.id)
                    lastCommandSequence = sequence
                    true
                }
            }
            if (!accepted) return@post
            if (!driving) {
                sendReply(sequence, false, "browser_companion_unsupported", "{}")
                return@post
            }
            if (op.isNullOrBlank() || op.length > 32 || argsJson == null || argsJson.length > 60_000) {
                sendReply(sequence, false, "invalid_arguments", "{}")
                return@post
            }
            val activeDriver = synchronized(this) {
                if (driver == null) {
                    driver = driverFactory?.invoke(channel.id)?.also { created ->
                        created.onStateChange = { pushState() }
                    }
                }
                driver
            }
            if (activeDriver == null) {
                sendReply(sequence, false, "browser_companion_unavailable", "{}")
                return@post
            }
            activeDriver.submit(op, argsJson) { result ->
                sendReply(sequence, result.ok, result.code, result.body)
                pushState()
            }
        }
    }

    private fun sendReply(sequence: Long, ok: Boolean, code: String, body: String) {
        val tooLarge = body.length > BrowserWire.MAX_BODY_CHARS
        val safeBody = if (tooLarge) "{\"detail\":\"The browser result was too large to return in one piece.\"}" else body
        synchronized(this) {
            val sink = events ?: return
            if (closed) return
            runCatching {
                sink.reply(channel.id.mostSignificantBits, channel.id.leastSignificantBits,
                    sequence, ok && !tooLarge, if (tooLarge) "browser_too_large" else code, safeBody)
            }
        }
    }

    private fun pushState() {
        synchronized(this) {
            val sink = events ?: return
            if (closed || !confirmed || !driving) return
            statePushSequence++
            runCatching {
                sink.state(channel.id.mostSignificantBits, channel.id.leastSignificantBits,
                    statePushSequence, control.state().code)
            }
        }
    }

    private fun reject() {
        diagnostics.record(Event.PEER_REJECTED)
        close()
    }

    private fun detach() {
        synchronized(this) {
            if (closed) return
            closed = true
            if (confirmed) {
                control.disconnect(channel.id)?.let { ticket ->
                    drainRevocation?.invoke(ticket) ?: control.fenced(ticket)
                }
            }
            events?.let { runCatching { it.asBinder().unlinkToDeath(death, 0) } }
            events = null
        }
        driver?.close()
        driver = null
    }

    override fun close() = inbox.close()

    private companion object {
        // Matches the explicit AIDL id command = 2 in IRivetBrowser.aidl.
        val COMMAND_TRANSACTION: Int = IBinder.FIRST_CALL_TRANSACTION + 2
    }
}
