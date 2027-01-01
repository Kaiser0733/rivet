package com.kaiser.rivet

import android.app.Application
import com.kaiser.rivet.chat.DurableMediaPaths
import com.kaiser.rivet.local.LocalRuntime
import com.kaiser.rivet.runtime.ManagedProcesses
import com.kaiser.rivet.runtime.CommandNative
import com.kaiser.rivet.shizuku.AndroidShizukuBackend
import com.kaiser.rivet.shizuku.ShizukuController
import com.kaiser.rivet.ui.phone.PhoneCaptureCoordinator
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class RivetApplication : Application() {
    private val checkedLaunchUpdate = AtomicBoolean(false)
    internal val phoneCapture by lazy { PhoneCaptureCoordinator(this) }
    val managedProcesses by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { ManagedProcesses(this) }
    internal val shizuku: ShizukuController by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ShizukuController(AndroidShizukuBackend(this), CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
    }

    internal fun claimLaunchUpdateCheck(): Boolean = checkedLaunchUpdate.compareAndSet(false, true)

    override fun onCreate() {
        super.onCreate()
        runCatching { CommandNative.reapStaleMonitors() }
        DurableMediaPaths.configure(this)
        // The provider factory needs the same application-owned model slot the
        // Models screen uses. Initialising here also restores download journals
        // before the first screen can ask for them.
        LocalRuntime.initialize(this)
        if (getSharedPreferences("browser_backend", MODE_PRIVATE).getString("choice", null) == "firefox") {
            runCatching { com.kaiser.rivet.browser.FirefoxRelayManager.ensureStarted(this) }
        }
    }
}
