package com.kaiser.rivet.browser.companion.control

import java.util.UUID

internal data class BrowserTask(val session: UUID, val run: UUID, val route: UUID)
internal enum class PageClass { UNKNOWN, AUTH, PRIVATE, SIGNED_IN, PUBLIC }

internal data class BrowserPage(
    val tab: UUID,
    val document: UUID,
    val revision: Long,
    val scope: UUID,
    val privacy: PageClass
)

internal class HandBack(val binding: UUID, val task: BrowserTask, val page: BrowserPage)
internal class Revocation(val turnOff: Boolean)

internal class BrowserLease(val request: HandBack) {
    val token: UUID = UUID.randomUUID()
    val row = Row(UUID.randomUUID(), UUID.randomUUID(), request.page.revision)

    // Neither display handle identifies a tab or a task across a hand-back.
    data class Row(val document: UUID, val handle: UUID, val revision: Long)
}

internal class BrowserAttempt(val lease: BrowserLease, val id: UUID)
