package com.kaiser.rivet.browser

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal data class FirefoxRelayState(
    val paired: Boolean = false,
    val connected: Boolean = false,
    val code: String? = null,
    val codeExpiresAt: Long = 0L,
    val port: Int = 0,
    val profile: String? = null,
    /** Monotonic server-side order so late callbacks cannot overwrite newer state. */
    val revision: Long = 0L,
)

internal data class FirefoxRelayReply(
    val ok: Boolean,
    val code: String = "",
    val body: JsonObject = JsonObject(emptyMap()),
)

/** Loopback-only WebSocket relay that lets the Firefox WebExtension drive agent tabs. */
internal class FirefoxRelayServer(
    private val store: FirefoxRelayStore,
    private val ports: List<Int> = listOf(19988) + (19990..19997),
    private val codeTtlMs: Long = 10 * 60_000L,
    private val heartbeatMs: Long = 20_000L,
    private val pongTimeoutMs: Long = 45_000L,
    private val onState: (FirefoxRelayState) -> Unit = {},
) : Closeable {
    private val lock = Any()
    private var pairings = store.load().toMutableList()
    private var pairingCode: String? = null
    private var codeExpiresAt = 0L
    private var codeAttempts = 0
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var heartbeatThread: Thread? = null
    private val clients = mutableSetOf<Connection>()
    private var active: Connection? = null
    private val pending = mutableMapOf<Long, CompletableFuture<FirefoxRelayReply>>()
    private var nextId = 1L
    private var stateRevision = 0L
    private val closed = AtomicBoolean(false)

    @Volatile
    var state = FirefoxRelayState()
        private set

    val port: Int get() = synchronized(lock) { serverSocket?.localPort ?: 0 }

    @Synchronized
    fun start() {
        if (closed.get() || serverSocket != null) return
        var bound: ServerSocket? = null
        var failure: Exception? = null
        for (port in ports) {
            val candidate = ServerSocket()
            try {
                candidate.reuseAddress = true
                candidate.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
                bound = candidate
                break
            } catch (error: Exception) {
                runCatching { candidate.close() }
                failure = error
            }
        }
        val socket = bound ?: throw IOException("Firefox relay couldn't bind a loopback port.", failure)
        synchronized(lock) {
            serverSocket = socket
            ensurePairingCodeLocked()
            publishLocked()
        }
        acceptThread = Thread({ acceptLoop(socket) }, "rivet-firefox-relay").apply {
            isDaemon = true
            start()
        }
        if (heartbeatMs > 0L) {
            heartbeatThread = Thread({ heartbeatLoop() }, "rivet-firefox-relay-heartbeat").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun heartbeatLoop() {
        val interval = heartbeatMs.coerceAtLeast(10L)
        while (!closed.get()) {
            try {
                Thread.sleep(interval)
            } catch (_: InterruptedException) {
                break
            }
            try {
                val now = System.currentTimeMillis()
                val stale: List<Connection>
                val current: Connection?
                synchronized(lock) {
                    val authWindow = codeTtlMs.coerceAtLeast(1L)
                    stale = clients.filter {
                        if (it.authenticated) now - it.lastInboundAt > pongTimeoutMs
                        else now - it.createdAt > authWindow
                    }
                    current = active?.takeIf {
                        it.authenticated && !it.isClosed && now - it.lastInboundAt <= pongTimeoutMs
                    }
                }
                stale.forEach { it.close(CLOSE_TIMEOUT, "relay heartbeat timeout") }
                if (!closed.get()) runCatching { current?.sendText("""{"type":"ping"}""") }
            } catch (_: Exception) {
                // A dropped peer must not take the process down from a relay thread.
            }
        }
    }

    fun pairingCode(): String? {
        var changed = false
        val value = synchronized(lock) {
            val before = pairingCode to codeExpiresAt
            ensurePairingCodeLocked()
            changed = before != (pairingCode to codeExpiresAt)
            pairingCode?.let(FirefoxRelayProtocol::formatPairingCode)
        }
        if (changed) publish()
        return value
    }

    fun newPairingCode(): String {
        val value = synchronized(lock) {
            pairingCode = FirefoxRelayProtocol.newPairingCode()
            codeExpiresAt = System.currentTimeMillis() + codeTtlMs
            codeAttempts = 0
            pairingCode!!.let(FirefoxRelayProtocol::formatPairingCode)
        }
        publish()
        return value
    }

    fun revokeAll() {
        val old = synchronized(lock) {
            pairings.clear()
            store.save(emptyList())
            pairingCode = null
            codeExpiresAt = 0L
            codeAttempts = 0
            ensurePairingCodeLocked()
            val previous = active
            active = null
            failPendingLocked("browser_firefox_disconnected",
                "Firefox pairing was revoked. Pair again in Rivet.")
            previous
        }
        old?.close(CLOSE_PAIRING_FAILED, "pairing revoked")
        publish()
    }

    fun refreshState(): FirefoxRelayState {
        val emitted = synchronized(lock) {
            val before = buildStateLocked()
            ensurePairingCodeLocked()
            val after = buildStateLocked()
            val changed = before != after
            val value = if (changed) nextStateLocked().also { state = it } else after
            changed to value
        }
        if (emitted.first) onState(emitted.second)
        return emitted.second
    }

    /**
     * Read-only RPCs may be retried once after a dropped connection because repeating
     * them cannot duplicate a page mutation. Side-effecting methods are never retried.
     */
    fun execute(method: String, params: JsonObject = JsonObject(emptyMap()),
                timeoutMs: Long = 35_000L): FirefoxRelayReply {
        val first = executeOnce(method, params, timeoutMs)
        if (first.ok || method !in RETRY_SAFE || closed.get()) return first
        if (first.code != "browser_firefox_disconnected" && first.code != "browser_tool_timeout") return first
        if (!awaitActiveConnection(RETRY_WAIT_MS)) return first
        return executeOnce(method, params, timeoutMs)
    }

    internal fun awaitConnection(waitMs: Long): Boolean = awaitActiveConnection(waitMs)

    private fun awaitActiveConnection(waitMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < deadline && !closed.get()) {
            val ready = synchronized(lock) { active?.takeIf { it.authenticated && !it.isClosed } != null }
            if (ready) return true
            try { Thread.sleep(25L) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return synchronized(lock) { active?.takeIf { it.authenticated && !it.isClosed } != null }
    }

    private fun executeOnce(method: String, params: JsonObject, timeoutMs: Long): FirefoxRelayReply {
        var failure: FirefoxRelayReply? = null
        val future = CompletableFuture<FirefoxRelayReply>()
        val target: Pair<Connection, Long>? = synchronized(lock) {
            val current = active?.takeIf { it.authenticated && !it.isClosed }
            if (current == null) {
                failure = if (pairings.isEmpty()) FirefoxRelayReply(false, "browser_firefox_not_paired", buildJsonObject {
                    put("detail", "Pair Firefox with the code shown in Rivet's Browser settings.")
                }) else FirefoxRelayReply(false, "browser_firefox_disconnected", buildJsonObject {
                    put("detail", "Firefox isn't connected. Open Firefox with the Rivet extension, or switch to the built-in browser.")
                })
                null
            } else {
                val next = nextId++
                pending[next] = future
                current to next
            }
        }
        if (target == null) return checkNotNull(failure)
        val connection = target.first
        val id = target.second
        val boundedTimeout = timeoutMs.coerceAtLeast(1L)
        val message = buildJsonObject {
            put("type", "request")
            put("id", id)
            put("method", method)
            put("params", params)
            put("deadline_ms", System.currentTimeMillis() + boundedTimeout)
        }
        if (!connection.sendText(message.toString())) {
            synchronized(lock) { if (pending[id] === future) pending.remove(id) }
            return FirefoxRelayReply(false, "browser_firefox_disconnected", buildJsonObject {
                put("detail", "Firefox disconnected before the action was sent.")
            })
        }
        return try {
            future.get(boundedTimeout, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            synchronized(lock) { if (pending[id] === future) pending.remove(id) }
            Thread.currentThread().interrupt()
            throw java.util.concurrent.CancellationException("Firefox request cancelled")
        } catch (_: TimeoutException) {
            synchronized(lock) { if (pending[id] === future) pending.remove(id) }
            connection.close(CLOSE_TIMEOUT, "request timeout")
            FirefoxRelayReply(false, "browser_tool_timeout", buildJsonObject {
                put("detail", "Firefox didn't reply in time. Check browser_status before retrying; the action may have started.")
            })
        } catch (_: Exception) {
            synchronized(lock) { if (pending[id] === future) pending.remove(id) }
            FirefoxRelayReply(false, "browser_firefox_disconnected", buildJsonObject {
                put("detail", "Firefox disconnected. Reconnect Firefox or switch to the built-in browser.")
            })
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val socket: ServerSocket?
        val connections: List<Connection>
        val finalState: FirefoxRelayState
        synchronized(lock) {
            socket = serverSocket
            serverSocket = null
            connections = clients.toList()
            clients.clear()
            active = null
            failPendingLocked("browser_firefox_disconnected", "Firefox relay stopped.")
            finalState = nextStateLocked().also { state = it }
        }
        runCatching { socket?.close() }
        connections.forEach { it.close(1001, "relay stopped") }
        acceptThread?.interrupt()
        acceptThread = null
        heartbeatThread?.interrupt()
        heartbeatThread = null
        onState(finalState)
    }

    private fun acceptLoop(socket: ServerSocket) {
        var number = 0
        while (!closed.get() && !socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: IOException) {
                break
            }
            try {
                val connection = Connection(client, ++number)
                val rejected = synchronized(lock) {
                    if (closed.get()) {
                        client.close()
                        true
                    } else {
                        clients += connection
                        false
                    }
                }
                if (rejected) break
                Thread({ connection.run() }, "rivet-firefox-client-$number").apply {
                    isDaemon = true
                    start()
                }
            } catch (_: Exception) {
                runCatching { client.close() }
            }
        }
    }

    private fun publishLocked() {
        state = nextStateLocked()
    }

    private fun nextStateLocked(): FirefoxRelayState {
        stateRevision += 1
        return buildStateLocked()
    }

    private fun buildStateLocked(): FirefoxRelayState {
        val code = pairingCode?.takeIf { System.currentTimeMillis() <= codeExpiresAt }
            ?.let(FirefoxRelayProtocol::formatPairingCode)
        return FirefoxRelayState(
            paired = pairings.isNotEmpty(),
            connected = active?.let { it.authenticated && !it.isClosed } == true,
            code = if (pairings.isEmpty()) code else null,
            codeExpiresAt = if (pairings.isEmpty()) codeExpiresAt else 0L,
            port = serverSocket?.localPort ?: 0,
            profile = pairings.lastOrNull()?.profile,
            revision = stateRevision,
        )
    }

    private fun publish() {
        val value = synchronized(lock) { nextStateLocked().also { state = it } }
        onState(value)
    }

    private fun ensurePairingCodeLocked() {
        val now = System.currentTimeMillis()
        if (pairings.isEmpty() && (pairingCode == null || now > codeExpiresAt)) {
            pairingCode = FirefoxRelayProtocol.newPairingCode()
            codeExpiresAt = now + codeTtlMs
            codeAttempts = 0
        }
    }

    private fun failPendingLocked(code: String, detail: String) {
        val waiting = pending.values.toList()
        pending.clear()
        val reply = FirefoxRelayReply(false, code, buildJsonObject { put("detail", detail) })
        waiting.forEach { it.complete(reply) }
    }

    private fun activateLocked(connection: Connection): Connection? {
        val previous = active
        active = connection
        if (previous != null && previous !== connection) {
            failPendingLocked("browser_firefox_disconnected", "Another Firefox window connected to Rivet.")
            return previous
        }
        return null
    }

    private fun pairConnection(connection: Connection, msg: JsonObject): Boolean {
        val clientNonce = msg.string("clientNonce")?.takeIf { it.isNotBlank() && it.length <= 512 } ?: return false
        val code = FirefoxRelayProtocol.normalizePairingCode(msg.string("code"))
        if (msg.long("protocol") != FirefoxRelayProtocol.VERSION.toLong() || code.isEmpty() || connection.authenticated) return false
        val now = System.currentTimeMillis()
        var token: String? = null
        var proof: String? = null
        var previous: Connection? = null
        var rejected = false
        synchronized(lock) {
            ensurePairingCodeLocked()
            val current = pairingCode
            if (current == null || now > codeExpiresAt || !FirefoxRelayProtocol.sameSecret(current, code)) {
                codeAttempts++
                if (codeAttempts >= MAX_PAIR_ATTEMPTS) {
                    pairingCode = null
                    codeExpiresAt = 0L
                    codeAttempts = 0
                    ensurePairingCodeLocked()
                }
                rejected = true
            } else {
                pairingCode = null
                codeExpiresAt = 0L
                codeAttempts = 0
                val issued = FirefoxRelayProtocol.randomToken()
                val key = FirefoxRelayProtocol.keyFromToken(issued)
                val tokenId = UUID.randomUUID().toString()
                val profile = msg.string("client")?.trim()?.take(64)?.ifBlank { "Firefox" } ?: "Firefox"
                val pairing = FirefoxPairing(tokenId, FirefoxRelayProtocol.encodeKey(key), profile, now)
                pairings = (pairings + pairing).takeLast(MAX_PAIRINGS).toMutableList()
                store.save(pairings)
                connection.authenticated = true
                connection.pairingId = tokenId
                previous = activateLocked(connection)
                token = issued
                proof = FirefoxRelayProtocol.pairedProof(key, clientNonce, connection.serverNonce)
            }
        }
        if (rejected) {
            publish()
            return false
        }
        previous?.close(CLOSE_REPLACED, "another Firefox window connected")
        publish()
        val response = buildJsonObject {
            put("type", "paired")
            put("protocol", FirefoxRelayProtocol.VERSION)
            put("token", token ?: "")
            put("tokenId", connection.pairingId ?: "")
            put("proof", proof ?: "")
            put("serverNonce", connection.serverNonce)
            put("client", pairings.lastOrNull()?.profile ?: "Firefox")
        }
        connection.sendText(response.toString())
        return true
    }

    private fun authConnection(connection: Connection, msg: JsonObject): Boolean {
        val clientNonce = msg.string("clientNonce")?.takeIf { it.isNotBlank() && it.length <= 512 } ?: return false
        val tokenId = msg.string("tokenId")?.takeIf { it.isNotBlank() } ?: return false
        val proof = msg.string("proof") ?: return false
        if (msg.long("protocol") != FirefoxRelayProtocol.VERSION.toLong() || connection.authenticated) return false
        var readyProof: String? = null
        var previous: Connection? = null
        synchronized(lock) {
            val pairing = pairings.firstOrNull { it.tokenId == tokenId }
            val key = pairing?.let { FirefoxRelayProtocol.decodeKey(it.key) }
            if (pairing == null || key == null) return false
            val expected = FirefoxRelayProtocol.authProof(key, clientNonce, connection.serverNonce)
            if (!FirefoxRelayProtocol.sameSecret(expected, proof)) return false
            connection.authenticated = true
            connection.pairingId = tokenId
            previous = activateLocked(connection)
            readyProof = FirefoxRelayProtocol.readyProof(key, clientNonce, connection.serverNonce)
        }
        previous?.close(CLOSE_REPLACED, "another Firefox window connected")
        publish()
        connection.sendText(buildJsonObject {
            put("type", "ready")
            put("protocol", FirefoxRelayProtocol.VERSION)
            put("proof", readyProof ?: "")
        }.toString())
        return true
    }

    private fun handleResponse(msg: JsonObject) {
        val id = msg.long("id") ?: return
        val future = synchronized(lock) { pending.remove(id) } ?: return
        val ok = msg.bool("ok") == true
        val result = msg["result"]
        val body = when (result) {
            is JsonObject -> result
            null, is JsonNull -> JsonObject(emptyMap())
            else -> buildJsonObject { put("value", result) }
        }
        val reply = if (ok) FirefoxRelayReply(true, "", body)
        else FirefoxRelayReply(false, msg.string("error") ?: "browser_error", buildJsonObject {
            put("detail", msg.string("detail") ?: "Firefox couldn't finish that action.")
            if (result is JsonObject) result.forEach { (key, value) -> put(key, value) }
        })
        future.complete(reply)
    }

    private fun handleUnpairFromExtension(connection: Connection) {
        var publish = false
        var removed = false
        val value = synchronized(lock) {
            val id = connection.pairingId
            if (connection.authenticated && id != null) {
                val before = pairings.size
                pairings = pairings.filterNot { it.tokenId == id }.toMutableList()
                if (pairings.size != before) {
                    store.save(pairings)
                    removed = true
                }
                if (active === connection) {
                    active = null
                    failPendingLocked("browser_firefox_disconnected", "Firefox unpairing was requested.")
                }
                ensurePairingCodeLocked()
                publish = true
            }
            if (publish) nextStateLocked().also { state = it } else state
        }
        if (removed) connection.close(CLOSE_PAIRING_FAILED, "unpaired")
        if (publish) onState(value)
    }

    private fun connectionClosed(connection: Connection) {
        val closed: Triple<Boolean, List<CompletableFuture<FirefoxRelayReply>>, FirefoxRelayState?> = synchronized(lock) {
            clients -= connection
            val wasActive = active === connection
            val waiting = if (wasActive) {
                active = null
                pending.values.toList().also { pending.clear() }
            } else emptyList()
            val snapshot = if (wasActive) nextStateLocked().also { state = it } else null
            Triple(wasActive, waiting, snapshot)
        }
        if (closed.first) {
            val reply = FirefoxRelayReply(false, "browser_firefox_disconnected", buildJsonObject {
                put("detail", "Firefox extension disconnected. Reconnect Firefox or switch to the built-in browser.")
            })
            closed.second.forEach { it.complete(reply) }
            closed.third?.let { onState(it) }
        }
    }

    private inner class Connection(private val socket: Socket, private val number: Int) {
        private val input = BufferedInputStream(socket.getInputStream())
        private val output = BufferedOutputStream(socket.getOutputStream())
        private val outputLock = Any()
        private val closedSocket = AtomicBoolean(false)
        val serverNonce = FirefoxRelayProtocol.randomNonce()
        val createdAt = System.currentTimeMillis()
        @Volatile var authenticated = false
        @Volatile var pairingId: String? = null
        @Volatile var lastInboundAt = createdAt
        val isClosed: Boolean get() = closedSocket.get() || socket.isClosed
        private var fragmentOpcode = 0
        private val fragments = ByteArrayOutputStream()

        fun run() {
            try {
                socket.soTimeout = 10_000
                val headers = readHeaders()
                if (headers == null) {
                    closeSocket()
                    return
                }
                val requestLine = headers.requestLine.split(' ')
                if (requestLine.size < 3 || requestLine[0] != "GET") {
                    respond(405, "Method Not Allowed", "")
                    closeSocket()
                    return
                }
                val path = requestLine[1].substringBefore('?')
                when (path) {
                    FirefoxRelayProtocol.HEALTH_PATH -> {
                        val body = buildJsonObject {
                            put("app", FirefoxRelayProtocol.HEALTH_APP)
                            put("protocol", FirefoxRelayProtocol.VERSION)
                        }.toString()
                        respond(200, "OK", body)
                        closeSocket()
                    }
                    FirefoxRelayProtocol.WS_PATH -> {
                        if (!validLoopbackHost(headers.value("host")) || !validOrigin(headers.value("origin")) ||
                            headers.value("upgrade")?.equals("websocket", true) != true ||
                            headers.value("sec-websocket-version") != "13") {
                            respond(403, "Forbidden", "")
                            closeSocket()
                            return
                        }
                        val key = headers.value("sec-websocket-key")?.trim()?.takeIf { it.isNotEmpty() }
                        if (key == null) {
                            respond(400, "Bad Request", "")
                            closeSocket()
                            return
                        }
                        val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                            .digest((key + WS_GUID).toByteArray(StandardCharsets.US_ASCII)))
                        val response = "HTTP/1.1 101 Switching Protocols\r\n" +
                            "Upgrade: websocket\r\nConnection: Upgrade\r\n" +
                            "Sec-WebSocket-Accept: $accept\r\n\r\n"
                        synchronized(outputLock) {
                            output.write(response.toByteArray(StandardCharsets.US_ASCII))
                            output.flush()
                        }
                        socket.soTimeout = 0
                        sendText(buildJsonObject {
                            put("type", "hello")
                            put("protocol", FirefoxRelayProtocol.VERSION)
                            put("nonce", serverNonce)
                        }.toString())
                        readLoop()
                    }
                    else -> {
                        respond(404, "Not Found", "")
                        closeSocket()
                    }
                }
            } catch (_: SocketTimeoutException) {
                closeSocket()
            } catch (_: IOException) {
                closeSocket()
            } catch (_: Exception) {
                closeSocket()
            } finally {
                closeSocket()
            }
        }

        private fun readLoop() {
            while (!isClosed) {
                val frame = readFrame() ?: break
                lastInboundAt = System.currentTimeMillis()
                when (frame.opcode) {
                    0x1 -> {
                        if (fragmentOpcode != 0) return
                        if (!frame.finished) {
                            fragmentOpcode = 0x1
                            fragments.reset()
                            fragments.write(frame.payload)
                            continue
                        }
                        handleText(frame.payload)
                    }
                    0x2 -> Unit
                    0x0 -> {
                        if (fragmentOpcode == 0) return
                        fragments.write(frame.payload)
                        if (fragments.size() > MAX_FRAME_BYTES) return
                        if (frame.finished) {
                            val payload = fragments.toByteArray()
                            val opcode = fragmentOpcode
                            fragmentOpcode = 0
                            fragments.reset()
                            if (opcode == 0x1) handleText(payload)
                        }
                    }
                    0x8 -> {
                        close(CLOSE_NORMAL, "")
                        return
                    }
                    0x9 -> sendFrame(0xA, frame.payload)
                    0xA -> Unit
                    else -> return
                }
            }
        }

        private fun handleText(payload: ByteArray) {
            val root = try {
                Json.parseToJsonElement(payload.toString(StandardCharsets.UTF_8)) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return
            when (root.string("type")) {
                "pair" -> {
                    if (!pairConnection(this, root)) close(CLOSE_PAIRING_FAILED, "pairing failed")
                }
                "auth" -> {
                    if (!authConnection(this, root)) close(CLOSE_PAIRING_FAILED, "pairing failed")
                }
                "response" -> handleResponse(root)
                "unpair" -> handleUnpairFromExtension(this)
                "ping" -> sendText("""{"type":"pong"}""")
                "pong" -> Unit
                "error" -> Unit
            }
        }

        private fun readFrame(): Frame? {
            val first = input.read()
            if (first < 0) return null
            val second = input.read()
            if (second < 0) throw EOFException()
            val finished = (first and 0x80) != 0
            val opcode = first and 0x0f
            if ((first and 0x70) != 0) throw IOException("reserved frame bits")
            val masked = (second and 0x80) != 0
            if (!masked) throw IOException("client frames must be masked")
            var length = (second and 0x7f).toLong()
            if (length == 126L) {
                length = readNumber(2)
            } else if (length == 127L) {
                length = readNumber(8)
            }
            if (length < 0 || length > MAX_FRAME_BYTES) throw IOException("frame too large")
            if (opcode >= 0x8 && (!finished || length > 125)) throw IOException("invalid control frame")
            val mask = readFully(4)
            val payload = readFully(length.toInt())
            for (index in payload.indices) payload[index] = (payload[index].toInt() xor mask[index and 3].toInt()).toByte()
            return Frame(finished, opcode, payload)
        }

        private fun readNumber(bytes: Int): Long {
            var value = 0L
            for (index in 0 until bytes) {
                val next = input.read()
                if (next < 0) throw EOFException()
                value = (value shl 8) or next.toLong()
            }
            return value
        }

        private fun readFully(count: Int): ByteArray {
            val bytes = ByteArray(count)
            var offset = 0
            while (offset < count) {
                val read = input.read(bytes, offset, count - offset)
                if (read < 0) throw EOFException()
                offset += read
            }
            return bytes
        }

        fun sendText(text: String) = sendFrame(0x1, text.toByteArray(StandardCharsets.UTF_8))

        private fun sendFrame(opcode: Int, payload: ByteArray): Boolean {
            if (isClosed) return false
            return try {
                synchronized(outputLock) {
                    if (isClosed) return false
                    output.write(0x80 or opcode)
                    when {
                        payload.size < 126 -> output.write(payload.size)
                        payload.size < 65536 -> {
                            output.write(126)
                            output.write((payload.size shr 8) and 0xff)
                            output.write(payload.size and 0xff)
                        }
                        else -> {
                            output.write(127)
                            for (shift in 56 downTo 0 step 8) {
                                output.write(((payload.size.toLong() shr shift) and 0xff).toInt())
                            }
                        }
                    }
                    output.write(payload)
                    output.flush()
                }
                true
            } catch (_: IOException) {
                closeSocket()
                false
            }
        }

        fun close(code: Int, reason: String) {
            if (closedSocket.get()) return
            val text = reason.take(100).toByteArray(StandardCharsets.UTF_8)
            val payload = ByteArray(2 + text.size)
            payload[0] = ((code shr 8) and 0xff).toByte()
            payload[1] = (code and 0xff).toByte()
            text.copyInto(payload, 2)
            sendFrame(0x8, payload)
            closeSocket()
        }

        internal fun closeSocket() {
            if (closedSocket.compareAndSet(false, true)) {
                runCatching { socket.close() }
                connectionClosed(this)
            }
        }

        private fun respond(code: Int, reason: String, body: String) {
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            val head = "HTTP/1.1 $code $reason\r\nContent-Type: application/json\r\n" +
                "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
            synchronized(outputLock) {
                output.write(head.toByteArray(StandardCharsets.US_ASCII))
                output.write(bytes)
                output.flush()
            }
        }

        private fun readHeaders(): Headers? {
            val buffer = ByteArrayOutputStream()
            while (buffer.size() < MAX_HEADER_BYTES) {
                val next = input.read()
                if (next < 0) return null
                buffer.write(next)
                val bytes = buffer.toByteArray()
                if (bytes.size >= 4 && bytes[bytes.size - 4] == 13.toByte() &&
                    bytes[bytes.size - 3] == 10.toByte() && bytes[bytes.size - 2] == 13.toByte() &&
                    bytes[bytes.size - 1] == 10.toByte()) {
                    val lines = bytes.toString(StandardCharsets.ISO_8859_1).split("\r\n")
                    if (lines.isEmpty()) return null
                    val values = mutableMapOf<String, String>()
                    for (line in lines.drop(1)) {
                        val colon = line.indexOf(':')
                        if (colon <= 0) continue
                        values[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                    }
                    if (values["sec-websocket-key"].orEmpty().length > 512) return null
                    return Headers(lines[0], values)
                }
            }
            return null
        }

        private fun validLoopbackHost(host: String?): Boolean {
            val value = host?.trim()?.lowercase() ?: return false
            return value.startsWith("127.0.0.1:") || value.startsWith("localhost:") ||
                value.startsWith("[::1]:") || value == "127.0.0.1" || value == "localhost"
        }

        private fun validOrigin(origin: String?): Boolean {
            val value = origin?.trim() ?: return true
            return value == "null" || value.startsWith("moz-extension://")
        }
    }

    private data class Frame(val finished: Boolean, val opcode: Int, val payload: ByteArray)

    private data class Headers(val requestLine: String, val values: Map<String, String>) {
        fun value(name: String): String? = values[name.lowercase()]
    }

    private companion object {
        const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        const val MAX_HEADER_BYTES = 16 * 1024
        const val MAX_FRAME_BYTES = 24 * 1024 * 1024
        const val MAX_PAIR_ATTEMPTS = 5
        const val MAX_PAIRINGS = 8
        const val CLOSE_NORMAL = 1000
        const val CLOSE_REPLACED = 4001
        const val CLOSE_TIMEOUT = 4002
        const val CLOSE_INCOMPATIBLE = 4003
        const val CLOSE_PAIRING_FAILED = 4006
        const val RETRY_WAIT_MS = 3_000L
        val RETRY_SAFE = setOf("status", "tabs.list", "shot")
    }
}

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.long(key: String): Long? =
    (this[key] as? JsonPrimitive)?.let { if (it.isString) it.content.toLongOrNull() else it.longOrNull }

private fun JsonObject.bool(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()
