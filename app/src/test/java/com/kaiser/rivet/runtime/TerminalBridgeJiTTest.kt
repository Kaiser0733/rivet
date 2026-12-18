package com.kaiser.rivet.runtime

import android.content.Intent
import android.content.ClipboardManager
import android.content.Context
import com.kaiser.rivet.browser.BrowserBackend
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Socket
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TerminalBridgeJiTTest {
    private val app = RuntimeEnvironment.getApplication()

    private fun request(bridge: TerminalBridge.Endpoint, command: String, text: String? = null): String {
        Socket("127.0.0.1", bridge.port).use { socket ->
            socket.soTimeout = 5_000
            val payload = if (text == null) "-" else Base64.getEncoder()
                .encodeToString(text.toByteArray(Charsets.UTF_8))
            socket.getOutputStream().write(
                "RIVET1\t${bridge.token}\t$command\t$payload\n".toByteArray(Charsets.UTF_8))
            socket.getOutputStream().flush()
            return BufferedReader(InputStreamReader(socket.getInputStream())).readLine().orEmpty()
        }
    }

    @Test fun xdgOpenUsesCompanionViewIntentWhenRivetBrowserIsSelected() {
        val terminal = TerminalBridge(app) { BrowserBackend.COMPANION }
        try {
            val endpoint = terminal.ensureStarted() ?: error("terminal bridge did not start")
            val url = "https://github.com/login/device"
            assertEquals("OK", request(endpoint, "OPEN", url))
            val intent = shadowOf(app).nextStartedActivity
            assertNotNull("xdg-open did not start an Android VIEW intent", intent)
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals(url, intent.dataString)
            assertEquals(TerminalBridge.BROWSER_PACKAGE, intent.`package`)
            assertTrue(intent.categories?.contains(Intent.CATEGORY_BROWSABLE) == true)
            assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        } finally {
            terminal.close()
        }
    }

    @Test fun xdgOpenUsesTheDefaultBrowserWhenBuiltInIsSelected() {
        val terminal = TerminalBridge(app) { BrowserBackend.BUILT_IN }
        try {
            val endpoint = terminal.ensureStarted()!!
            assertEquals("OK", request(endpoint, "OPEN", "https://example.com/login"))
            val intent = shadowOf(app).nextStartedActivity
            assertNotNull("xdg-open did not start an Android VIEW intent", intent)
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals("https://example.com/login", intent.dataString)
            assertNull(intent.`package`)
            assertEquals("https://browser.invalid/", intent.selector?.dataString)
            assertTrue(intent.categories?.contains(Intent.CATEGORY_BROWSABLE) == true)
        } finally {
            terminal.close()
        }
    }

    @Test fun xdgOpenRefusesNonHttpArgumentsInPlainWords() {
        val terminal = TerminalBridge(app) { BrowserBackend.BUILT_IN }
        try {
            val endpoint = terminal.ensureStarted()!!
            for (bad in listOf("file:///sdcard/secret", "not a url", "javascript:alert(1)", "https://user:pw@example.com")) {
                val reply = request(endpoint, "OPEN", bad)
                assertTrue("expected plain refusal for $bad, got $reply", reply.startsWith("ERR\t"))
                assertTrue(reply.substringAfter("\t").isNotBlank())
                assertNull("bad URL reached startActivity: $bad", shadowOf(app).nextStartedActivity)
            }
        } finally {
            terminal.close()
        }
    }

    @Test fun clipboardShimsWriteAndReadTheAndroidClipboardThroughTheSocket() {
        val terminal = TerminalBridge(app) { BrowserBackend.BUILT_IN }
        try {
            val endpoint = terminal.ensureStarted()!!
            val text = "B3A4-A320\nsecond line ✓"
            assertEquals("OK", request(endpoint, "CLIP_SET", text))
            val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            assertEquals(text, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            val reply = request(endpoint, "CLIP_GET")
            assertTrue(reply, reply.startsWith("OK\t"))
            val decoded = String(Base64.getDecoder().decode(reply.substringAfter("\t")), Charsets.UTF_8)
            assertEquals(text, decoded)
        } finally {
            terminal.close()
        }
    }

    @Test fun environmentOnlyAdvertisesTheBridgeWhenShimsArePublished() {
        val endpoint = TerminalBridge.Endpoint(1234, "token-fixture")
        assertEquals(emptyList<String>(), terminalShimEnvironment(false) { endpoint })
        val env = terminalShimEnvironment(true) { endpoint }
        assertTrue("RIVET_TERMINAL_BRIDGE=127.0.0.1:1234" in env)
        assertTrue("RIVET_TERMINAL_BRIDGE_TOKEN=token-fixture" in env)
    }

    @Test fun bridgeRejectsAWrongTokenWithoutTouchingClipboardOrIntents() {
        val terminal = TerminalBridge(app) { BrowserBackend.BUILT_IN }
        try {
            val endpoint = terminal.ensureStarted()!!
            Socket("127.0.0.1", endpoint.port).use { socket ->
                socket.soTimeout = 5_000
                socket.getOutputStream().write("RIVET1\tdeadbeef\tOPEN\taHR0cHM6Ly9leGFtcGxlLmNvbQ==\n".toByteArray())
                val reply = BufferedReader(InputStreamReader(socket.getInputStream())).readLine().orEmpty()
                assertTrue(reply.startsWith("ERR\t"))
            }
            assertNull(shadowOf(app).nextStartedActivity)
        } finally {
            terminal.close()
        }
    }
}
