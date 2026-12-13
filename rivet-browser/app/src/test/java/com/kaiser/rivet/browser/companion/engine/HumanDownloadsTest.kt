package com.kaiser.rivet.browser.companion.engine

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import com.kaiser.rivet.browser.companion.BrowserChrome
import com.kaiser.rivet.browser.companion.ManualBrowser
import com.kaiser.rivet.browser.companion.R
import com.kaiser.rivet.browser.companion.control.BrowserControl
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HumanDownloadsTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val port = InertPort()
    private val browser = ManualBrowser(BrowserControl(statusOnly = true), port)
    private val chrome = BrowserChrome(activity, browser)
    private val downloads = HumanDownloads(activity.applicationContext, browser)

    private class Body : ByteArrayInputStream(byteArrayOf(1, 2, 3)) {
        var closed = false
        override fun close() { closed = true }
    }

    private fun View.buttons(): Sequence<Button> = sequence {
        if (this@buttons is Button) yield(this@buttons)
        if (this@buttons is ViewGroup) for (index in 0 until childCount) yieldAll(getChildAt(index).buttons())
    }

    private fun button(id: Int) = chrome.transfers.buttons().single { it.text == activity.getText(id) }

    private fun offer(): Body {
        activity.setContentView(chrome)
        browser.go("public.example")
        downloads.attach(chrome)
        return Body().also { downloads.offer(port.active!!, it) }
    }

    @Test fun explicitTapOpensOnlyANeutralPickerAndStaleOrFileResultsCannotWrite() {
        val body = offer()
        assertNull(shadowOf(activity).nextStartedActivity)
        button(R.string.file_save).performClick()
        val request = shadowOf(activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, request.intent.action)
        assertEquals("download.bin", request.intent.getStringExtra(Intent.EXTRA_TITLE))
        assertNull(request.intent.data)
        downloads.result(request.requestCode + 1, null)
        assertFalse(body.closed)
        downloads.result(request.requestCode, Intent().setData(Uri.parse("file:///not-a-document")))
        assertTrue(body.closed)
        assertEquals(0, chrome.transfers.childCount)
        assertEquals(1, port.requests.size)
    }

    @Test fun cancelledAndSupersededOffersCloseStreamsAndOldButtonsCannotOpenAFile() {
        val first = offer()
        val save = button(R.string.file_save)
        val second = Body()
        downloads.offer(port.active!!, second)
        assertTrue(second.closed)
        assertFalse(first.closed)
        button(R.string.file_cancel).performClick()
        assertTrue(first.closed)
        save.performClick()
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun bytesAreNotCopiedAfterCancellation() {
        val out = ByteArrayOutputStream()
        assertFalse(HumanDownloads.copy(Body(), out) { true })
        assertEquals(0, out.size())
        assertTrue(HumanDownloads.copy(Body(), out) { false })
        assertArrayEquals(byteArrayOf(1, 2, 3), out.toByteArray())
    }
}
