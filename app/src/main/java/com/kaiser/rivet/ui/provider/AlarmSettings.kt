package com.kaiser.rivet.ui.provider

import android.app.ActivityManager
import android.app.AlarmManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.kaiser.rivet.R
import com.kaiser.rivet.ui.RivetOutlinedButton
import com.kaiser.rivet.ui.UtilityLead

@Composable
internal fun AlarmSettingsDetail() {
    val context = LocalContext.current
    val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    var status by remember(context) { mutableStateOf(context.alarmSettingsStatus()) }
    var error by remember { mutableStateOf<String?>(null) }
    DisposableEffect(context, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) status = context.alarmSettingsStatus()
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    fun open(action: String) {
        error = try {
            context.startActivity(Intent(action, Uri.fromParts("package", context.packageName, null)))
            null
        } catch (_: ActivityNotFoundException) {
            "Open Android Settings and look for Rivet under Apps."
        } catch (_: SecurityException) {
            "Open Android Settings and look for Rivet under Apps."
        }
    }
    DetailScroll {
        UtilityLead(R.drawable.ic_ai_alarm, "Alarm timing", status.timing) {
            if (Build.VERSION.SDK_INT >= 31 && status.exact != true) {
                RivetOutlinedButton(onClick = { open(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM) }) {
                    Text("Open Alarms & reminders")
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        UtilityLead(R.drawable.ic_processes, "Background work", status.background) {
            RivetOutlinedButton(onClick = { open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }) {
                Text("Open Rivet app settings")
            }
        }
        error?.let {
            Spacer(Modifier.height(12.dp))
            Text(it)
        }
    }
}

private data class AlarmSettingsStatus(
    val exact: Boolean?,
    val restricted: Boolean?,
    val batteryExempt: Boolean?,
) {
    val timing: String get() = when (exact) {
        true -> "Exact alarms are available. Android can still interrupt background work."
        false -> "Exact alarms aren't allowed. Android may deliver them late."
        null -> "Couldn't read Android's alarm timing setting."
    }

    val background: String get() = when {
        restricted == true -> "Android restricts Rivet in the background. Check its battery and sleeping app settings."
        batteryExempt == false -> "Battery optimization may delay or stop alarm work."
        batteryExempt == true -> "Rivet is exempt from Android battery optimization."
        else -> "Couldn't read Android's background settings."
    }
}

private fun Context.alarmSettingsStatus() = AlarmSettingsStatus(
    exact = if (Build.VERSION.SDK_INT < 31) true else
        getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms(),
    restricted = if (Build.VERSION.SDK_INT < 28) null else
        getSystemService(ActivityManager::class.java)?.isBackgroundRestricted,
    batteryExempt = getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName),
)
