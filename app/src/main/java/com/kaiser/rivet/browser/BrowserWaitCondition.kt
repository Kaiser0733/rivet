package com.kaiser.rivet.browser

internal data class BrowserWaitCondition(
    val selector: String?,
    val text: String?,
    val url: String?,
    val gone: Boolean,
    val networkIdle: Boolean,
    val js: String?,
) {
    init {
        if (selector == null && text == null && url == null && !networkIdle && js == null) {
            throw BrowserFailure("invalid_arguments", "Provide a selector, text, url, network_idle, or js condition.")
        }
        url?.let(BrowserUrlPolicy::requireReadable)
    }

    val needsDom: Boolean get() = selector != null || text != null || networkIdle

    fun describe(): String = listOfNotNull(
        selector?.let { "selector:$it" }, text?.let { "text:$it" }, url?.let { "url:$it" },
        "network_idle".takeIf { networkIdle }, "js".takeIf { js != null },
    ).joinToString(" + ") + if (gone) " (gone=true)" else ""
}
