package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.webkit.WebView
import java.util.Locale
import org.json.JSONObject

/**
 * Runtime fingerprint values for the built-in WebView. They mirror what stock Chrome on the
 * same device reports; the heavy lifting is in settings, and the page script only closes
 * remaining WebView-specific gaps (the old WebView UA token, userAgentData brands, missing
 * navigator fields and common automation globals).
 */
internal object BrowserFingerprint {
    private const val FALLBACK_CHROME = 131

    private fun jsString(value: String): String = JSONObject.quote(value).replace("\\/", "/")

    fun chromeMajor(): Int {
        val version = runCatching { WebView.getCurrentWebViewPackage()?.versionName }.getOrNull()
        return version?.substringBefore('.')?.toIntOrNull()?.takeIf { it in 60..300 } ?: FALLBACK_CHROME
    }

    fun deviceModel(): String {
        val raw = runCatching { Build.MODEL }.getOrNull().orEmpty()
            .replace(Regex("\\s+"), " ")
            .replace(Regex("[^A-Za-z0-9 _()\\-]"), " ")
            .trim()
        return raw.takeIf { it.isNotEmpty() } ?: "Pixel 8"
    }

    fun androidRelease(): String =
        runCatching { Build.VERSION.RELEASE }.getOrNull()?.takeIf { it.isNotBlank() } ?: "14"

    fun platform(desktop: Boolean): String {
        if (desktop) return "Linux x86_64"
        val abis = runCatching { Build.SUPPORTED_ABIS.toList() }.getOrDefault(emptyList())
        return when {
            abis.any { it.contains("arm64") } -> "Linux aarch64"
            abis.any { it.contains("armeabi") || it.contains("arm") } -> "Linux armv81"
            abis.any { it.contains("x86_64") } -> "Linux x86_64"
            else -> "Linux aarch64"
        }
    }

    fun languages(locale: Locale = Locale.getDefault()): List<String> {
        val tag = locale.toLanguageTag().takeIf { it.isNotBlank() && it != "und" } ?: "en-US"
        val base = tag.substringBefore('-')
        return if (tag != base) listOf(tag, base) else listOf(tag)
    }

    fun hardwareCores(): Int =
        runCatching { Runtime.getRuntime().availableProcessors() }.getOrDefault(8).coerceIn(4, 16)

    fun deviceMemoryGb(context: Context): Int {
        val total = runCatching {
            val manager = context.getSystemService(ActivityManager::class.java)
            val info = ActivityManager.MemoryInfo()
            manager?.getMemoryInfo(info)
            info.totalMem
        }.getOrDefault(0L)
        val gb = (total / (1024L * 1024L * 1024L)).toInt().coerceIn(2, 16)
        var power = 2
        while (power * 2 <= gb && power < 16) power *= 2
        return power
    }

    fun visualUserAgent(context: Context, desktop: Boolean): String {
        val major = chromeMajor()
        return if (desktop) BrowserDesktopMode.desktopUserAgent(major)
        else BrowserDesktopMode.mobileUserAgent(major, deviceModel(), androidRelease())
    }

    fun readerUserAgent(): String =
        BrowserDesktopMode.mobileUserAgent(chromeMajor(), deviceModel(), androidRelease())

