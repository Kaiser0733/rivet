package com.kaiser.rivet.runtime

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.kaiser.rivet.browser.BrowserBackend
import com.kaiser.rivet.browser.BrowserRuntime
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlin.concurrent.thread

/**
 * Local bridge for the PATH shims (`xdg-open`, clipboard helpers). The shims run as
 * the same Android UID inside the terminal sandbox, but only the app process can
 * start a VIEW intent or use ClipboardManager. A loopback listener with a random
 * per-process token carries only open-URL and clipboard requests; no token, file or
 * project data is exposed.
 */
internal fun terminalShimEnvironment(
    shimsReady: Boolean,
    endpoint: () -> TerminalBridge.Endpoint?,
): List<String> = if (!shimsReady) emptyList() else endpoint()?.environment().orEmpty()

internal class TerminalBridge(
    context: Context,
    private val browserBackend: () -> BrowserBackend = { currentBrowserBackend(context) },
) {
    private val app = context.applicationContext ?: context
    private val token = ByteArray(16).also(SecureRandom()::nextBytes)
        .joinToString("") { "%02x".format(it) }
    private val lock = Any()
    private var server: ServerSocket? = null

    data class Endpoint(val port: Int, val token: String) {
        fun environment(): List<String> = listOf(
            "RIVET_TERMINAL_BRIDGE=127.0.0.1:$port",
            "RIVET_TERMINAL_BRIDGE_TOKEN=$token",
        )
    }

    fun ensureStarted(): Endpoint? = synchronized(lock) {
        val live = server
        if (live != null && !live.isClosed) return Endpoint(live.localPort, token)
        return try {
            val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
            server = socket
            thread(name = "RivetTerminalBridge", isDaemon = true) { acceptLoop(socket) }
            Endpoint(socket.localPort, token)
        } catch (_: Exception) {
            null
        }
    }

    fun close() = synchronized(lock) {
        try { server?.close() } catch (_: IOException) { }
        server = null
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try { socket.accept() } catch (_: Exception) { break }
            thread(name = "RivetTerminalBridgeClient", isDaemon = true) { handleClient(client) }
        }
    }

    private fun handleClient(client: Socket) {
        try {
            client.use { socket ->
                socket.soTimeout = 5_000
                val input = BufferedInputStream(socket.getInputStream())
                val output = BufferedOutputStream(socket.getOutputStream())
                val line = readLine(input) ?: return
                output.write((handleLine(line) + "\n").toByteArray(Charsets.UTF_8))
                output.flush()
            }
        } catch (_: Exception) { /* A malformed or abandoned request never affects the app. */ }
    }

    private fun readLine(input: BufferedInputStream): String? {
        val bytes = java.io.ByteArrayOutputStream()
        while (true) {
            val value = input.read()
            if (value < 0) return if (bytes.size() == 0) null else bytes.toString(Charsets.UTF_8.name())
            if (value == '\n'.code) return bytes.toString(Charsets.UTF_8.name())
            bytes.write(value)
            if (bytes.size() > MAX_LINE_BYTES) return null
        }
    }

    internal fun handleLine(line: String): String {
        val parts = line.split('\t')
        if (parts.size != 4 || parts[0] != "RIVET1") return error("Invalid terminal bridge request.")
        if (!MessageDigest.isEqual(parts[1].toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8))) {
            return error("Terminal bridge authentication failed.")
        }
        val payload = if (parts[3] == "-") ByteArray(0) else try {
            Base64.getDecoder().decode(parts[3])
        } catch (_: IllegalArgumentException) {
            return error("Invalid terminal bridge payload.")
        }
        if (payload.size > MAX_TEXT_BYTES) return error("Text is too large.")
        val text = try { String(payload, Charsets.UTF_8) } catch (_: Exception) {
            return error("Invalid terminal bridge text.")
        }
        return when (parts[2]) {
            "OPEN" -> open(text)?.let(::error) ?: "OK"
            "CLIP_SET" -> setClipboard(text)?.let(::error) ?: "OK"
            "CLIP_GET" -> {
                val value = getClipboard()
                "OK\t" + Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))
            }
            else -> error("Unknown terminal bridge command.")
        }
    }

    /** Replies with null on success or a plain-words error. */
    internal fun open(raw: String): String? {
        if (raw.isEmpty() || raw.length > 4096 ||
            raw.any { it.isISOControl() || it.isWhitespace() }) {
            return "Only http and https links can be opened."
        }
        val uri = try { Uri.parse(raw) } catch (_: Exception) { null }
            ?: return "Only http and https links can be opened."
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null) {
            return "Only plain http and https links can be opened."
        }
        val backend = try { browserBackend() } catch (_: Exception) { BrowserBackend.BUILT_IN }
        if (backend == BrowserBackend.COMPANION && scheme == "https") {
            val companion = Intent(Intent.ACTION_VIEW, uri)
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .setPackage(BROWSER_PACKAGE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                app.startActivity(companion)
                return null
            } catch (_: Exception) {
                // A missing or mismatched companion falls through to the system browser
                // instead of dropping a login link.
            }
        }
        val target = Intent(Intent.ACTION_VIEW, uri)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Match OpenInBrowserButton: resolve the user's default web browser, not a
        // native app registered for this host.
        target.selector = Intent(Intent.ACTION_VIEW, Uri.parse("https://browser.invalid/"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        return try {
            app.startActivity(target)
            null
        } catch (_: ActivityNotFoundException) {
            "No browser is available to open this link."
        } catch (_: SecurityException) {
            "Android would not open this link."
        } catch (_: Exception) {
            "Could not open this link."
        }
    }

    internal fun setClipboard(text: String): String? {
        val clipboard = try {
            app.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        } catch (_: Exception) { null } ?: return "Clipboard is unavailable."
        return try {
            clipboard.setPrimaryClip(ClipData.newPlainText("Rivet terminal", text))
            null
        } catch (_: Exception) {
            "Android would not copy to the clipboard."
        }
    }

    internal fun getClipboard(): String {
        val clipboard = try {
            app.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        } catch (_: Exception) { null } ?: return ""
        return try {
            clipboard.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(app)?.toString().orEmpty()
        } catch (_: Exception) { "" }
    }

    private fun error(message: String) =
        "ERR\t" + message.replace(Regex("[\\t\\r\\n]+"), " ").take(300)

    companion object {
        const val BROWSER_PACKAGE = "com.kaiser.rivet.browser"
        private const val MAX_TEXT_BYTES = 1024 * 1024
        private const val MAX_LINE_BYTES = 2 * 1024 * 1024

        @Volatile private var shared: TerminalBridge? = null

        fun forApp(context: Context): TerminalBridge {
            val app = context.applicationContext ?: context
            val existing = shared
            if (existing != null && existing.app === app) return existing
            return synchronized(this) {
                val current = shared
                if (current != null && current.app === app) current
                else TerminalBridge(app).also { shared = it }
            }
        }

        private fun currentBrowserBackend(context: Context): BrowserBackend {
            val app = context.applicationContext
            return try {
                BrowserRuntime.router(app as Application).current.value.backend
            } catch (_: Exception) {
                try {
                    when (app.getSharedPreferences("browser_backend", Context.MODE_PRIVATE)
                        .getString("choice", null)) {
                        null, "built_in" -> BrowserBackend.BUILT_IN
                        "companion" -> BrowserBackend.COMPANION
                        else -> BrowserBackend.DISABLED
                    }
                } catch (_: Exception) { BrowserBackend.BUILT_IN }
            }
        }
    }
}
