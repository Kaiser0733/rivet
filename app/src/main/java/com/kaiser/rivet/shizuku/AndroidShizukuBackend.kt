package com.kaiser.rivet.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import rikka.sui.Sui

internal class AndroidShizukuBackend(private val app: Context) : ShizukuBackend {
    private var watchListener: ShizukuWatch? = null
    private var events: ShellServiceEvents? = null
    @Volatile private var connection: ServiceConnection? = null

    private val receivedListener = Shizuku.OnBinderReceivedListener {
        watchListener?.onBinderReceived()
    }
    private val deadListener = Shizuku.OnBinderDeadListener {
        watchListener?.onBinderDead()
    }
    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, result ->
        watchListener?.onPermissionResult(requestCode, result == PackageManager.PERMISSION_GRANTED)
    }

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(app.packageName, ShizukuShellService::class.java.name))
            .daemon(false)
            .tag(TAG)
            .version(versionCode() * 10 + SERVICE_PROTOCOL)
            .processNameSuffix("shizuku")
            .debuggable((app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
    }

    override fun installed(): Boolean =
        packageInstalled() || runCatching { Sui.isSui() }.getOrDefault(false)

    private fun packageInstalled(): Boolean = runCatching {
        app.packageManager.getApplicationInfo(SHIZUKU_PACKAGE, 0)
    }.isSuccess

    override fun binderAlive(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    override fun permissionGranted(): Boolean = binderAlive() && runCatching {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    override fun shellUid(): Int? = runCatching { Shizuku.getUid() }.getOrNull()

    override fun unsupportedVersion(): Boolean = runCatching {
        Shizuku.isPreV11() || Shizuku.getVersion() in 1 until 11
    }.getOrDefault(false)

    override fun requestPermission(requestCode: Int) {
        Shizuku.requestPermission(requestCode)
    }

    override fun watch(listener: ShizukuWatch) {
        watchListener = listener
        Shizuku.addBinderReceivedListenerSticky(receivedListener)
        Shizuku.addBinderDeadListener(deadListener)
        Shizuku.addRequestPermissionResultListener(permissionListener)
    }

    @Synchronized
    override fun bindShell(events: ShellServiceEvents) {
        this.events = events
        connection?.let { previous ->
            connection = null
            // Clear Shizuku's cached connection for this tag so a restarted server can
            // deliver a fresh UserService binder instead of reusing the dead wrapper.
            runCatching { Shizuku.unbindUserService(userServiceArgs, previous, false) }
        }
        val current = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (connection !== this) return
                if (binder == null) {
                    events.onDisconnected()
                    return
                }
                events.onConnected(BinderShellChannel(IShizukuShellService.Stub.asInterface(binder)))
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (connection === this) events.onDisconnected()
            }
        }
        connection = current
        Shizuku.bindUserService(userServiceArgs, current)
    }

    @Synchronized
    override fun unbindShell(remove: Boolean) {
        val current = connection ?: return
        connection = null
        runCatching { Shizuku.unbindUserService(userServiceArgs, current, remove) }
    }

    private fun versionCode(): Int = runCatching {
        val info: PackageInfo = app.packageManager.getPackageInfo(app.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt()
        else @Suppress("DEPRECATION") info.versionCode
    }.getOrDefault(1)

    private class BinderShellChannel(
        private val remote: IShizukuShellService,
    ) : ShizukuShellChannel {
        override suspend fun run(
            command: String,
            cwd: String,
            timeoutMs: Int,
            onChunk: (Boolean, ByteArray, Int) -> Unit,
        ): ShizukuShellFinished = withContext(Dispatchers.IO) {
            val output = object : IShizukuShellOutput.Stub() {
                override fun onOutput(stderr: Boolean, chunk: ByteArray?) {
                    if (chunk != null) onChunk(stderr, chunk, chunk.size)
                }
            }
            val result = remote.run(command, cwd, timeoutMs, output)
            ShizukuShellFinished(result.exitCode, result.timedOut, result.cancelled, result.startError)
        }

        override fun cancel() {
            runCatching { remote.cancel() }
        }

        override suspend fun fileList(path: String): String =
            withContext(Dispatchers.IO) { orError(remote.fileList(path)) }

        override suspend fun fileStat(path: String): String =
            withContext(Dispatchers.IO) { orError(remote.fileStat(path)) }

        override suspend fun fileRead(path: String, offset: Long, maxBytes: Int): String =
            withContext(Dispatchers.IO) { orError(remote.fileRead(path, offset, maxBytes)) }

        override suspend fun fileWrite(path: String, offset: Long, data: ByteArray, append: Boolean): String =
            withContext(Dispatchers.IO) { orError(remote.fileWrite(path, offset, data, append)) }

        override suspend fun fileMkdir(path: String, parents: Boolean): String =
            withContext(Dispatchers.IO) { orError(remote.fileMkdir(path, parents)) }

        override suspend fun fileCopy(source: String, target: String, recursive: Boolean, overwrite: Boolean): String =
            withContext(Dispatchers.IO) { orError(remote.fileCopy(source, target, recursive, overwrite)) }

        override suspend fun fileMove(source: String, target: String, overwrite: Boolean): String =
            withContext(Dispatchers.IO) { orError(remote.fileMove(source, target, overwrite)) }

        override suspend fun fileDelete(path: String, recursive: Boolean): String =
            withContext(Dispatchers.IO) { orError(remote.fileDelete(path, recursive)) }

        private fun orError(result: String?): String = result
            ?: """{"ok":false,"error":"io_error","detail":"No reply from the Shizuku service."}"""
    }

    private companion object {
        const val TAG = "rivet-shell"
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        const val SERVICE_PROTOCOL = 1
    }
}
