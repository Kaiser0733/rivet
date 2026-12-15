package com.kaiser.rivet.browser

import kotlinx.coroutines.CompletableDeferred

internal data class RecoveryPage(
    val selection: BrowserSelection,
    val project: String,
    val window: String,
    val url: String,
    val run: Long?,
    val chat: String?,
    val driving: BrowserDriving,
    val epoch: Long,
)

// Never retain a WebView, form, script or pending action across renderer death.
internal class RendererRestart(
    val page: RecoveryPage,
    val scrollY: Int,
    val agentUse: Boolean,
    val idle: Boolean,
) {
    var restoring = false
    val finished = CompletableDeferred<Boolean>()
}

/** A page may itself be what killed Chromium. Do not loop even if it briefly paints. */
internal class RendererRestartLimit {
    private var window: String? = null
    private var older: Long? = null
    private var newer: Long? = null

    fun admit(id: String, now: Long): Boolean {
        if (window != id) {
            window = id
            older = null
            newer = null
        }
        if (older?.let { now - it < 60_000 } == true) return false
        older = newer
        newer = now
        return true
    }

    fun reset() { window = null }
}

// A manual login is allowed. Automatic recovery must never repeat a credential or consent URL.
internal object RecoveryUrl {
    private val sensitive = Regex(
        "(?i)(^|[^a-z0-9])(accounts?|log[-_]?(in|out)|sign[-_]?(in|on|out)|oauth2?|sso|saml|" +
            "auth|authorize|authentication|challenge|verify|consent|callback|password|reset[-_]?password|" +
            "otp|mfa|2fa|checkout|payment|token|credentials?|signature|sig)([^a-z0-9]|$)",
    )

    private val credentialParameter = Regex("""(?i)(^|[?&;])(code|session|key|ticket|secret|api[-_]?key)=""")

    fun allowed(url: String): Boolean = runCatching {
        if (BrowserOpenPreflight.normalize(url) != url) return false
        val uri = java.net.URI(url)
        val parameters = listOfNotNull(uri.query, uri.fragment)
        if (parameters.any { credentialParameter.containsMatchIn(it) }) return false
        listOf(uri.host, uri.path, uri.query, uri.fragment).none {
            it != null && sensitive.containsMatchIn(it)
        }
    }.getOrDefault(false)
}
