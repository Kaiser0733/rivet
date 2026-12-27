package com.kaiser.rivet.browser

import android.app.Application
import android.content.ComponentName
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import com.kaiser.rivet.browser.ipc.BrowserWire
import com.kaiser.rivet.browser.ipc.IBrowserClientEvents
import com.kaiser.rivet.browser.ipc.IRivetBrowser
import com.kaiser.rivet.browser.ipc.fitsBrowserWire
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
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

internal data class CompanionReport(
    val link: BrowserLink,
    val state: String,
    val installed: Boolean,
    val running: Boolean,
    val connected: Boolean,
    val body: JSONObject? = null,
)

internal fun BrowserLink.toolCode(): String = when (this) {
    BrowserLink.MISSING -> "browser_companion_missing"
    BrowserLink.MISMATCH -> "browser_companion_mismatch"
    BrowserLink.ANDROID -> "browser_companion_unsupported"
    BrowserLink.OLD -> "browser_companion_update"
    BrowserLink.START_BLOCKED -> "browser_companion_start_blocked"
    BrowserLink.START_TIMEOUT -> "browser_companion_timeout"
    BrowserLink.NOT_RUNNING -> "browser_companion_not_running"
    else -> "browser_companion_offline"
}

/** One persistent driving channel per app process, shared by tools and link probes. */
internal class CompanionDrivingLink(
    private val app: Application,
    private val platform: CompanionPlatform = AndroidCompanionPlatform(app),
    private val handshakeTimeoutMs: Long = 5_000L,
    private val startupWindowMs: Long = maxOf(handshakeTimeoutMs * 2, 1_000L),
    private val legacyStatusProbe: suspend () -> BrowserLink = {
        CompanionBrowserClient(app, skipShared = true).status()
    },
) {
    private val endpoint get() = platform.bridge
    private val connectMutex = Mutex()
    private val sendLock = Any()
    private val lock = Any()

    private var binder: IBinder? = null
    private var service: IRivetBrowser? = null
    private var channel: UUID? = null
    private var bound = false
    private var activityStarted = false
    private var closing = false
    private var commandSeq = 0L
    private var statusSeq = 0L
    private val pending = mutableMapOf<Long, CompletableDeferred<LinkResult>>()
    private var handshake: CompletableDeferred<BrowserLink>? = null
    private val nonce = UUID.randomUUID()
    private val deathRecipient = IBinder.DeathRecipient { handleLost() }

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
            val peerOk = platform.isPeer(Binder.getCallingUid())
            synchronized(lock) {
                val waiter = handshake ?: return@synchronized
                if (closing || service == null || UUID(clientHi, clientLo) != nonce) return@synchronized
                if (!peerOk || version != BrowserWire.VERSION || features and BrowserWire.DRIVING == 0 ||
                    !BrowserWire.compatible(version, features)) {
                    linkState = if (peerOk) BrowserLink.OLD else BrowserLink.MISMATCH
                    if (!waiter.isCompleted) waiter.complete(linkState)
                    return@synchronized
                }
                val id = UUID(channelHi, channelLo)
                channel = id
                linkState = BrowserLink.READY
                val remote = service
                val sseq = nextStatusSeq()
                runCatching { remote?.status(id.mostSignificantBits, id.leastSignificantBits, sseq) }
                if (!waiter.isCompleted) waiter.complete(BrowserLink.READY)
            }
        }

        override fun state(channelHi: Long, channelLo: Long, sequence: Long, code: Int) {
            val uid = Binder.getCallingUid()
            if (!platform.isPeer(uid)) return
            val state = BrowserWire.State.entries.singleOrNull { it.code == code } ?: return
            synchronized(lock) {
                if (closedLocked() || UUID(channelHi, channelLo) != channel) return
                if (state != BrowserWire.State.DETACHED) linkState = BrowserLink.READY
            }
        }

        override fun reply(channelHi: Long, channelLo: Long, sequence: Long, ok: Boolean, code: String, body: String) {
            val peerOk = platform.isPeer(Binder.getCallingUid())
            val deferred = synchronized(lock) {
                if (!peerOk || closedLocked() || UUID(channelHi, channelLo) != channel) null
                else pending.remove(sequence)
            } ?: return
            val parsed = runCatching { JSONObject(body) }.getOrElse { JSONObject() }
            deferred.complete(LinkResult(ok, code.orEmpty(), parsed))
        }
    }

    private fun closedLocked() = closing || service == null
    private fun isLiveLocked() = channel != null && service != null && linkState.available
    private fun nextStatusSeq(): Long { statusSeq++; return statusSeq }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, value: IBinder) {
            var failed = false
            synchronized(lock) {
                if (closing || name != endpoint) {
                    failed = true
                } else if (service != null) {
                    return
                } else {
                    val stub = IRivetBrowser.Stub.asInterface(value)
                    if (stub == null) {
                        failed = true
                    } else {
                        try {
                            value.linkToDeath(deathRecipient, 0)
                        } catch (_: RuntimeException) {
                            failed = true
                        }
                        if (!failed) {
                            binder = value
                            service = stub
                            runCatching {
                                stub.connect(BrowserWire.VERSION, BrowserWire.FEATURES,
                                    nonce.mostSignificantBits, nonce.leastSignificantBits, events)
                            }.onFailure { failed = true }
                        }
                    }
                }
            }
            if (failed) handleLost(BrowserLink.OFFLINE)
        }

        override fun onServiceDisconnected(name: ComponentName) = handleLost(BrowserLink.OFFLINE)
        override fun onBindingDied(name: ComponentName) = handleLost(BrowserLink.OFFLINE)
        override fun onNullBinding(name: ComponentName) = handleLost(BrowserLink.OFFLINE)
    }

    private fun handleLost(reason: BrowserLink = BrowserLink.OFFLINE) {
        synchronized(lock) { closeLocked(reason) }
        unbindNow()
    }

    private fun closeLocked(reason: BrowserLink) {
        service = null
        channel = null
        activityStarted = false
        linkState = reason
        val waiters = pending.values.toList()
        pending.clear()
        for (w in waiters) {
            w.complete(LinkResult(false, "browser_companion_offline",
                JSONObject().put("detail", reason.message)))
        }
        handshake?.let { waiter -> if (!waiter.isCompleted) waiter.complete(reason) }
        handshake = null
        binder?.let { b -> runCatching { b.unlinkToDeath(deathRecipient, 0) } }
        binder = null
    }

    private fun unbindNow() {
        val wasBound = synchronized(lock) {
            val value = bound
            bound = false
            value
        }
        if (wasBound) platform.unbind(connection)
    }

    /** Connects a live driving channel. A browser tool passes launch=true to wake the companion. */
    suspend fun ensureOpen(launch: Boolean = true): BrowserLink {
        val live = synchronized(lock) { if (isLiveLocked()) linkState else null }
        if (live != null) {
            if (launch && !synchronized(lock) { activityStarted }) {
                if (!wake()) return BrowserLink.START_BLOCKED
            }
            return synchronized(lock) { if (isLiveLocked()) linkState else BrowserLink.OFFLINE }
        }
        return connectMutex.withLock {
            val again = synchronized(lock) { if (isLiveLocked()) linkState else null }
            if (again != null) {
                if (launch && !synchronized(lock) { activityStarted }) {
                    if (!wake()) return@withLock BrowserLink.START_BLOCKED
                }
                return@withLock synchronized(lock) { if (isLiveLocked()) linkState else BrowserLink.OFFLINE }
            }
            val startedAt = System.currentTimeMillis()
            var result = establishConnection(launch)
            while (launch && result in TRANSIENT_START_FAILURES &&
                System.currentTimeMillis() - startedAt < startupWindowMs) {
                delay(START_RETRY_DELAY_MS)
                result = establishConnection(launch)
            }
            result
        }
    }

    /** Brings the existing Rivet Browser window forward without touching its session. */
    suspend fun wake(): Boolean {
        val ok = withContext(Dispatchers.Main.immediate) { platform.startCompanion() }
        if (ok) synchronized(lock) { activityStarted = true }
        return ok
    }

    private suspend fun establishConnection(launch: Boolean): BrowserLink {
        val verified = withContext(Dispatchers.IO) { platform.verify() }
        if (verified != BrowserLink.READY) return verified
        if (launch) {
            if (!wake()) return BrowserLink.START_BLOCKED
        } else if (!platform.probeRunning()) {
            return BrowserLink.NOT_RUNNING
        }
        val waiter = CompletableDeferred<BrowserLink>()
        val bindOk = withContext(Dispatchers.Main.immediate) {
            synchronized(lock) {
                if (closing) return@synchronized false
                handshake = waiter
                val ok = platform.bind(connection, autoCreate = true)
                if (ok) bound = true else handshake = null
                ok
            }
        }
        if (!bindOk) {
            synchronized(lock) { closeLocked(BrowserLink.START_BLOCKED) }
            unbindNow()
            return BrowserLink.START_BLOCKED
        }
        val linked = withTimeoutOrNull(handshakeTimeoutMs) { waiter.await() }
        if (linked != BrowserLink.READY) {
            val reason = if (linked != null) linked else {
                // Older status-only companions drop FEATURES handshakes without a callback.
                val legacy = runCatching { legacyStatusProbe() }.getOrNull()
                if (legacy?.available == true) BrowserLink.OLD else BrowserLink.START_TIMEOUT
            }
            synchronized(lock) { closeLocked(reason) }
            unbindNow()
            return reason
        }
        return BrowserLink.READY
    }

    suspend fun execute(op: String, args: JSONObject, timeoutMs: Long = 35_000): LinkResult {
        val link = ensureOpen()
        if (link != BrowserLink.READY) {
            return LinkResult(false, link.toolCode(), JSONObject().put("detail", link.message), link)
        }
        return sendCommand(op, args, timeoutMs)
    }

    private suspend fun sendCommand(op: String, args: JSONObject, timeoutMs: Long): LinkResult {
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
                handleLost(BrowserLink.OFFLINE)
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
        val link = ensureOpen(launch = false)
        if (link != BrowserLink.READY) return link
        val reply = sendCommand("status", JSONObject(), 4_000)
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
            else -> {
                handleLost(BrowserLink.OFFLINE)
                BrowserLink.OFFLINE
            }
        }
    }

    /** Truthful companion state without starting it. */
    suspend fun statusReport(): CompanionReport {
        val verified = withContext(Dispatchers.IO) { platform.verify() }
        if (verified != BrowserLink.READY) {
            val installed = verified != BrowserLink.MISSING && verified != BrowserLink.ANDROID
            val state = when (verified) {
                BrowserLink.MISSING -> "not_installed"
                BrowserLink.ANDROID -> "unsupported"
                else -> "unverified"
            }
            return CompanionReport(verified, state, installed, false, false)
        }
        if (synchronized(lock) { isLiveLocked() }) {
            val reply = sendCommand("status", JSONObject(), 4_000)
            if (reply.ok) {
                latestStatus = reply.body
                return CompanionReport(BrowserLink.READY, "connected", true, true, true, reply.body)
            }
            // Drop the stale channel so the next browser action reconnects.
            handleLost(BrowserLink.OFFLINE)
        }
        return if (platform.probeRunning()) {
            CompanionReport(BrowserLink.READY, "running", true, true, false)
        } else {
            CompanionReport(BrowserLink.NOT_RUNNING, "installed_not_running", true, false, false)
        }
    }

    fun snapshot(): JSONObject? = latestStatus

    fun close() {
        synchronized(lock) {
            closing = true
            closeLocked(BrowserLink.OFFLINE)
        }
        unbindNow()
    }

    private companion object {
        val TRANSIENT_START_FAILURES = setOf(BrowserLink.START_TIMEOUT, BrowserLink.OFFLINE)
        const val START_RETRY_DELAY_MS = 120L
    }
}
