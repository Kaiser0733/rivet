package com.kaiser.rivet.browser.companion.control

import java.util.UUID

internal enum class PageClass { UNKNOWN, AUTH, PRIVATE, SIGNED_IN, PUBLIC }

internal data class BrowserPage(
    val tab: UUID,
    val document: UUID,
    val revision: Long,
    val scope: UUID,
    val privacy: PageClass
)