    fun script(context: Context, desktop: Boolean, userAgent: String = visualUserAgent(context, desktop)): String {
        val major = chromeMajor()
        val locale = Locale.getDefault().toLanguageTag().takeIf { it.isNotBlank() && it != "und" } ?: "en-US"
        val langList = languages().joinToString(",") { jsString(it) }
        val android = androidRelease()
        val model = deviceModel()
        val platform = platform(desktop)
        val cores = hardwareCores()
        val memory = deviceMemoryGb(context)
        val mobile = !desktop
        val ua = jsString(userAgent)
        val appVersion = jsString(userAgent.removePrefix("Mozilla/"))
        return """
(function(){
  'use strict';
  var ua = $ua, appVersion = $appVersion, mobile = $mobile;
  var lang = ${jsString(locale)}, langs = Object.freeze([$langList]);
  var platform = ${jsString(platform)}, cores = $cores, memory = $memory;
  var major = "$major", android = ${jsString(android)}, model = ${jsString(model)};
  function prop(obj, name, getter) {
    try {
      if (!obj) return;
      var own = Object.getOwnPropertyDescriptor(obj, name);
      if (own && own.configurable === false) return;
      Object.defineProperty(obj, name, {get: getter, configurable: true, enumerable: true});
    } catch (_) {}
  }
  var nav = (typeof navigator !== 'undefined') ? navigator : null;
  var navProto = (typeof Navigator !== 'undefined') ? Navigator.prototype : null;
  if (navProto) {
    prop(navProto, 'webdriver', function () { return false; });
    prop(navProto, 'userAgent', function () { return ua; });
    prop(navProto, 'appVersion', function () { return appVersion; });
    prop(navProto, 'language', function () { return lang; });
    prop(navProto, 'languages', function () { return langs; });
    prop(navProto, 'platform', function () { return platform; });
    prop(navProto, 'vendor', function () { return 'Google Inc.'; });
    prop(navProto, 'vendorSub', function () { return ''; });
    prop(navProto, 'productSub', function () { return '20030107'; });
    prop(navProto, 'appName', function () { return 'Netscape'; });
    prop(navProto, 'appCodeName', function () { return 'Mozilla'; });
    prop(navProto, 'hardwareConcurrency', function () { return cores; });
    prop(navProto, 'deviceMemory', function () { return memory; });
    prop(navProto, 'maxTouchPoints', function () { return 5; });
    prop(navProto, 'pdfViewerEnabled', function () { return true; });
  }
  if (nav) {
    prop(nav, 'webdriver', function () { return false; });
    prop(nav, 'language', function () { return lang; });
    prop(nav, 'languages', function () { return langs; });
    prop(nav, 'platform', function () { return platform; });
    prop(nav, 'hardwareConcurrency', function () { return cores; });
    prop(nav, 'deviceMemory', function () { return memory; });
    prop(nav, 'maxTouchPoints', function () { return 5; });
    prop(nav, 'pdfViewerEnabled', function () { return true; });
    try {
      var nativePlugins = nav.plugins;
      if (!nativePlugins || !nativePlugins.length) {
        var plugin = {name: 'PDF Viewer', filename: 'internal-pdf-viewer', description: 'Portable Document Format', length: 0};
        var plugins = {length: 1, 0: plugin, item: function (i) { return i === 0 ? plugin : null; }, namedItem: function (n) { return n === 'PDF Viewer' ? plugin : null; }};
        var mime = {type: 'application/pdf', suffixes: 'pdf', description: 'Portable Document Format', enabledPlugin: plugin};
        var mimes = {length: 1, 0: mime, item: function (i) { return i === 0 ? mime : null; }, namedItem: function (n) { return n === 'application/pdf' ? mime : null; }};
        Object.defineProperty(plugins, 'length', {value: 1});
        Object.defineProperty(mimes, 'length', {value: 1});
        prop(nav, 'plugins', function () { return plugins; });
        prop(nav, 'mimeTypes', function () { return mimes; });
      }
    } catch (_) {}
    try {
      var brands = [
        {brand: 'Chromium', version: major},
        {brand: 'Google Chrome', version: major},
        {brand: 'Not?A_Brand', version: '24'}
      ];
      var fullVersion = major + '.0.0.0';
      var uaData = {
        get brands() { return brands.map(function (b) { return {brand: b.brand, version: b.version}; }); },
        get mobile() { return mobile; },
        get platform() { return 'Android'; },
        getHighEntropyValues: function (hints) {
          var result = {brands: brands.map(function (b) { return {brand: b.brand, version: b.version}; }),
            mobile: mobile, platform: 'Android', platformVersion: android, uaFullVersion: fullVersion,
            fullVersionList: brands.map(function (b) { return {brand: b.brand, version: b.version}; }),
            architecture: '', bitness: '', model: model, wow64: false};
          return Promise.resolve(result);
        }
      };
      prop(nav, 'userAgentData', function () { return uaData; });
      if (navProto) prop(navProto, 'userAgentData', function () { return uaData; });
    } catch (_) {}
  }
  try {
    if (typeof window !== 'undefined') {
      if (!window.chrome) {
        try { window.chrome = {runtime: {}}; } catch (_) {}
      } else if (!window.chrome.runtime) {
        try { window.chrome.runtime = {}; } catch (_) {}
      }
      if (!window.outerWidth) prop(window, 'outerWidth', function () { return window.innerWidth || 0; });
      if (!window.outerHeight) prop(window, 'outerHeight', function () { return window.innerHeight || 0; });
      var markers = Object.keys(window).filter(function (key) {
        return /^(__webdriver|__selenium|__driver|__fxdriver|__playwright|__puppeteer|__nightmare|cdc_|_Selenium|_phantom|callPhantom|domAutomation)/.test(key);
      });
      for (var i = 0; i < markers.length; i++) {
        try { delete window[markers[i]]; } catch (_) {}
      }
      try { prop(window, 'domAutomation', function () { return undefined; }); } catch (_) {}
      try { prop(window, 'domAutomationController', function () { return undefined; }); } catch (_) {}
    }
  } catch (_) {}
})()
""".trimIndent()
    }
}
