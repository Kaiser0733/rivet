package com.kaiser.rivet.browser.companion.engine

import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.kaiser.rivet.browser.companion.BrowserAddressPolicy
import com.kaiser.rivet.browser.companion.BrowserChrome
import com.kaiser.rivet.browser.companion.ManualBrowser
import com.kaiser.rivet.browser.companion.ManualBrowser.Notice
import com.kaiser.rivet.browser.companion.R
import com.kaiser.rivet.browser.companion.engine.Navigation.History
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.NavigationDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse

internal class GeckoBrowserDelegates(
    val session: GeckoSession,
    val visit: TabVisit,
    private val browser: ManualBrowser,
    private val downloads: HumanDownloads,
    private val current: () -> Boolean,
    private val screen: () -> BrowserChrome?
) : NavigationDelegate, GeckoSession.ProgressDelegate, GeckoSession.ContentDelegate,
    PromptDelegate, PermissionDelegate, MediaSession.Delegate {

    private val document = BrowserDocument(browser, visit)
    private val main = Handler(Looper.getMainLooper())
    private var disposed = false
    private val valid get() = !disposed && current() && browser.live === visit
    private val human get() = valid && browser.manual
    private val active get() = valid && browser.sessionActive
    private val driving get() = active
    private val canDrive get() = human || browser.agentDriving
    private val timeout = Runnable {
        if (browser.manual && document.pending) browser.cancelLoad()
        else if (browser.agentDriving && document.pending) browser.agentCancelLoad()
    }
    private var audio: GeckoResult<Int>? = null
    private val deny = Runnable { dismissPermission() }

    fun install() {
        session.navigationDelegate = this
        session.progressDelegate = this
        session.contentDelegate = this
        session.permissionDelegate = this
        session.promptDelegate = this
        session.mediaSessionDelegate = this
    }

    fun dispose() {
        disposed = true
        main.removeCallbacks(timeout)
        dismissPermission()
        downloads.abandon(visit)
    }

    fun navigate(load: Load, command: Navigation) {
        check(canDrive)
        if (document.pending) session.stop()
        leave()
        document.begin(load)
        main.postDelayed(timeout, 90_000)
        when (command) {
            is Navigation.Go -> session.loadUri(command.target.address)
            History.BACK -> session.goBack()
            History.FORWARD -> session.goForward()
            History.RELOAD -> session.reload()
        }
    }

    private fun leave() {
        dismissPermission()
        downloads.abandon(visit)
        main.removeCallbacks(timeout)
    }

    override fun onLoadRequest(session: GeckoSession, request: NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> {
        val popup = request.target == NavigationDelegate.TARGET_WINDOW_NEW
        if (!driving || popup || BrowserAddressPolicy.web(request.uri) == null) {
            if (driving) {
                if (popup) browser.blocked(visit, Notice.POPUP)
                else document.refuse(Notice.BLOCKED)
            }
            return GeckoResult.fromValue(AllowOrDeny.DENY)
        }
        return GeckoResult.fromValue(AllowOrDeny.ALLOW)
    }

    override fun onSubframeLoadRequest(
        session: GeckoSession, request: NavigationDelegate.LoadRequest
    ): GeckoResult<AllowOrDeny> {
        val safe = driving && request.target != NavigationDelegate.TARGET_WINDOW_NEW &&
            (request.uri == "about:blank" || request.uri == "about:srcdoc" ||
                BrowserAddressPolicy.web(request.uri) != null)
        return GeckoResult.fromValue(if (safe) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
    }

    override fun onPageStart(session: GeckoSession, url: String) {
        if (!driving || url == "about:blank") return
        if (!document.pending) {
            leave()
            main.postDelayed(timeout, 90_000)
        }
        document.start(url)
    }

    override fun onLocationChange(
        session: GeckoSession, url: String?, perms: List<ContentPermission>, hasUserGesture: Boolean
    ) {
        if (!driving || url == "about:blank" && browser.origin == null) return
        dismissPermission()
        if (!document.location(url)) {
            if (!document.pending) document.start(url)
            document.refuse(Notice.BLOCKED)
            session.stop()
        }
        if (!document.pending) main.removeCallbacks(timeout)
    }

    override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
        if (driving) document.changed(History.BACK, canGoBack)
    }

    override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
        if (driving) document.changed(History.FORWARD, canGoForward)
    }

    override fun onPageStop(session: GeckoSession, success: Boolean) {
        if (!driving) return
        document.stop(success)
        if (!document.pending) main.removeCallbacks(timeout)
    }

    override fun onLoadError(
        session: GeckoSession, uri: String?, error: WebRequestError
    ): GeckoResult<String>? {
        if (driving) {
            main.removeCallbacks(timeout)
            document.refuse(Notice.FAILED)
        }
        return null
    }

    override fun onTitleChange(session: GeckoSession, title: String?) {
        if (driving) browser.titleChanged(visit, title)
    }

    override fun onCrash(session: GeckoSession) = lost()
    override fun onKill(session: GeckoSession) = lost()

    private fun lost() {
        if (valid) browser.rendererLost(visit)
    }

    override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
        val input = response.body ?: return
        if (!human || screen() == null || !response.isSecure || response.statusCode !in 200..299 ||
            BrowserAddressPolicy.web(response.uri) == null) {
            runCatching { input.close() }
            if (driving) document.refuse(Notice.BLOCKED)
            return
        }
        downloads.offer(visit, input)
        document.finish(false, Notice.PRIVATE)
        main.removeCallbacks(timeout)
    }

    override fun onRepostConfirmPrompt(
        session: GeckoSession, prompt: PromptDelegate.RepostConfirmPrompt
    ): GeckoResult<PromptDelegate.PromptResponse> {
        if (driving) document.refuse(Notice.REPOST)
        return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.DENY))
    }

    override fun onPopupPrompt(
        session: GeckoSession, prompt: PromptDelegate.PopupPrompt
    ): GeckoResult<PromptDelegate.PromptResponse> {
        if (driving) browser.blocked(visit, Notice.POPUP)
        return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.DENY))
    }

    override fun onFilePrompt(
        session: GeckoSession, prompt: PromptDelegate.FilePrompt
    ): GeckoResult<PromptDelegate.PromptResponse> {
        if (driving) browser.blocked(visit, Notice.DENIED)
        return GeckoResult.fromValue(prompt.dismiss())
    }

    override fun onAndroidPermissionsRequest(
        session: GeckoSession, permissions: Array<out String>?, callback: PermissionDelegate.Callback
    ) {
        callback.reject()
        if (driving) browser.blocked(visit, Notice.DENIED)
    }

    override fun onMediaPermissionRequest(
        session: GeckoSession, uri: String, video: Array<out PermissionDelegate.MediaSource>?,
        audio: Array<out PermissionDelegate.MediaSource>?, callback: PermissionDelegate.MediaCallback
    ) {
        callback.reject()
        if (driving) browser.blocked(visit, Notice.DENIED)
    }

    override fun onContentPermissionRequest(
        session: GeckoSession, perm: ContentPermission
    ): GeckoResult<Int> {
        val bar = screen()?.permissions
        val origin = BrowserAddressPolicy.web(perm.uri)?.origin
        if (!driving || bar == null || origin == null || origin != browser.origin || audio != null ||
            perm.permission != PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE) {
            if (driving && perm.permission in setOf(PermissionDelegate.PERMISSION_GEOLOCATION,
                    PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION)) browser.blocked(visit, Notice.DENIED)
            return GeckoResult.fromValue(ContentPermission.VALUE_DENY)
        }
        val answer = GeckoResult<Int>()
        audio = answer
        bar.addView(TextView(bar.context).apply { setText(R.string.audio_prompt) })
        val buttons = LinearLayout(bar.context)
        bar.addView(buttons)
        fun choice(label: Int, allow: Boolean) {
            buttons.addView(Button(bar.context).apply {
                setText(label)
                setOnClickListener {
                    if (answer === audio) dismissPermission(allow && human && screen() != null && browser.origin == origin)
                }
            })
        }
        choice(R.string.deny, false)
        choice(R.string.allow, true)
        main.postDelayed(deny, 30_000)
        return answer
    }

    fun dismissPermission(allowed: Boolean = false) {
        val request = audio ?: return
        audio = null
        main.removeCallbacks(deny)
        screen()?.permissions?.removeAllViews()
        request.complete(if (allowed) ContentPermission.VALUE_ALLOW else ContentPermission.VALUE_DENY)
    }

    private fun media(playing: Boolean) {
        if (valid) browser.playing(playing)
    }

    override fun onPlay(session: GeckoSession, mediaSession: MediaSession) = media(true)
    override fun onPause(session: GeckoSession, mediaSession: MediaSession) = media(false)
    override fun onStop(session: GeckoSession, mediaSession: MediaSession) = media(false)
    override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) = media(false)
}
