package com.kaiser.rivet.storage

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import kotlinx.coroutines.runBlocking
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

    @Test fun runTotalsCommitOffTheCallingThread() = runBlocking {
        val caller = Thread.currentThread()
        var writer: Thread? = null
        val wrapped = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this

            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val preferences = super.getSharedPreferences(name, mode)
                return object : SharedPreferences by preferences {
                    override fun edit(): SharedPreferences.Editor {
                        val editor = preferences.edit()
                        return object : SharedPreferences.Editor by editor {
                            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply {
                                editor.putString(key, value)
                            }

                            override fun commit(): Boolean {
                                writer = Thread.currentThread()
                                return editor.commit()
                            }
                        }
                    }
                }
            }
        }

        val store = SpendStore(wrapped)
        store.saveRunTotals("run", 0.25, 400)
        assertEquals(0.25 to 400L, store.runTotals("run"))
        assertTrue(writer != null && writer !== caller)
    }

    @Test fun partialRunKeepsItsUnpricedFlagAcrossReopenAndOutOfOrderSaves() = runBlocking {
        val store = SpendStore(context)
        store.saveRunTotals("mixed", 0.50, 100_000, containsUnpriced = true)
        store.saveRunTotals("mixed", 0.25, 50_000)
        val reopened = SpendStore(context)
        assertTrue(reopened.runContainsUnpriced("mixed"))
        assertEquals(0.50 to 100_000L, reopened.runTotals("mixed"))
        reopened.clearRunTotals("mixed")
        assertFalse(reopened.runContainsUnpriced("mixed"))
    }

    @Test fun aZeroPriceSurvivesReopenWithoutTurningAnUnknownChargeIntoFree() = runBlocking {
        val store = SpendStore(context)
        store.saveRunTotals("free", 0.0, 70L, hasPrice = true)
        store.saveRunTotals("unknown", 0.0, 30L, containsUnpriced = true)
        val reopened = SpendStore(context)
        assertTrue(reopened.runHasPrice("free"))
        assertFalse(reopened.runContainsUnpriced("free"))
        assertFalse(reopened.runHasPrice("unknown"))
        assertTrue(reopened.runContainsUnpriced("unknown"))
        reopened.clearRunTotals("free")
        assertFalse(reopened.runHasPrice("free"))
    }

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
