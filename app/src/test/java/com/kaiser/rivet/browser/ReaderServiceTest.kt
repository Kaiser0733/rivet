package com.kaiser.rivet.browser

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ReaderServiceTest {
    private lateinit var server: MockWebServer

    @Before fun start() { server = MockWebServer().apply { start() } }
    @After fun stop() { server.shutdown() }

    @Test fun fetchExtractsReaderTextWithoutARenderer() = runBlocking {
        server.enqueue(MockResponse().setBody(
            "<html><head><title>API</title></head><body><main><h1>API</h1><p>Read this.</p></main></body></html>")
            .setHeader("Content-Type", "text/html; charset=utf-8"))
        val doc = ReaderService().fetch(server.url("/docs").toString())
        assertEquals("API", doc.title)
        assertTrue(doc.text.contains("Read this."))
        assertEquals(1, doc.chunks.size)
    }

    @Test fun anOversizedPageIsRefused() = runBlocking {
        server.enqueue(MockResponse().setBody("x".repeat((ReaderService.MAX_READ_BYTES + 10).toInt()))
            .setHeader("Content-Type", "text/html"))
        val failure = runCatching { ReaderService().fetch(server.url("/huge").toString()) }.exceptionOrNull()
        assertTrue(failure is BrowserFailure)
        assertEquals("browser_too_large", (failure as BrowserFailure).code)
    }

    @Test fun plainTextIsRead() = runBlocking {
        server.enqueue(MockResponse().setBody("plain body").setHeader("Content-Type", "text/plain"))
        val doc = ReaderService().fetch(server.url("/plain").toString())
        assertTrue(doc.text.contains("plain body"))
        assertTrue(!doc.needsRenderer)
    }

    @Test fun pdfContentReturnsAStructuredNoteInsteadOfRawBytes() = runBlocking {
        val bytes = "%PDF-1.7\n1 0 obj\n<<>>\nendobj\n%%EOF\n".toByteArray()
        server.enqueue(MockResponse().setBody(okio.Buffer().write(bytes))
            .setHeader("Content-Type", "application/pdf"))
        val page = ReaderService().fetchPage(server.url("/paper.pdf").toString())
        assertTrue(page.pdf)
        assertEquals("application/pdf", page.contentType)
        assertEquals(bytes.size.toLong(), page.pdfBytes)
        assertTrue(page.document.text.startsWith("PDF document: paper.pdf"))
        assertTrue(page.document.text.contains("pypdf"))
        assertTrue(page.document.text.contains("https://"))
        assertTrue(!page.document.text.contains("%PDF-1.7"))
    }

    @Test fun pdfMagicBytesAreSniffedEvenWhenTheServerSaysOctetStream() = runBlocking {
        server.enqueue(MockResponse().setBody(okio.Buffer().write("%PDF-1.4\nbody\n%%EOF\n".toByteArray()))
            .setHeader("Content-Type", "application/octet-stream"))
        val page = ReaderService().fetchPage(server.url("/download").toString())
        assertTrue(page.pdf)
        assertEquals("application/octet-stream", page.contentType)
        assertTrue(page.document.text.startsWith("PDF document: download"))
        assertTrue(page.document.text.contains("pypdf"))
    }

    @Test fun aCaptchaPageIsReportedAsBrowserCaptchaNotAPageChange() = runBlocking {
        server.enqueue(MockResponse().setBody(
            "<html><body><h1>Our systems have detected unusual traffic from your computer network.</h1></body></html>")
            .setHeader("Content-Type", "text/html"))
        val failure = runCatching { ReaderService().fetchPage(server.url("/search").toString()) }.exceptionOrNull()
        assertTrue(failure is BrowserFailure)
        assertEquals("browser_captcha", (failure as BrowserFailure).code)
        assertTrue((failure as BrowserFailure).message.contains("unusual-traffic captcha"))
    }

    @Test fun fetchCarriesBrowserUserAgent() = runBlocking {
        server.enqueue(MockResponse().setBody("<html><body>UA</body></html>")
            .setHeader("Content-Type", "text/html"))
        ReaderService().fetch(server.url("/ua").toString())
        val agent = requireNotNull(server.takeRequest().getHeader("User-Agent")) {
            "reader request carried no User-Agent"
        }
        assertTrue("reader UA must identify Chrome: $agent", agent.contains("Chrome/"))
        assertTrue("reader UA must identify Android: $agent", agent.contains("Android"))
    }
}
