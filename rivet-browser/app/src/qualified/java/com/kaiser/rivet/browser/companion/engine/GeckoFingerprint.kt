package com.kaiser.rivet.browser.companion.engine

import java.util.Locale
import org.json.JSONObject
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoSessionSettings

/**
 * GeckoView defaults already use Firefox's mobile UA and TLS stack. Set them explicitly so a
 * future engine update cannot fall back to a generic WebView-like identity, and expose the
 * same storage/cookie and navigator cleanup as the built-in browser.
 */
internal object GeckoFingerprint {
    private fun jsString(value: String): String = JSONObject.quote(value).replace("\\/", "/")

    fun userAgent(): String = org.mozilla.geckoview.BuildConfig.USER_AGENT_GECKOVIEW_MOBILE

    fun localeTag(): String =
        Locale.getDefault().toLanguageTag().takeIf { it.isNotBlank() && it != "und" } ?: "en-US"

    fun locales(): Array<String> = arrayOf(localeTag())

    fun sessionSettings(): GeckoSessionSettings = GeckoSessionSettings.Builder()
        .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
        .userAgentOverride(userAgent())
        .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
        .displayMode(GeckoSessionSettings.DISPLAY_MODE_BROWSER)
        .useTrackingProtection(false)
        .allowJavascript(true)
        .build()

    fun contentBlocking(): ContentBlocking.Settings = ContentBlocking.Settings.Builder()
        .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
        .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
        .cookiePurging(false)
        .build()

    fun script(): String {
        val tag = localeTag()
        val base = tag.substringBefore('-')
        val langs = (if (tag != base) listOf(tag, base) else listOf(tag))
            .joinToString(",") { jsString(it) }
        val cores = runCatching { Runtime.getRuntime().availableProcessors() }
            .getOrDefault(8).coerceIn(4, 16)
        return """
(function(){
  'use strict';
  var nav = (typeof navigator !== 'undefined') ? navigator : null;
  var navProto = (typeof Navigator !== 'undefined') ? Navigator.prototype : null;
  var lang = ${jsString(tag)}, langs = Object.freeze([$langs]), cores = $cores;
  function prop(obj, name, getter) {
    try {
      if (!obj) return;
      var own = Object.getOwnPropertyDescriptor(obj, name);
      if (own && own.configurable === false) return;
      Object.defineProperty(obj, name, {get: getter, configurable: true, enumerable: true});
    } catch (_) {}
  }
  if (navProto) {
    prop(navProto, 'webdriver', function () { return false; });
    prop(navProto, 'language', function () { return lang; });
    prop(navProto, 'languages', function () { return langs; });
    prop(navProto, 'hardwareConcurrency', function () { return cores; });
    prop(navProto, 'deviceMemory', function () { return 8; });
    prop(navProto, 'maxTouchPoints', function () { return 5; });
    prop(navProto, 'pdfViewerEnabled', function () { return true; });
  }
  if (nav) {
    prop(nav, 'webdriver', function () { return false; });
    prop(nav, 'language', function () { return lang; });
    prop(nav, 'languages', function () { return langs; });
    prop(nav, 'hardwareConcurrency', function () { return cores; });
    prop(nav, 'deviceMemory', function () { return 8; });
    prop(nav, 'maxTouchPoints', function () { return 5; });
    prop(nav, 'pdfViewerEnabled', function () { return true; });
  }
  try {
    if (typeof window !== 'undefined') {
      var markers = Object.keys(window).filter(function (key) {
        return /^(__webdriver|__selenium|__driver|__fxdriver|__playwright|__puppeteer|__nightmare|cdc_|_Selenium|_phantom|callPhantom|domAutomation)/.test(key);
      });
      for (var i = 0; i < markers.length; i++) {
        try { delete window[markers[i]]; } catch (_) {}
      }
      prop(window, 'domAutomation', function () { return undefined; });
      prop(window, 'domAutomationController', function () { return undefined; });
    }
  } catch (_) {}
})()
""".trimIndent()
    }
}
