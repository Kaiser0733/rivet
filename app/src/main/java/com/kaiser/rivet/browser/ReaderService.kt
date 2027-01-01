package com.kaiser.rivet.browser

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup

data class ReaderPage(
    val document: ReaderDocument,
    val rawHtml: String?,
    val httpStatus: Int,
    val nodeCount: Int,
    val hasCanvas: Boolean,
    val contentType: String? = null,
    val pdf: Boolean = false,
    val pdfBytes: Long? = null,
)

class ReaderService(private val client: OkHttpClient = defaultClient()) {
    suspend fun fetch(url: String): ReaderDocument = fetchPage(url).document

    suspend fun fetchPage(url: String, visibleOnly: Boolean = true, sourceText: Boolean = false): ReaderPage =
        load(url, visibleOnly, sourceText) { it }


    private suspend fun load(url: String, visibleOnly: Boolean, sourceText: Boolean,
                             beforeRequest: suspend (String) -> String): ReaderPage =
        withTimeoutOrNull(20_000L) {
            var target = url
            repeat(MAX_REDIRECTS) {
                val allowed = beforeRequest(target)
                val request = Request.Builder()
                    .url(BrowserUrlPolicy.requireReadable(allowed))
                    .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.1")
                    .header("Accept-Language", BrowserDesktopMode.acceptLanguage())
                    .header("User-Agent", BrowserDesktopMode.READER_USER_AGENT)
                    .header("Sec-Fetch-Dest", "document")
                    .header("Sec-Fetch-Mode", "navigate")
                    .header("Sec-Fetch-Site", "none")
                    .header("Sec-Fetch-User", "?1")
                    .header("Upgrade-Insecure-Requests", "1")
                    .get().build()
                when (val hop = fetch(request, visibleOnly, sourceText)) {
                    is Hop.Page -> return@withTimeoutOrNull hop.page
                    is Hop.Redirect -> target = hop.url
                }
            }
            throw BrowserFailure("browser_redirect", "The page redirected too many times.")
        } ?: throw BrowserFailure("browser_timeout",
            "The reader did not finish loading the page in 20s. Try again or open a smaller page.")

    private sealed interface Hop {
        data class Page(val page: ReaderPage) : Hop
        data class Redirect(val url: String) : Hop
    }

    private suspend fun fetch(request: Request, visibleOnly: Boolean, sourceText: Boolean): Hop =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWith(Result.failure(networkFailure(e)))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use { readResponse(it, visibleOnly, sourceText) }
                    } catch (failure: IOException) {
                        continuation.resumeWith(Result.failure(networkFailure(failure)))
                        return
                    } catch (failure: Exception) {
                        continuation.resumeWith(Result.failure(failure))
                        return
                    }
                    continuation.resumeWith(Result.success(result))
                }
            })
        }

    private fun readResponse(response: Response, visibleOnly: Boolean, sourceText: Boolean): Hop {
        if (response.code in 300..399) {
            val location = response.header("Location")
                ?: throw BrowserFailure("browser_http", "The page redirected without a target.")
            val target = response.request.url.resolve(location)
                ?: throw BrowserFailure("browser_http", "The page redirected to an invalid address.")
            return Hop.Redirect(target.toString())
        }
        val url = response.request.url.toString()
        if (BrowserSearchPolicy.isGoogleSorry(url) || (response.code == 429 &&
                BrowserSearchPolicy.isGoogleHost(response.request.url.host))) {
            throw BrowserSearchPolicy.captchaFailure(url)
        }
        if (!response.isSuccessful) throw BrowserFailure("browser_http",
            "The page returned HTTP ${response.code}. Check the address or open it in visual mode.")
        val body = response.body ?: throw BrowserFailure("browser_empty", "The page returned no content.")
        val source = body.source()
        val type = body.contentType()
        val contentType = type?.toString()?.substringBefore(';')?.trim()
        val declaredPdf = BrowserContent.isPdfType(contentType)
        if (!declaredPdf) {
            val prefix = if (source.request(5)) {
                val peek = source.buffer.clone()
                ByteArray(5) { peek.readByte() }
            } else ByteArray(0)
            if (BrowserContent.startsWithPdf(prefix)) {
                val size = body.contentLength().takeIf { it >= 0 }
                return Hop.Page(pdfPage(url, contentType, size, response.code))
            }
        } else {
            val size = body.contentLength().takeIf { it >= 0 }
            return Hop.Page(pdfPage(url, contentType, size, response.code))
        }
        if (source.request(MAX_READ_BYTES + 1)) throw BrowserFailure("browser_too_large",
            "This page is larger than Rivet's reader limit. Open it in your browser or use a smaller page.")
        val text = source.readString(type?.charset(Charsets.UTF_8) ?: Charsets.UTF_8)
        if (BrowserContent.startsWithPdf(text)) {
            return Hop.Page(pdfPage(url, contentType, text.toByteArray().size.toLong(), response.code))
        }
        if (BrowserSearchPolicy.isCaptcha(url, text)) throw BrowserSearchPolicy.captchaFailure(url)
        val subtype = type?.subtype.orEmpty()
        val textSource = type?.type == "text" && (sourceText || subtype != "html")
        if (textSource || response.request.url.host == "raw.githubusercontent.com" || ("html" !in subtype && "xml" !in subtype)) {
            val doc = ReaderDocument(url, response.request.url.pathSegments.lastOrNull().orEmpty(), text,
                ReaderExtractor.chunk(text, source = true), needsRenderer = false)
            return Hop.Page(ReaderPage(doc, null, response.code, 0, false, contentType))
        }
        val parsed = Jsoup.parse(text, url)
        val nodes = parsed.allElements.size
        val canvas = parsed.selectFirst("canvas") != null
        val doc = ReaderExtractor.extract(parsed, text, url, visibleOnly)
        return Hop.Page(ReaderPage(doc, text, response.code, nodes, canvas, contentType))
    }


    private fun pdfPage(url: String, contentType: String?, bytes: Long?, status: Int): ReaderPage {
        val name = runCatching { java.net.URI(url).path.substringAfterLast('/') }.getOrNull().orEmpty()
            .ifBlank { "document.pdf" }
        val note = BrowserContent.note(url, name, contentType ?: BrowserContent.PDF_MIME, bytes)
        val doc = ReaderDocument(url, name, note, ReaderExtractor.chunk(note, name, source = true), needsRenderer = false)
        return ReaderPage(doc, null, status, 0, false, contentType ?: BrowserContent.PDF_MIME,
            pdf = true, pdfBytes = bytes)
    }

    private fun networkFailure(e: IOException): BrowserFailure =
        if (e is InterruptedIOException) BrowserFailure("browser_timeout",
            "The reader timed out waiting for the page. Check the connection or open a smaller page.")
        else BrowserFailure("browser_network", "Rivet couldn't reach that page. Check the address and connection.")

    companion object {
        const val MAX_READ_BYTES = 2L * 1024 * 1024
        private const val MAX_REDIRECTS = 6

        internal fun defaultClient() = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
