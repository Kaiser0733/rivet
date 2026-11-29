package com.kaiser.rivet.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class SpendStoreTest {
    private val context = org.robolectric.RuntimeEnvironment.getApplication()

    @Test fun optionalPriceAndMonthlyLedgerPersist() {
        val store = SpendStore(context)
        assertNull(store.userPricePerMillionUsd())
        store.saveUserPricePerMillionUsd(0.75)
        val reloaded = SpendStore(context)
        assertEquals(0.75, reloaded.userPricePerMillionUsd()!!, 0.0)
        reloaded.saveUserPricePerMillionUsd(null)
        assertNull(store.userPricePerMillionUsd())
        reloaded.add(0.42, 500)
        val month = SpendStore(context).month()
        assertEquals(0.42, month.first, 0.0001)
        assertEquals(500L, month.second)
        assertTrue(SpendStore.isLocal("http://127.0.0.1:11434"))
        assertTrue(SpendStore.isLocal("http://[::1]:11434"))
        assertTrue(SpendStore.isLocal("local://"))
        assertFalse(SpendStore.isLocal("https://api.openai.com/v1"))
        assertFalse(SpendStore.isLocal("https://localhost.evil.com/v1"))
        assertFalse(SpendStore.isLocal("http://172.200.0.1/v1"))
    }

    @Test fun addAccumulatesSubMicrodollarCostsWithoutPrecisionLoss() {
        val store = SpendStore(context)
        repeat(1_000) {
            store.add(0.0000004, 10L)
        }
        val (cost, tokens) = SpendStore(context).month()
        assertEquals(0.0004, cost, 1e-9)
        assertEquals(10_000L, tokens)
    }
}
