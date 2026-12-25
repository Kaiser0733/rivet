package com.kaiser.rivet.browser

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import com.kaiser.rivet.browser.ipc.BRIDGE
import com.kaiser.rivet.browser.ipc.BROWSER
import com.kaiser.rivet.browser.ipc.BrowserPeerIdentity
import com.kaiser.rivet.browser.ipc.BrowserWire
import com.kaiser.rivet.browser.ipc.IBrowserClientEvents
import com.kaiser.rivet.browser.ipc.IRivetBrowser
import com.kaiser.rivet.browser.ipc.RIVET
import com.kaiser.rivet.browser.ipc.fitsBrowserWire
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal class LinkResult(
    val ok: Boolean,
    val code: String,
    val body: JSONObject,
    val link: BrowserLink? = null,
)

/** One persistent driving channel per app process, shared by tools and link probes. */
internal class CompanionDrivingLink(private val app: Application) {
    private val endpoint = ComponentName(BROWSER, BRIDGE)
    private val connectMutex = Mutex()
    private val sendLock = Any()
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var binder: IBinder? = null
    private var service: IRivetBrowser? = null
    private var channel: UUID? = null
    private var bound = false
    private var closing = false
    private var commandSeq = 0L
    private var statusSeq = 0L
    private val pending = mutableMapOf<Long, CompletableDeferred<LinkResult>>()
    private var openDeferred: CompletableDeferred<BrowserLink>? = null
    private val nonce = UUID.randomUUID()
    private val deathRecipient = IBinder.DeathRecipient {
        synchronized(lock) { closeLocked(BrowserLink.OFFLINE) }
    }

    @Volatile
    var latestStatus: JSONObject? = null
        private set
    @Volatile
    var linkState: BrowserLink = BrowserLink.OFFLINE
        private set

