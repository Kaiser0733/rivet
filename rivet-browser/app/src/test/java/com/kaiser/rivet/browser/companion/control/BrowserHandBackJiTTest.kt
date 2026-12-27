package com.kaiser.rivet.browser.companion.control

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class BrowserHandBackJiTTest {
    private val task = BrowserTask(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
    private val channel = UUID.randomUUID()
    private val page = BrowserPage(UUID.randomUUID(), UUID.randomUUID(), 1, UUID.randomUUID(), PageClass.PUBLIC)

    private fun pausedAt(next: BrowserPage): BrowserControl {
        val control = BrowserControl()
        control.hold(false)
        check(control.attach(channel))
        control.observe(page)
        val ticket = checkNotNull(control.offer(channel, task, page))
        checkNotNull(control.fullSnapshot(ticket, page))
        control.fenced(checkNotNull(control.revoke()))
        control.observe(next)
        return control
    }

    @Test fun anotherPublicTabCannotReuseThePausedGrant() {
        val changed = page.copy(tab = UUID.randomUUID())
        assertNull(pausedAt(changed).offer(channel, task, changed))
    }

    @Test fun anotherScopeNeedsANewGrantRatherThanHandBack() {
        val changed = page.copy(scope = UUID.randomUUID())
        val control = pausedAt(changed)
        assertNull(control.offer(channel, task, changed))
        control.fenced(checkNotNull(control.revoke(stop = true)))
        assertNotNull(control.offer(channel, task, changed))
    }

    @Test fun theSameSiteAndTabCanReturnWithANewDocument() {
        val revised = page.copy(document = UUID.randomUUID(), revision = 2L)
        val control = pausedAt(revised)
        val next = control.offer(channel, task, revised)!!
        assertNotNull(control.fullSnapshot(next, revised))
    }

    @Test fun agentNavigationKeepsTakeControlHandBackForTheNewPage() {
        val control = BrowserControl()
        control.hold(false)
        check(control.attach(channel))
        val home = BrowserPage(UUID.randomUUID(), UUID.randomUUID(), 1, UUID.randomUUID(), PageClass.PUBLIC)
        val lease = checkNotNull(control.startAgent(channel, task, home))
        val arrived = home.copy(document = UUID.randomUUID(), revision = 2, scope = UUID.randomUUID())
        assertNull(control.observe(arrived))
        assertTrue(control.ownsLease(lease))
        control.fenced(checkNotNull(control.revoke()))
        assertTrue(control.humanInputAllowed())
        assertTrue(control.chrome(home.tab).canResume)
        val ticket = checkNotNull(control.offer(channel, task, arrived))
        assertNotNull(control.fullSnapshot(ticket, arrived))
    }

    @Test fun userNavigationAfterTakeControlStillNeedsANewGrant() {
        val control = BrowserControl()
        control.hold(false)
        check(control.attach(channel))
        val home = BrowserPage(UUID.randomUUID(), UUID.randomUUID(), 1, UUID.randomUUID(), PageClass.PUBLIC)
        checkNotNull(control.startAgent(channel, task, home))
        val arrived = home.copy(document = UUID.randomUUID(), revision = 2, scope = UUID.randomUUID())
        assertNull(control.observe(arrived))
        control.fenced(checkNotNull(control.revoke()))
        control.observe(arrived.copy(scope = UUID.randomUUID()))
        assertFalse(control.chrome(home.tab).canResume)
        assertNull(control.offer(channel, task, arrived.copy(scope = UUID.randomUUID())))
    }
}
