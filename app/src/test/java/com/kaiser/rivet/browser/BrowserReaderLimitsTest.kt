package com.kaiser.rivet.browser

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserReaderLimitsTest {
    @Test fun slowResponseBodyGetsAReaderTimeout() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("slow")
                .setBodyDelay(500, TimeUnit.MILLISECONDS))
            val reader = ReaderService(OkHttpClient.Builder()
                .readTimeout(100, TimeUnit.MILLISECONDS).build())
            val failure = runCatching { reader.fetch(server.url("/slow").toString()) }.exceptionOrNull()
            assertEquals("browser_timeout", (failure as? BrowserFailure)?.code)
            assertTrue(failure!!.message.orEmpty().contains("timed out"))
        }
    }

    @Test fun rawFileKeepsIndentationAndFinalNewline() = runBlocking {
        val code = "    return a < b\n"
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "text/plain").setBody(code))
            val doc = ReaderService().fetch(server.url("/example.txt").toString())
            assertEquals(code, doc.chunks.single().text)
            assertFalse(doc.needsRenderer)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun rawHostDoesNotRunHtmlHeuristicsOnSource() = runBlocking {
        val code = "<div>show me as source</div>\n"
        val reader = fixtureReader(code)
        val doc = reader.fetch("https://raw.githubusercontent.com/example/repo/main/template.html")
        assertEquals(code, doc.text)
        assertFalse(doc.needsRenderer)
    }

    @Test fun extensionlessHeavyResourcesStillFollowTheSelectedDiet() {
        val url = "https://example.org/assets/914"
        val media = BrowserDiet.classifyResource(url, false, secFetchDest = "video")
        val font = BrowserDiet.classifyResource(url, false, secFetchDest = "font")
        val strict = BrowserDiet.rulesFor(BrowserTier.ReaderFirst, false)
        assertTrue(BrowserDiet.shouldBlock(url, media, 0, strict))
        assertTrue(BrowserDiet.shouldBlock(url, font, 0, strict))
        assertFalse(BrowserDiet.shouldBlock(url, media, 0, BrowserDiet.rulesFor(BrowserTier.Normal, true)))
        assertFalse(BrowserDiet.shouldBlock(url, font, 0, strict, isForMainFrame = true))
    }
}

internal fun fixtureReader(body: String, onGet: () -> Unit = {}) = ReaderService(
    OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        onGet()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(200).message("OK").body(body.toResponseBody("text/html".toMediaType())).build()
    }).build()
)
