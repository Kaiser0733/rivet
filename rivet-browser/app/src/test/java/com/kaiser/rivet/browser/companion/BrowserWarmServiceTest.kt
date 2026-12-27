package com.kaiser.rivet.browser.companion

import android.app.Notification
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BrowserWarmServiceTest {
    @Test fun warmServiceKeepsAQuietOngoingNotification() {
        val controller = Robolectric.buildService(BrowserWarmService::class.java).create()
        val service = controller.get()
        service.onStartCommand(Intent(service, BrowserWarmService::class.java), 0, 1)
        val shadow = shadowOf(service)
        val notification: Notification? = shadow.lastForegroundNotification
        assertNotNull("warm service must call startForeground", notification)
        assertEquals(Notification.FLAG_ONGOING_EVENT, notification!!.flags and Notification.FLAG_ONGOING_EVENT)
        assertNotNull(notification.contentIntent)
        controller.destroy()
    }
}
