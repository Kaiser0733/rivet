package com.kaiser.rivet.browser

import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import java.net.InetAddress
import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class WakeBrowserTest {
    private val router = BrowserBackendRouter(BrowserBackend.BUILT_IN, { true }, { BrowserLink.READY }, { true })
    private val requests = mutableListOf<String>()
    private val transport = WakeReader.client().newBuilder().addInterceptor { chain ->
        val request = chain.request()
        check(request.method == "GET" && request.header("Cookie") == null && request.header("Authorization") == null)
        requests.add(request.url.toString())
        val text = "x".repeat(12_100) + "marker"
        val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .message("Fixture").addHeader("Set-Cookie", "session=ignore")
            .body(text.toResponseBody("text/plain".toMediaType()))
        when (request.url.encodedPath) {
            "/redir" -> response.code(302).addHeader("Location", "/log")
            "/private" -> response.code(302).addHeader("Location", "https://localhost/log")
            "/account-redirect" -> error("Authentication path dispatched")
            else -> response.code(200)
        }.build()
    }.build()

    private fun browser() = WakeBrowser(router, ReaderService(transport))
    private suspend fun WakeBrowser.call(name: String, args: String = "{}"): AgentToolResult =
        checkNotNull(prepare(AgentToolCall("id", "browser_$name", args))).execute()

    @Test fun publicReaderCanFetchPageSearchAndCloseWithoutInheritingAnyTab() = runBlocking<Unit> {
        assertSame(CookieJar.NO_COOKIES, transport.cookieJar)
        assertSame(Authenticator.NONE, transport.authenticator)
        assertFalse(transport.retryOnConnectionFailure)
        val wake = browser()
        val opened = wake.call("open", """{"url":"https://example.org/redir"}""")
        assertFalse(opened.content, opened.error)
        assertTrue("marker" in wake.call("find", """{"text":"marker"}""").content)
        assertTrue("marker" in wake.call("read", """{"offset":12100}""").content)
        assertTrue("browser_not_open" in browser().call("read").content)
        assertFalse(wake.call("close").error)
        assertTrue("browser_not_open" in wake.call("read").content)
        assertEquals(listOf("https://example.org/redir", "https://example.org/log"), requests)
    }

    @Test fun theWakeReaderStripsOnlyAnOrdinaryAnchorAndKeepsCredentialsPrivate() = runBlocking<Unit> {
        val wake = browser()
        val opened = wake.call("open", """{"url":"https://example.org/log#results","mode":"reader"}""")
        assertFalse(opened.content, opened.error)
        assertTrue("browser_foreground_required" in
            wake.call("open", """{"url":"https://example.org/log#access_token=secret"}""").content)
        assertEquals(listOf("https://example.org/log"), requests)
    }

    @Test fun disallowedRedirectInvalidatesThePreviousPageAndNeverTouchesAnInteractiveControl() = runBlocking<Unit> {
        val wake = browser()
        assertFalse(wake.call("open", """{"url":"https://example.org/log"}""").error)
        val blocked = wake.call("open", """{"url":"https://example.org/private"}""")
        assertTrue(blocked.content, blocked.error && "browser_foreground_required" in blocked.content)
        assertTrue("browser_not_open" in wake.call("read").content)
        for (name in BrowserTools.NAMES - setOf("browser_open", "browser_read", "browser_close",
                "browser_status", "browser_find")) {
            val result = wake.call(name.removePrefix("browser_"))
            assertTrue(name, result.error && "browser_foreground_required" in result.content)
        }
        assertEquals(listOf("https://example.org/log", "https://example.org/private"), requests)
    }

    @Test fun changingBackendRevokesEvenAnAlreadyPreparedReaderCall() = runBlocking<Unit> {
        val pending = checkNotNull(browser().prepare(AgentToolCall("open", "browser_open",
            """{"url":"https://example.org/log"}""")))
        router.choose(BrowserBackend.COMPANION) { false }
        router.choose(BrowserBackend.BUILT_IN) { false }
        assertTrue("browser_backend_changed" in pending.execute().content)
        assertTrue(requests.isEmpty())
    }

    @Test fun rejectPrivateDestinationsAndSensitiveHopsBeforeAnyNetworkAccess() {
        for (address in listOf("localhost", "127.0.0.1", "10.0.0.1", "example.org:8443",
                "a@b.co", "example.org/login", "example.org/?token=test", "example.org/callback",
                "[::1]", "dev.local", "example.org/#key=test")) {
            assertFalse(address, WakeReader.allowed("https://$address"))
        }
        for (address in listOf("127.0.0.1", "10.0.0.1", "172.19.0.1", "192.168.1.2",
                "100.64.2.3", "169.254.0.3", "0.0.0.0", "::1", "fe80::1", "fc00::1")) {
            assertFalse(address, WakeReader.publicAddress(InetAddress.getByName(address)))
        }
    }
}
