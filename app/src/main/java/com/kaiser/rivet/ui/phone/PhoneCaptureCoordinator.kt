package com.kaiser.rivet.ui.phone

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import com.kaiser.rivet.runtime.PhoneCaptureEvent
import com.kaiser.rivet.runtime.PhoneCaptureResult
import com.kaiser.rivet.runtime.PhoneCaptureState
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class PhoneCaptureCoordinator(context: Context) {
    private val app = context.applicationContext
    var consentLauncher: ((Intent) -> Boolean)? = null
    var rivetVisible = false
    var rivetResumed = false

    private var active: Capture? = null
    private var awaitingActivityResult = false

    suspend fun capture(onStatus: (String) -> Unit): PhoneCaptureResult = withContext(Dispatchers.Main.immediate) {
        val launcher = consentLauncher ?: return@withContext error("phone_shot_unavailable")
        if (active != null || awaitingActivityResult) return@withContext error("phone_shot_busy")
        val projection = app.getSystemService(MediaProjectionManager::class.java)
            ?: return@withContext error("phone_shot_unavailable")
        if (phoneShotNeedsForeground(rivetVisible)) {
            return@withContext error(PHONE_SHOT_NEEDS_FOREGROUND)
        }
        val request = Capture(UUID.randomUUID().toString(), onStatus)
        request.advance(PhoneCaptureEvent.Request)
        active = request
        try {
            val intent = if (Build.VERSION.SDK_INT >= 34) {
                projection.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else projection.createScreenCaptureIntent()
            awaitingActivityResult = true
            if (!launcher(intent)) {
                val failure = awaitForegroundLaunch(intent, launcher, request)
                if (failure != null) {
                    awaitingActivityResult = false
                    return@withContext error(failure)
                }
            }
            withTimeoutOrNull(180_000) { request.result.await() }
                ?: error("phone_shot_timeout", request.stage)
        } finally {
            if (active === request) active = null
            if (request.startedService) app.stopService(Intent(app, PhoneCaptureService::class.java))
        }
    }

    /**
     * A chained tool can call phone_shot while a Custom Tab owns the screen, so the
     * activity is paused and the consent launcher refuses. Wait for the resume instead
     * of failing instantly; only a bounded expiry reports needs_foreground. Rivet is
     * never brought to the front by the tool.
     */
    private suspend fun awaitForegroundLaunch(
        intent: Intent,
        launcher: (Intent) -> Boolean,
        request: Capture,
    ): String? {
        var accepted = false
        var refusedWhileResumed = false
        request.onStatus(PHONE_SHOT_WAITING_FOREGROUND)
        val completed = withTimeoutOrNull(PHONE_SHOT_FOREGROUND_WAIT_MS) {
            while (true) {
                if (rivetResumed) {
                    if (launcher(intent)) {
                        accepted = true
                        return@withTimeoutOrNull true
                    }
                    refusedWhileResumed = true
                    return@withTimeoutOrNull false
                }
                delay(200)
            }
        }
        return phoneShotFailureCode(accepted, refusedWhileResumed, completed == null)
    }

    fun consent(resultCode: Int, data: Intent?) {
        awaitingActivityResult = false
        val request = active ?: return
        if (resultCode != Activity.RESULT_OK || data == null) {
            if (request.advance(PhoneCaptureEvent.Deny)) request.result.complete(error("phone_shot_denied", "consent"))
            return
        }
        if (!request.advance(PhoneCaptureEvent.Consent) || !request.state.canStartService) return
        val service = PhoneCaptureService.intent(app, PhoneCaptureService.ARM, request.id)
            .putExtra(PhoneCaptureService.CONSENT, data)
        try {
            request.startedService = app.startForegroundService(service) != null
            if (!request.startedService) finish(request.id, error("phone_shot_unavailable", "service_start"))
        } catch (_: Exception) {
            finish(request.id, error("phone_shot_unavailable", "service_start"))
        }
    }

    fun canArm(id: String): Boolean = active?.let { it.id == id && it.state.canStartService } == true

    fun markStage(id: String, stage: String) {
        val request = active?.takeIf { it.id == id } ?: return
        request.stage = stage
        android.util.Log.d("RivetCapture", "stage=$stage")
    }

    fun beginFrame(id: String): Boolean = active?.takeIf { it.id == id }
        ?.advance(PhoneCaptureEvent.Capture) == true

    fun finish(id: String, result: PhoneCaptureResult) {
        val request = active?.takeIf { it.id == id } ?: return
        val event = if (result.error == null) PhoneCaptureEvent.Finish else PhoneCaptureEvent.Cancel
        if (request.advance(event)) {
            android.util.Log.d("RivetCapture", "stage=${request.stage} outcome=${result.error ?: "finished"}")
            request.result.complete(if (result.error == null) result else result.copy(stage = result.stage ?: request.stage))
        }
    }

    private fun error(code: String, stage: String = "foreground") = PhoneCaptureResult(error = code, stage = stage)

    private class Capture(val id: String, val onStatus: (String) -> Unit) {
        val result = CompletableDeferred<PhoneCaptureResult>()
        var state = PhoneCaptureState.Idle
            private set
        var startedService = false
        var stage = "consent"

        fun advance(event: PhoneCaptureEvent): Boolean {
            state = state.transition(event) ?: return false
            return true
        }
    }
}
