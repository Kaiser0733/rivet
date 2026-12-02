package com.kaiser.rivet.ui.phone

import android.app.Notification
import android.app.Service
import android.content.pm.ServiceInfo
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PhoneCaptureNotificationTest {
    @Config(sdk = [33, 35])
    @Test fun staleArmSatisfiesTheForegroundStartBeforeStopping() {
        val service = Robolectric.buildService(PhoneCaptureService::class.java).create().get()
        val intent = PhoneCaptureService.intent(service, PhoneCaptureService.ARM, "stale-request")
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 1))
        val shadow = Shadows.shadowOf(service)
        assertTrue(shadow.lastForegroundNotificationId > 0)
        if (Build.VERSION.SDK_INT >= 34) {
            assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE, service.foregroundServiceType)
        }
        assertTrue(shadow.isForegroundStopped)
        assertTrue(shadow.isStoppedBySelf)
    }

    @Test fun foregroundNoticeOffersCancellationWithoutANewCaptureAction() {
        val service = Robolectric.buildService(PhoneCaptureService::class.java).create().get()
        val build = PhoneCaptureService::class.java.getDeclaredMethod("notification", String::class.java)
        build.isAccessible = true
        val notification = build.invoke(service, "capture-test") as Notification
        assertEquals(listOf("Cancel"), notification.actions.map { it.title.toString() })
        assertNotNull(notification.actions.single().actionIntent)
    }
}
