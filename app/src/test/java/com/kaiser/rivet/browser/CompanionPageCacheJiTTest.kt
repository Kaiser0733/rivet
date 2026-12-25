package com.kaiser.rivet.browser

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class CompanionPageCacheJiTTest {
    private fun page(url: String = "https://example.test/page"): JSONObject =
        JSONObject().put("url", url).put("title", "Example")
            .put("html", "<html><body><article><p>Hello reader</p></article></body></html>")
            .put("refs", org.json.JSONArray())

    @Test fun repeatedReadsReuseTheSnapshotAndItsExtractedDocument() = runBlocking {
        val cache = CompanionPageCache()
        var fetches = 0
        val dom = page()
        val first = cache.load("token", 1, dom.getString("url"), visibleOnly = true) {
            fetches++
            dom
        }
        val second = cache.load("token", 1, dom.getString("url"), visibleOnly = true) {
            fetches++
            page()
        }
        assertEquals(1, fetches)
        assertSame(first.dom, second.dom)
        assertSame(first.document, second.document)

        val otherVariant = cache.load("token", 1, dom.getString("url"), visibleOnly = false) {
            fetches++
            page()
        }
        assertEquals(1, fetches)
        assertSame(first.dom, otherVariant.dom)
        assertNotSame(first.document, otherVariant.document)

        val changed = cache.load("token", 2, dom.getString("url"), visibleOnly = true) {
            fetches++
            page()
        }
        assertEquals(2, fetches)
        assertNotSame(first.dom, changed.dom)
    }

    @Test fun changedUrlOrTokenCannotReuseThePage() = runBlocking {
        val cache = CompanionPageCache()
        var fetches = 0
        fun fetch() = page().also { fetches++ }
        cache.load("token", 1, "https://example.test/one", true) { fetch() }
        cache.load("token", 1, "https://example.test/two", true) { fetch() }
        cache.load("other", 1, "https://example.test/two", true) { fetch() }
        assertEquals(3, fetches)
        cache.clear()
        cache.load("other", 1, "https://example.test/two", true) { fetch() }
        assertEquals(4, fetches)
    }
}
