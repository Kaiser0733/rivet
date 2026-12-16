package com.kaiser.rivet.browser.companion.engine

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
class BrowserProfileStoreTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun onlyFourSlotBytesRoundTrip() {
        val store = BrowserProfileStore(directory.root)
        assertNull(store.read())
        assertTrue(store.save(BrowserProfileStore.Layout(2, 1)))
        assertArrayEquals(byteArrayOf(1, 2, 1, 2), directory.root.listFiles()!!.single().readBytes())
        val restored = BrowserProfileStore(directory.root).read()!!
        assertEquals(2, restored.count)
        assertEquals(1, restored.selected)
    }

    @Test fun badVersionsLengthsCountsAndChecksumAreNotRestored() {
        val store = BrowserProfileStore(directory.root)
        val file = directory.newFile("manual-tabs.v1")
        for (bytes in listOf(
            byteArrayOf(1), byteArrayOf(1, 2, 1, 2, 1), byteArrayOf(2, 1, 0, 3),
            byteArrayOf(1, 3, 0, 2), byteArrayOf(1, 1, 1, 1), byteArrayOf(1, 1, 0, 1)
        )) {
            file.writeBytes(bytes)
            assertNull(store.read())
        }
    }
}
