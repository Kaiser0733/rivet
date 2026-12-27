package com.kaiser.rivet.shizuku

internal const val SHIZUKU_ROOT_UID = 0
internal const val SHIZUKU_SHELL_UID = 2000
internal const val SHIZUKU_REQUEST_CODE = 7401

internal enum class ShizukuStatus {
    NotInstalled,
    NotRunning,
    NotAuthorized,
    Available,
    Connecting,
    Connected,
    WrongIdentity,
    Unsupported,
}

internal fun shizukuIdentityAllowed(uid: Int?): Boolean =
    uid == SHIZUKU_ROOT_UID || uid == SHIZUKU_SHELL_UID

internal data class ShizukuUiState(
    val status: ShizukuStatus,
    val busy: Boolean = false,
    val message: String? = null,
    val root: Boolean = false,
) {
    val toggleOn: Boolean get() = status == ShizukuStatus.Connected
    val toggleEnabled: Boolean get() = !busy && status != ShizukuStatus.Connecting

    fun identityLabel(): String = if (root) "root_uid_0" else "adb_shell_uid_2000"

    fun summary(): String = when (status) {
        ShizukuStatus.NotInstalled -> "Not installed"
        ShizukuStatus.NotRunning -> "Not running"
        ShizukuStatus.NotAuthorized -> if (busy) "Waiting for Shizuku…" else "Running · not authorised"
        ShizukuStatus.Available -> "Running · ready"
        ShizukuStatus.Connecting -> "Connecting…"
        ShizukuStatus.Connected -> if (root) "Connected · root" else "Connected · ADB shell"
        ShizukuStatus.WrongIdentity -> "Unexpected identity"
        ShizukuStatus.Unsupported -> "Update Shizuku"
    }
}

internal object ShizukuCopy {
    const val NOT_INSTALLED = "Shizuku isn't installed. Install it, then try again."
    const val NOT_RUNNING = "Shizuku isn't running. Start it, then try again."
    const val DENIED = "Shizuku didn't grant access. Turn it on again to retry."
    const val REQUEST_FAILED = "Couldn't ask Shizuku for permission. Try again."
    const val BIND_FAILED = "Couldn't start the Shizuku shell. Try again."
    const val STOPPED = "Shizuku stopped. Start it, then try again."
    const val SHELL_STOPPED = "The Shizuku shell stopped. Turn it on again to reconnect."
    const val WRONG_IDENTITY = "Shizuku isn't running as ADB shell (UID 2000) or root (UID 0). Start it with ADB, wireless debugging, or root."
    const val UNSUPPORTED = "Update Shizuku to use shell mode."
    const val UNAVAILABLE = "Shizuku shell mode isn't available right now."
    const val SHELL_LIMITS = "Uses Shizuku's identity: ADB shell (UID 2000) or root (UID 0). Commands and file changes run outside the project mirror and Undo; approvals still apply."
}

internal interface ShizukuWatch {
    fun onBinderReceived()
    fun onBinderDead()
    fun onPermissionResult(requestCode: Int, granted: Boolean)
}

internal interface ShizukuBackend {
    fun installed(): Boolean
    fun binderAlive(): Boolean
    fun permissionGranted(): Boolean
    fun shellUid(): Int?
    fun unsupportedVersion(): Boolean
    fun requestPermission(requestCode: Int)
    fun watch(listener: ShizukuWatch)
    fun bindShell(events: ShellServiceEvents)
    fun unbindShell(remove: Boolean)
}

internal interface ShellServiceEvents {
    fun onConnected(channel: ShizukuShellChannel)
    fun onDisconnected()
}

internal interface ShizukuShellChannel {
    suspend fun run(
        command: String,
        cwd: String,
        timeoutMs: Int,
        onChunk: (Boolean, ByteArray, Int) -> Unit,
    ): ShizukuShellFinished

    fun cancel()

    suspend fun fileList(path: String): String = throw ShizukuShellException("shizuku_file_failed")
    suspend fun fileStat(path: String): String = throw ShizukuShellException("shizuku_file_failed")
    suspend fun fileRead(path: String, offset: Long, maxBytes: Int): String = throw ShizukuShellException("shizuku_file_failed")
    suspend fun fileWrite(path: String, offset: Long, data: ByteArray, append: Boolean): String = throw ShizukuShellException("shizuku_file_failed")
    suspend fun fileMkdir(path: String, parents: Boolean): String = throw ShizukuShellException("shizuku_file_failed")
    suspend fun fileCopy(source: String, target: String, recursive: Boolean, overwrite: Boolean): String = throw ShizukuShellException("shizuku_file_failed")
    suspend fun fileMove(source: String, target: String, overwrite: Boolean): String = throw ShizukuShellException("shizuku_file_failed")
    suspend fun fileDelete(path: String, recursive: Boolean): String = throw ShizukuShellException("shizuku_file_failed")
}

internal data class ShizukuShellFinished(
    val exitCode: Int,
    val timedOut: Boolean,
    val cancelled: Boolean,
    val startError: String?,
)

internal class ShizukuShellException(
    val code: String,
    val stdout: String = "",
    val stderr: String = "",
) : Exception(code)
