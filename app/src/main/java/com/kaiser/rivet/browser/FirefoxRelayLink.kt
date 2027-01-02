package com.kaiser.rivet.browser

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.json.JSONObject

internal enum class BrowserLink(val message: String) {
    RELAY_UNAVAILABLE("Rivet couldn't start the local Firefox relay. Try again or switch to the built-in browser in Settings."),
    NOT_PAIRED("Pair Firefox with the code shown in Rivet's Browser settings, or switch to the built-in browser in Settings."),
    PAIRING_REQUIRED("Firefox is paired but not connected. Open Firefox with the Rivet extension, or switch to the built-in browser in Settings."),
    DISCONNECTED("Firefox isn't connected. Open Firefox with the Rivet extension, or switch to the built-in browser in Settings."),
    READY("Firefox is connected. Agent tools drive your Firefox tabs.");

    val available get() = this == READY

    /** Choosing Firefox before the extension is paired starts the relay and shows the code. */
    val selectable get() = this == READY || this == NOT_PAIRED || this == PAIRING_REQUIRED || this == DISCONNECTED
}

internal fun BrowserLink.toolCode(): String = when (this) {
    BrowserLink.NOT_PAIRED -> "browser_firefox_not_paired"
    BrowserLink.PAIRING_REQUIRED, BrowserLink.DISCONNECTED -> "browser_firefox_disconnected"
    BrowserLink.RELAY_UNAVAILABLE -> "browser_firefox_relay_unavailable"
    BrowserLink.READY -> "browser_firefox_offline"
}

internal data class LinkResult(
    val ok: Boolean,
    val code: String,
    val body: JSONObject,
    val link: BrowserLink? = null,
)

internal data class FirefoxRelayReport(
    val link: BrowserLink,
    val state: String,
    val paired: Boolean,
    val connected: Boolean,
    val body: JSONObject? = null,
)

internal class FirefoxRelayLink(
    private val context: Context? = null,
    private val direct: FirefoxRelayServer? = null,
) {
    @Volatile
    private var latestStatus: JSONObject? = null

    private suspend fun server(startWhenMissing: Boolean = true): FirefoxRelayServer? {
        direct?.let { return it }
        if (!startWhenMissing) return FirefoxRelayManager.server()
        val app = context ?: return null
        if (!FirefoxRelayManager.isInUse()) FirefoxRelayManager.ensureStarted(app)
        if (FirefoxRelayManager.server() == null) {
            withTimeoutOrNull(2_500L) {
                while (FirefoxRelayManager.server() == null) delay(25L)
            }
        }
        return FirefoxRelayManager.server()
    }

    private suspend fun awaitExtension(relay: FirefoxRelayServer) {
        val state = relay.refreshState()
        if (!state.paired || state.connected) return
        runInterruptible(Dispatchers.IO) { relay.awaitConnection(RECONNECT_WAIT_MS) }
    }

    suspend fun execute(op: String, args: JSONObject, timeoutMs: Long = 35_000): LinkResult {
        val app = context
        if (app != null) FirefoxRelayManager.beginUse(app)
        try {
            val relay = server(startWhenMissing = true) ?: return LinkResult(false, "browser_firefox_relay_unavailable", JSONObject()
                .put("detail", "Rivet couldn't start the local Firefox relay. Try again or switch to the built-in browser."))
            awaitExtension(relay)
            return executeOn(relay, op, args, timeoutMs)
        } finally {
            if (app != null) FirefoxRelayManager.endUse()
        }
    }

    private suspend fun executeOn(relay: FirefoxRelayServer, op: String, args: JSONObject,
                                  timeoutMs: Long): LinkResult {
        val params = runCatching {
            Json.parseToJsonElement(args.toString()).jsonObject
        }.getOrElse { JsonObject(emptyMap()) }
        val reply = runInterruptible(Dispatchers.IO) { relay.execute(op, params, timeoutMs) }
        val body = runCatching { JSONObject(reply.body.toString()) }.getOrElse { JSONObject() }
        val result = LinkResult(reply.ok, reply.code, body)
        if (result.ok && (op == "status" || body.has("url") && body.has("title"))) {
            latestStatus = body
        } else if (!result.ok && reply.code in setOf(
                "browser_firefox_disconnected", "browser_firefox_not_paired",
                "browser_firefox_relay_unavailable", "browser_tool_timeout")) {
            latestStatus = null
        }
        return result
    }

    fun snapshot(): JSONObject? = latestStatus

    suspend fun statusReport(startRelay: Boolean = true, awaitReconnect: Boolean = true): FirefoxRelayReport {
        val app = context
        if (startRelay && app != null) FirefoxRelayManager.beginUse(app)
        try {
            val relay = server(startRelay)
            if (relay == null) {
                val paired = context?.let { app ->
                    runCatching { FirefoxRelayPreferences(app).load().isNotEmpty() }.getOrDefault(false)
                } ?: false
                val link = if (paired) BrowserLink.PAIRING_REQUIRED else BrowserLink.NOT_PAIRED
                return FirefoxRelayReport(link, if (paired) "paired_relay_stopped" else "relay_stopped",
                    paired, false, null)
            }
            if (startRelay && awaitReconnect) awaitExtension(relay)
            val state = relay.refreshState()
            if (!state.paired) {
                latestStatus = null
                return FirefoxRelayReport(BrowserLink.NOT_PAIRED, "unpaired", false, false, null)
            }
            if (!state.connected) {
                return FirefoxRelayReport(BrowserLink.PAIRING_REQUIRED, "paired_not_connected", true, false, null)
            }
            val reply = executeOn(relay, "status", JSONObject(), 5_000)
            return if (reply.ok) {
                FirefoxRelayReport(BrowserLink.READY, "connected", true, true, reply.body)
            } else {
                latestStatus = null
                FirefoxRelayReport(BrowserLink.DISCONNECTED, "connected_unresponsive", true, false, null)
            }
        } finally {
            if (startRelay && app != null) FirefoxRelayManager.endUse()
        }
    }

    suspend fun statusLink(): BrowserLink = statusReport(startRelay = true, awaitReconnect = false).link

    /** Passive context check: never starts the relay or its foreground notification. */
    suspend fun passiveStatusLink(): BrowserLink = statusReport(startRelay = false).link

    private companion object {
        const val RECONNECT_WAIT_MS = 4_000L
    }
}
