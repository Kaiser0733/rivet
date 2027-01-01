package com.kaiser.rivet.browser

import java.util.Locale

/**
 * Browser user agents. The reader sends a browser UA too: sites such as
 * Wikimedia refuse requests that arrive with a library/no UA.
 */
object BrowserDesktopMode {
    // Android Chrome defaults to the mobile layout and mobile UA. Desktop layout is an explicit opt-in.
    const val DEFAULT_DESKTOP = false
    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Safari/537.36"
    const val READER_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Mobile Safari/537.36"

    fun mobileUserAgent(
        chromeMajor: Int = 131,
        model: String = "Pixel 8",
        androidRelease: String = "14",
    ): String = "Mozilla/5.0 (Linux; Android $androidRelease; $model) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/$chromeMajor.0.0.0 Mobile Safari/537.36"

    fun desktopUserAgent(chromeMajor: Int = 131): String =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/$chromeMajor.0.0.0 Safari/537.36"

    fun acceptLanguage(locale: Locale = Locale.getDefault()): String {
        val tag = locale.toLanguageTag().takeIf { it.isNotBlank() && it != "und" } ?: "en-US"
        val base = tag.substringBefore('-')
        return if (tag != base) "$tag,$base;q=0.9" else tag
    }
}