    private val events = object : IBrowserClientEvents.Stub() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int) =
            data.fitsBrowserWire(BrowserWire.MAX_REPLY_BYTES) && super.onTransact(code, data, reply, flags)

        override fun connected(version: Int, features: Int, clientHi: Long, clientLo: Long,
                               channelHi: Long, channelLo: Long) {
            val peerOk = isPeer(Binder.getCallingUid())
            synchronized(lock) {
                val waiter = openDeferred ?: return@synchronized
                if (closing || service == null || UUID(clientHi, clientLo) != nonce) return@synchronized
                if (!peerOk || version != BrowserWire.VERSION || features and BrowserWire.DRIVING == 0 ||
                    !BrowserWire.compatible(version, features)) {
                    linkState = if (peerOk) BrowserLink.OLD else BrowserLink.MISMATCH
                    waiter.complete(linkState)
                    return@synchronized
                }
                val id = UUID(channelHi, channelLo)
                channel = id
                linkState = BrowserLink.READY
                val remote = service
                val sseq = nextStatusSeq()
                runCatching { remote?.status(id.mostSignificantBits, id.leastSignificantBits, sseq) }
                waiter.complete(BrowserLink.READY)
            }
        }

        override fun state(channelHi: Long, channelLo: Long, sequence: Long, code: Int) {
            val uid = Binder.getCallingUid()
            if (!isPeer(uid)) return
            val state = BrowserWire.State.entries.singleOrNull { it.code == code } ?: return
            synchronized(lock) {
                if (closedLocked() || UUID(channelHi, channelLo) != channel) return
                if (state != BrowserWire.State.DETACHED) linkState = BrowserLink.READY
            }
        }

        override fun reply(channelHi: Long, channelLo: Long, sequence: Long, ok: Boolean, code: String, body: String) {
            val peerOk = isPeer(Binder.getCallingUid())
            val deferred = synchronized(lock) {
                if (!peerOk || closedLocked() || UUID(channelHi, channelLo) != channel) null
                else pending.remove(sequence)
            } ?: return
            val parsed = runCatching { JSONObject(body) }.getOrElse { JSONObject() }
            deferred.complete(LinkResult(ok, code.orEmpty(), parsed))
        }
    }

    private fun closedLocked() = closing || service == null
    private fun nextStatusSeq(): Long { statusSeq++; return statusSeq }

    private fun isPeer(uid: Int): Boolean {
        val pair = BrowserPeerIdentity.onDevice(app) ?: return false
        return pair.accepts(uid, Process.myUid(), RIVET)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, value: IBinder) {
            synchronized(lock) {
                if (closing || name != endpoint || service != null) {
                    closeLocked(BrowserLink.OFFLINE)
                    return
                }
                val stub = IRivetBrowser.Stub.asInterface(value) ?: run {
                    closeLocked(BrowserLink.OFFLINE)
                    return
                }
                try {
                    value.linkToDeath(deathRecipient, 0)
                } catch (_: RuntimeException) {
                    closeLocked(BrowserLink.OFFLINE)
                    return
                }
                binder = value
                service = stub
                runCatching {
                    stub.connect(BrowserWire.VERSION, BrowserWire.FEATURES,
                        nonce.mostSignificantBits, nonce.leastSignificantBits, events)
                }.onFailure { closeLocked(BrowserLink.OFFLINE) }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            synchronized(lock) { closeLocked(BrowserLink.OFFLINE) }
        }

        override fun onBindingDied(name: ComponentName) {
            synchronized(lock) { closeLocked(BrowserLink.OFFLINE) }
        }

        override fun onNullBinding(name: ComponentName) {
            synchronized(lock) { closeLocked(BrowserLink.OFFLINE) }
        }
    }

    private fun closeLocked(reason: BrowserLink) {
        service = null
        channel = null
        linkState = reason
        val waiters = pending.values.toList()
        pending.clear()
        for (w in waiters) {
            w.complete(LinkResult(false, "browser_companion_offline",
                JSONObject().put("detail", reason.message)))
        }
        openDeferred?.let { waiter ->
            if (!waiter.isCompleted) waiter.complete(reason)
        }
        binder?.let { b -> runCatching { b.unlinkToDeath(deathRecipient, 0) } }
        binder = null
    }

    private suspend fun ensureOpen(): BrowserLink {
        synchronized(lock) {
            if (channel != null && service != null && linkState.available) return linkState
        }
        val waiter: CompletableDeferred<BrowserLink>
        synchronized(lock) {
            if (openDeferred != null) {
                waiter = openDeferred!!
            } else {
                val created = CompletableDeferred<BrowserLink>()
                openDeferred = created
                waiter = created
                scope.launch { establishConnection(created) }
            }
        }
        val result = withTimeoutOrNull(6_500) { waiter.await() } ?: run {
            synchronized(lock) {
                closeLocked(BrowserLink.OFFLINE)
                openDeferred = null
                unbindService()
            }
            BrowserLink.OFFLINE
        }
        synchronized(lock) { if (openDeferred === waiter) openDeferred = null }
        return result
    }

    private suspend fun establishConnection(waiter: CompletableDeferred<BrowserLink>) {
        connectMutex.withLock {
            val verified = withContext(Dispatchers.IO) { verifyCompanionPackage(app) }
            if (!verified.available) {
                waiter.complete(verified)
                return
            }
            val bindOk = withContext(Dispatchers.Main.immediate) {
                synchronized(lock) {
                    if (bound && service != null) return@synchronized true
                    try {
                        val ok = app.bindService(Intent().setComponent(endpoint), connection, Context.BIND_AUTO_CREATE)
                        bound = ok
                        ok
                    } catch (_: RuntimeException) { false }
                }
            }
            if (!bindOk) {
                waiter.complete(BrowserLink.OFFLINE)
                return
            }
            val linked = withTimeoutOrNull(4_000) { waiter.await() }
            if (linked == null) {
                // An older status-only companion drops FEATURES handshakes without a callback.
                val fallback = withContext(Dispatchers.IO) { CompanionBrowserClient(app, skipShared = true).status() }
                synchronized(lock) {
                    closeLocked(if (fallback.available) BrowserLink.OLD else BrowserLink.OFFLINE)
                    openDeferred = null
                }
                withContext(Dispatchers.Main.immediate) { unbindService() }
                return
            }
            if (linked != BrowserLink.READY) {
                synchronized(lock) {
                    if (openDeferred === waiter) openDeferred = null
                }
                withContext(Dispatchers.Main.immediate) { unbindService() }
            }
        }
    }

    private fun unbindService() {
        val wasBound = synchronized(lock) {
            bound = false
            bound
        }
        if (!wasBound) return
        runCatching { app.unbindService(connection) }
    }

    suspend fun execute(op: String, args: JSONObject, timeoutMs: Long = 35_000): LinkResult {
        val link = ensureOpen()
        if (link != BrowserLink.READY) {
            return LinkResult(false, linkCode(link), JSONObject().put("detail", link.message), link)
        }
        val deferred = CompletableDeferred<LinkResult>()
        val seq: Long
        val remote: IRivetBrowser
        val ch: UUID
        synchronized(sendLock) {
            val pair = synchronized(lock) {
                val r = service ?: return@synchronized null
                val c = channel ?: return@synchronized null
                if (closing) return@synchronized null else (r to c)
            } ?: return LinkResult(false, "browser_companion_offline",
                JSONObject().put("detail", BrowserLink.OFFLINE.message), BrowserLink.OFFLINE)
            remote = pair.first
            ch = pair.second
            seq = ++commandSeq
            synchronized(lock) { pending[seq] = deferred }
            try {
                remote.command(ch.mostSignificantBits, ch.leastSignificantBits, seq, op, args.toString())
            } catch (_: RuntimeException) {
                synchronized(lock) { pending.remove(seq) }
                closeLocked(BrowserLink.OFFLINE)
                return LinkResult(false, "browser_companion_offline",
                    JSONObject().put("detail", BrowserLink.OFFLINE.message), BrowserLink.OFFLINE)
            }
        }
        val result = try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            sendFireAndForget("cancel")
            throw cancelled
        }
        synchronized(lock) { pending.remove(seq) }
        if (result == null) {
            return LinkResult(false, "browser_tool_timeout", JSONObject()
                .put("detail", "Rivet Browser didn't reply in time. Check browser_status before retrying; the action may have started."))
        }
        if (result.ok && op == "status") latestStatus = result.body
        return result
    }

    private fun sendFireAndForget(op: String) {
        val (remote, ch, seq) = synchronized(sendLock) {
            val r = service ?: return
            val c = channel ?: return
            commandSeq++
            Triple(r, c, commandSeq)
        }
        try {
            remote.command(ch.mostSignificantBits, ch.leastSignificantBits, seq, op, "{}")
        } catch (_: RuntimeException) {
            // The action is already cancelled; cleanup is best effort.
        }
    }

    suspend fun statusLink(): BrowserLink {
        val verified = withContext(Dispatchers.IO) { verifyCompanionPackage(app) }
        if (verified != BrowserLink.READY) return verified
        val reply = execute("status", JSONObject(), 4_000)
        return when {
            reply.ok -> {
                latestStatus = reply.body
                linkState = BrowserLink.READY
                when {
                    reply.body.optBoolean("private_page", false) -> BrowserLink.PRIVATE
                    reply.body.optBoolean("paused", false) && !reply.body.optBoolean("agent_driving", false) ->
                        BrowserLink.PAUSED
                    else -> BrowserLink.READY
                }
            }
            reply.link != null -> reply.link
            else -> BrowserLink.OFFLINE
        }
    }

    fun snapshot(): JSONObject? = latestStatus

    fun close() {
        closing = true
        synchronized(lock) { closeLocked(BrowserLink.OFFLINE) }
        unbindService()
    }

    private fun linkCode(link: BrowserLink): String = when (link) {
        BrowserLink.MISSING -> "browser_companion_missing"
        BrowserLink.MISMATCH -> "browser_companion_mismatch"
        BrowserLink.ANDROID -> "browser_companion_unsupported"
        BrowserLink.OLD -> "browser_companion_update"
        else -> "browser_companion_offline"
    }
}
