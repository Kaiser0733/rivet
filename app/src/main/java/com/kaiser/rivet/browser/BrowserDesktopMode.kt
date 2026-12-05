package com.kaiser.rivet.browser

/**
 * Browser user agents. The reader sends a browser UA too: sites such as
 * Wikimedia refuse requests that arrive with a library/no UA.
 */
object BrowserDesktopMode {
    const val DEFAULT_DESKTOP = true
    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Safari/537.36"
    const val READER_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Mobile Safari/537.36"
}
