package com.kaiser.rivet.browser.ipc

import android.os.Binder
import android.os.Parcel
import android.os.Process
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal fun Parcel.fitsBrowserWire(maxBytes: Int = BrowserWire.MAX_BYTES) =
    dataSize() <= maxBytes && !hasFileDescriptors()

internal class BrowserInbox(private val disconnected: () -> Unit) : AutoCloseable {
    private val worker = ThreadPoolExecutor(
        1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(4)
    )

    fun post(work: () -> Unit) {
        try {
            worker.execute {
                try {
                    work()
                } catch (_: Exception) {
                    close()
                }
            }
        } catch (_: RejectedExecutionException) {
            close()
        }
    }

    @Synchronized
    override fun close() {
        if (worker.isShutdown) return
        worker.shutdownNow()
        disconnected()
    }
}

// A fresh callback per explicit binding. Only one fixed status is requested at a time.
internal class BrowserStatusClient(
    private val service: IRivetBrowser,
    private val isBrowser: (Int) -> Boolean,
    private val onState: (BrowserWire.State) -> Unit
) : IBrowserClientEvents.Stub(), AutoCloseable {
    private val nonce = UUID.randomUUID()
    private var channel: UUID? = null
    private var closed = false
    private var pending = false
    private var sequence = 0L
    private val inbox = BrowserInbox { detach() }

    fun connect() = inbox.post {
        service.connect(
            BrowserWire.VERSION, BrowserWire.STATUS_ONLY,
            nonce.mostSignificantBits, nonce.leastSignificantBits, this
        )
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int) =
        data.fitsBrowserWire(BrowserWire.MAX_REPLY_BYTES) && super.onTransact(code, data, reply, flags)

    override fun connected(
        version: Int, features: Int, clientHi: Long, clientLo: Long, channelHi: Long, channelLo: Long
    ) {
        val uid = Binder.getCallingUid()
        inbox.post {
            if (!isBrowser(uid) || !BrowserWire.compatible(version, features)) return@post close()
            synchronized(this) {
                if (closed || channel != null || UUID(clientHi, clientLo) != nonce) return@post
                channel = UUID(channelHi, channelLo)
            }
            requestStatus()
        }
    }

    fun requestStatus() = inbox.post {
        val id = synchronized(this) {
            if (closed || pending || sequence == Long.MAX_VALUE) return@post
            val id = channel ?: return@post
            pending = true
            sequence++
            id
        }
        service.status(id.mostSignificantBits, id.leastSignificantBits, sequence)
    }

    override fun reply(channelHi: Long, channelLo: Long, sequence: Long, ok: Boolean, code: String, body: String) {
        // Status-only clients never issue commands.
    }

    override fun state(channelHi: Long, channelLo: Long, sequence: Long, code: Int) {
        val uid = Binder.getCallingUid()
        inbox.post {
            if (!isBrowser(uid)) return@post close()
            val state = BrowserWire.State.entries.singleOrNull { it.code == code } ?: return@post close()
            synchronized(this) {
                if (closed || !pending || UUID(channelHi, channelLo) != channel ||
                    sequence != this.sequence) return@post
                pending = false
                onState(state)
            }
        }
    }

    @Synchronized
    private fun detach() {
        closed = true
        channel = null
        pending = false
    }

    override fun close() = inbox.close()

    companion object {
        fun forPair(service: IRivetBrowser, pair: BrowserPeerIdentity, sink: (BrowserWire.State) -> Unit) =
            BrowserStatusClient(service, { uid -> pair.accepts(uid, Process.myUid(), RIVET) }, sink)
    }
}
