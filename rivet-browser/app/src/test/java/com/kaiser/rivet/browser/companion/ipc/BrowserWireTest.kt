package com.kaiser.rivet.browser.companion.ipc

import com.kaiser.rivet.browser.ipc.BROWSER
import com.kaiser.rivet.browser.ipc.BrowserPeerIdentity
import com.kaiser.rivet.browser.ipc.BrowserPeerIdentity.App
import com.kaiser.rivet.browser.ipc.BrowserPeerIdentity.Pin
import com.kaiser.rivet.browser.ipc.BrowserWire
import com.kaiser.rivet.browser.ipc.RIVET
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class BrowserWireTest {
    private val pin = Pin("a".repeat(64), false)
    private val rivet = App(RIVET, 12001, pin)
    private val companion = App(BROWSER, 12002, pin)
    private val apps = mutableMapOf(RIVET to rivet, BROWSER to companion)
    private val pair = BrowserPeerIdentity(pin, apps::get)

    @Test fun bothDirectionsCheckTheExactPairOnEveryCall() {
        assertTrue(pair.accepts(rivet.uid, companion.uid, BROWSER))
        assertTrue(pair.accepts(companion.uid, rivet.uid, RIVET))
        assertFalse(pair.accepts(rivet.uid, rivet.uid, BROWSER))
        assertFalse(pair.accepts(12003, companion.uid, BROWSER))
        apps[RIVET] = rivet.copy(name = "some.other.application")
        assertFalse(pair.accepts(rivet.uid, companion.uid, BROWSER))
        apps[RIVET] = rivet.copy(uid = 12003)
        assertFalse(pair.accepts(rivet.uid, companion.uid, BROWSER))
        apps.remove(RIVET)
        assertFalse(pair.accepts(rivet.uid, companion.uid, BROWSER))
    }

    @Test fun aDebugPairCannotSupplyReleaseIdentityOrChooseAPin() {
        assertEquals(Pin("5a945192c086e9412e36d3af3f5c270198d581982b0a7b6e9b67cff3bc7fa80b", false),
            BrowserPeerIdentity.deploymentPin())
        apps[RIVET] = rivet.copy(current = pin.copy(debuggable = true))
        assertFalse(pair.accepts(rivet.uid, companion.uid, BROWSER))
        apps[RIVET] = rivet.copy(current = pin.copy(sha256 = "b".repeat(64)))
        assertFalse(pair.accepts(rivet.uid, companion.uid, BROWSER))
        assertFalse(pair.accepts(companion.uid, rivet.uid, RIVET))
        apps[RIVET] = rivet
        apps[BROWSER] = companion.copy(current = pin.copy(sha256 = "b".repeat(64)))
        assertFalse(pair.accepts(rivet.uid, companion.uid, BROWSER))
    }

    @Test fun versionOneHasOnlyStatusAndStableCodes() {
        assertTrue(BrowserWire.compatible(1, 1))
        assertTrue(BrowserWire.compatible(1, BrowserWire.FEATURES))
        assertFalse(BrowserWire.compatible(0, 1))
        assertFalse(BrowserWire.compatible(2, 1))
        assertFalse(BrowserWire.compatible(1, 2))
        assertFalse(BrowserWire.compatible(1, 4))
        assertFalse(BrowserWire.compatible(1, 0))
        assertEquals(listOf(0, 1, 2, 3, 4, 5), BrowserWire.State.entries.map { it.code })
    }

    @Test fun countersCannotSkipRepeatOrCrossBindings() {
        val channel = BrowserWire.Channel()
        assertFalse(channel.accept(channel.id, 0))
        assertFalse(channel.accept(UUID.randomUUID(), 1))
        assertFalse(channel.accept(channel.id, 2))
        assertTrue(channel.accept(channel.id, 1))
        assertFalse(channel.accept(channel.id, 1))
        assertTrue(channel.accept(channel.id, 2))
        assertFalse(BrowserWire.Channel().accept(channel.id, 1))
    }
}
