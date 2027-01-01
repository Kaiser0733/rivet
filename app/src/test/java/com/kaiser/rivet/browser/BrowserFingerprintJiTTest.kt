package com.kaiser.rivet.browser

import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserFingerprintJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    private fun fingerprint(): Any? = runCatching {
        Class.forName("com.kaiser.rivet.browser.BrowserFingerprint").getField("INSTANCE").get(null)
    }.getOrNull()

    private fun call(name: String, vararg args: Any?): String? {
        val target = fingerprint() ?: return null
        val method = target.javaClass.methods.firstOrNull {
            it.name == name && it.parameterCount == args.size
        } ?: return null
        return runCatching { method.invoke(target, *args) as? String }.getOrNull()
    }

    @Test fun visualUserAgentIsRealAndroidChromeWithoutWebViewMarkers() {
        assertNotNull("BrowserFingerprint is missing", fingerprint())
        val mobile = call("visualUserAgent", app, false)
        assertNotNull(mobile)
        assertTrue(mobile!!, mobile.contains("Android"))
        assertTrue(mobile, mobile.contains("Mobile Safari/537.36"))
        assertFalse(mobile, "wv" in mobile)
        assertFalse(mobile, "Version/4.0" in mobile)
        val desktop = call("visualUserAgent", app, true)
        assertNotNull(desktop)
        assertTrue(desktop!!, desktop.contains("X11; Linux x86_64"))
        assertFalse(desktop, "wv" in desktop)
    }

    @Test fun scriptNormalizesNavigatorAndRemovesAutomationMarkers() {
        assertNotNull("BrowserFingerprint is missing", fingerprint())
        val ua = call("visualUserAgent", app, false)
        val script = call("script", app, false, ua)
        assertNotNull(script)
        val js = script!!
        for (needle in listOf(
            "webdriver", "userAgentData", "Google Chrome", "language", "languages",
            "platform", "hardwareConcurrency", "deviceMemory", "maxTouchPoints",
            "pdfViewerEnabled", "plugins", "window.chrome", "domAutomation",
            "__webdriver", "__playwright", "__puppeteer",
        )) assertTrue("missing $needle", needle in js)
        assertFalse("script must not carry a WebView token", "wv)" in js)
        assertTrue("script must use the resolved mobile UA", js.contains(ua!!))
    }

    @Test fun browserDefaultsKeepStorageAndAllowEmbeddedSignInCookies() {
        val source = listOf(
            java.io.File("src/main/java/com/kaiser/rivet/browser/BrowserSession.kt"),
            java.io.File("app/src/main/java/com/kaiser/rivet/browser/BrowserSession.kt"),
        ).first { it.isFile }.readText()
        assertTrue(source.contains("prefs.getBoolean(\"block_third_party\", false)"))
        assertTrue(source.contains("prefs.getBoolean(\"desktop\", BrowserDesktopMode.DEFAULT_DESKTOP)"))
        assertTrue("WebView.setWebContentsDebuggingEnabled(false)" in source)
        assertTrue("BrowserFingerprint.script(app, _state.value.desktopMode)" in source)
        assertTrue("runCatching { WebView.setWebContentsDebuggingEnabled(false) }" in source)
    }
}
