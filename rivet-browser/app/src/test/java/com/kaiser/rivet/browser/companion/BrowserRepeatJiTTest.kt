package com.kaiser.rivet.browser.companion

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.control.BrowserPage
import com.kaiser.rivet.browser.companion.control.PageClass
import com.kaiser.rivet.browser.companion.engine.InertPort
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BrowserRepeatJiTTest {
    private val port = InertPort()
    private val browser = ManualBrowser(BrowserControl(), port)

    @Test fun repeatedGoWhileTheOriginalRequestIsInFlightIsNotAnotherHandoff() {
        browser.go("one.example")
        browser.go("one.example")
        assertEquals(1, port.requests.size)
    }

    @Test fun anotherDeliberateGoAfterFailureIsAllowed() {
        browser.go("one.example")
        browser.settled(port.load, null, null, emptySet())
        browser.go("one.example")
        assertEquals(2, port.requests.size)
    }

    @Test fun newDraftSurvivesBackgroundingOnAPrivatePage() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val chrome = BrowserChrome(activity, browser)
        activity.setContentView(chrome)
        val input = chrome.address()!!
        input.setText("first.example")
        browser.go(input.text.toString())
        val page = BrowserPage(browser.slot, UUID.randomUUID(), 1, UUID.randomUUID(), PageClass.PRIVATE)
        browser.settled(port.load, page, null, emptySet())
        assertEquals("", input.text.toString())
        input.setText("new search")
        browser.activity(false)
        browser.activity(true)
        assertEquals("new search", input.text.toString())
    }

    private fun View.address(): EditText? {
        if (this is EditText) return this
        if (this is ViewGroup) for (i in 0 until childCount) {
            getChildAt(i).address()?.let { return it }
        }
        return null
    }
}
