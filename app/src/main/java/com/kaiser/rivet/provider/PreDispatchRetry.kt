package com.kaiser.rivet.provider

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import com.kaiser.rivet.alarm.networkReady
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

// Waits for Android to report a validated network; bounded by the caller's remaining retry window.
internal class NetworkReconnect(private val context: Context) {
    fun ready(): Boolean = context.networkReady()

    suspend fun await(timeoutMs: Long): Boolean {
        if (timeoutMs <= 0L) return ready()
        if (ready()) return true
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { continuation ->
                val finished = AtomicBoolean(false)
                val callback = object : ConnectivityManager.NetworkCallback() {
                    private fun finish(available: Boolean) {
                        if (!finished.compareAndSet(false, true)) return
                        runCatching { manager.unregisterNetworkCallback(this) }
                        if (continuation.isActive) continuation.resume(available)
                    }

                    override fun onAvailable(network: Network) {
                        if (ready()) finish(true)
                    }

                    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                        if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) finish(true)
                    }

                    override fun onUnavailable() = finish(false)
                }
                continuation.invokeOnCancellation {
                    if (finished.compareAndSet(false, true)) {
                        runCatching { manager.unregisterNetworkCallback(callback) }
                    }
                }
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    .build()
                try {
                    manager.registerNetworkCallback(request, callback, Handler(Looper.getMainLooper()))
                } catch (_: RuntimeException) {
                    if (finished.compareAndSet(false, true) && continuation.isActive) continuation.resume(false)
                }
            }
        } ?: false
    }
}

// Pre-dispatch retries get a longer backoff and wait for a reconnect instead of burning
// attempts while the device is offline. Everything here is bounded per turn.
internal class PreDispatchRetryWait(
    private val reconnect: NetworkReconnect,
    private val totalReconnectBudgetMs: Long = RECONNECT_BUDGET_MS,
    private val clock: () -> Long = ::monotonicMillis,
) {
    constructor(context: Context) : this(NetworkReconnect(context))

    private var waitedMs = 0L

    suspend fun waitBeforeRetry(error: ProviderError, delayMs: Long) {
        val connectionLost = error is ProviderError.Network && error.reason == "connection_lost"
        if ((!error.isPreDispatchNetwork() && !connectionLost) || reconnect.ready()) {
            delay(delayMs)
            return
        }
        val remaining = (totalReconnectBudgetMs - waitedMs).coerceAtLeast(0L)
        if (remaining > 0L) {
            val started = clock()
            val online = reconnect.await(remaining)
            waitedMs += (clock() - started).coerceAtLeast(0L)
            if (online) return
        }
        delay(delayMs)
    }

    companion object {
        const val RECONNECT_BUDGET_MS = 120_000L
    }
}
