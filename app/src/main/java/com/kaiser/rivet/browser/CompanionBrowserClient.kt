package com.kaiser.rivet.browser

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build
import android.os.IBinder
import android.os.Process
import com.kaiser.rivet.browser.ipc.BRIDGE
import com.kaiser.rivet.browser.ipc.BROWSER
import com.kaiser.rivet.browser.ipc.BrowserPeerIdentity
import com.kaiser.rivet.browser.ipc.BrowserStatusClient
import com.kaiser.rivet.browser.ipc.BrowserWire
import com.kaiser.rivet.browser.ipc.IRivetBrowser
import com.kaiser.rivet.browser.ipc.PERMISSION
import com.kaiser.rivet.browser.ipc.RIVET
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class BrowserLink(val message: String) {
    ANDROID("Rivet Browser needs Android 9 or later."),
    MISSING("Install the matching Rivet Browser app first."),
    MISMATCH("Rivet couldn’t verify this pair. Use matching release builds."),
    OFFLINE("No reply from Rivet Browser. Check the app and try again."),
    READY("Rivet Browser replied. Only you can browse."),
    PRIVATE("Private tab. Only you can see or control it."),
    PAUSED("Paused. Check the tab in Rivet Browser."),
    VERIFY("Check the result in Rivet Browser. Nothing was retried.");

    val available get() = this == READY || this == PRIVATE || this == PAUSED || this == VERIFY
}

/** User-initiated, one-shot status. No navigation, page content, account or task crosses this link. */
internal class CompanionBrowserClient(private val app: Context) {
    private val activity = ComponentName(BROWSER, "$BROWSER.companion.BrowserActivity")
    private val endpoint = ComponentName(BROWSER, BRIDGE)

    @Suppress("DEPRECATION")
    private fun verify(): BrowserLink {
        if (Build.VERSION.SDK_INT < 28) return BrowserLink.ANDROID
        val pm = app.packageManager
        try {
            pm.getApplicationInfo(BROWSER, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return BrowserLink.MISSING
        } catch (_: RuntimeException) {
            return BrowserLink.MISMATCH
        }
        return try {
            val pair = BrowserPeerIdentity.onDevice(app)
            val service = pm.getServiceInfo(endpoint, 0)
            val launcher = pm.getActivityInfo(activity, 0)
            val guard = pm.getPermissionInfo(PERMISSION, 0)
            if (app.packageName != RIVET || pair?.companionIntent(Process.myUid())?.component != endpoint ||
                !service.enabled || !service.exported || service.permission != PERMISSION ||
                !launcher.enabled || !launcher.exported || guard.packageName != BROWSER ||
                guard.protectionLevel != PermissionInfo.PROTECTION_SIGNATURE ||
                pm.checkPermission(PERMISSION, RIVET) != PackageManager.PERMISSION_GRANTED
            ) BrowserLink.MISMATCH else BrowserLink.READY
        } catch (_: Exception) {
            BrowserLink.MISMATCH
        }
    }

    suspend fun status(): BrowserLink {
        val checked = withContext(Dispatchers.IO) { verify() }
        if (!checked.available) return checked
        val pair = BrowserPeerIdentity.onDevice(app) ?: return BrowserLink.MISMATCH
        return withContext(Dispatchers.Main.immediate) {
            val reply = CompletableDeferred<BrowserLink>()
            val binding = object : ServiceConnection {
                var client: BrowserStatusClient? = null
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    if (reply.isCompleted || name != endpoint || client != null) return lost()
                    val peer = IRivetBrowser.Stub.asInterface(binder) ?: return lost()
                    client = BrowserStatusClient.forPair(peer, pair) { state ->
                        reply.complete(when (state) {
                            BrowserWire.State.PRIVATE -> BrowserLink.PRIVATE
                            BrowserWire.State.CHECK_RESULT -> BrowserLink.VERIFY
                            BrowserWire.State.PAUSED, BrowserWire.State.WATCH -> BrowserLink.PAUSED
                            BrowserWire.State.DETACHED, BrowserWire.State.USER -> BrowserLink.READY
                        })
                    }.also { it.connect() }
                }
                private fun lost() { reply.complete(BrowserLink.OFFLINE) }
                override fun onServiceDisconnected(name: ComponentName) = lost()
                override fun onBindingDied(name: ComponentName) = lost()
                override fun onNullBinding(name: ComponentName) = lost()
            }
            try {
                val ok = try {
                    app.bindService(Intent().setComponent(endpoint), binding, Context.BIND_AUTO_CREATE)
                } catch (_: RuntimeException) { false }
                if (!ok) BrowserLink.OFFLINE
                else withTimeoutOrNull(3_000) { reply.await() } ?: BrowserLink.OFFLINE
            } finally {
                reply.cancel()
                binding.client?.close()
                runCatching { app.unbindService(binding) }
            }
        }
    }

    // No implicit intents or extras. Bring the user's existing tab forward, never replay a URL.
    fun launch(owner: Activity): Boolean {
        if (owner.isFinishing || owner.isDestroyed || !owner.hasWindowFocus() ||
            verify() != BrowserLink.READY) return false
        return try {
            owner.startActivity(Intent.makeMainActivity(activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: RuntimeException) { false }
    }
}
