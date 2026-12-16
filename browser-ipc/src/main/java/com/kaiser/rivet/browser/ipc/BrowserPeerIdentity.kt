package com.kaiser.rivet.browser.ipc

import android.annotation.TargetApi
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.UserHandle
import java.security.MessageDigest

internal const val RIVET = "com.kaiser.rivet"
internal const val BROWSER = "com.kaiser.rivet.browser"
internal const val BRIDGE = "$BROWSER.companion.ipc.BrowserBridgeService"
internal const val PERMISSION = "$BROWSER.permission.BRIDGE"

internal class BrowserPeerIdentity(private val pin: Pin, private val installed: (String) -> App?) {
    data class Pin(val sha256: String, val debuggable: Boolean) {
        init { require(sha256.matches(Regex("[0-9a-f]{64}"))) }
    }

    data class App(val name: String, val uid: Int, val current: Pin)

    fun accepts(callingUid: Int, localUid: Int, localPackage: String): Boolean {
        if (callingUid <= 0 || localUid <= 0 || callingUid == localUid) return false
        val remote = when (localPackage) {
            RIVET -> BROWSER
            BROWSER -> RIVET
            else -> return false
        }
        return installed(localPackage) == App(localPackage, localUid, pin) &&
            installed(remote) == App(remote, callingUid, pin)
    }

    fun companionIntent(localUid: Int): Intent? {
        val uid = installed(BROWSER)?.uid ?: return null
        if (!accepts(uid, localUid, RIVET)) return null
        return Intent().setClassName(BROWSER, BRIDGE)
    }

    companion object {
        // No installed cert, signer history, intent extra or QA flag can supply a trust root.
        fun deploymentPin() = Pin("5a945192c086e9412e36d3af3f5c270198d581982b0a7b6e9b67cff3bc7fa80b", false)

        fun onDevice(context: Context): BrowserPeerIdentity? {
            if (Build.VERSION.SDK_INT < 28) return null
            val pin = deploymentPin()
            val pm = context.packageManager
            return BrowserPeerIdentity(pin) { name ->
                runCatching { resolve(pm, name) }.getOrNull()
            }
        }

        @TargetApi(28)
        @Suppress("DEPRECATION")
        internal fun resolve(pm: PackageManager, name: String): App? {
            val info = pm.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES)
            val app = info.applicationInfo ?: return null
            if (info.packageName != name || !app.enabled || info.sharedUserId != null) return null
            if (UserHandle.getUserHandleForUid(app.uid) != Process.myUserHandle()) return null
            if (pm.getPackagesForUid(app.uid)?.singleOrNull() != name) return null
            val signer = info.signingInfo?.apkContentsSigners?.singleOrNull() ?: return null
            val digest = MessageDigest.getInstance("SHA-256").digest(signer.toByteArray())
            val sha = digest.joinToString("") { "%02x".format(it) }
            return App(name, app.uid, Pin(sha, app.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0))
        }
    }
}
