package com.kaiser.rivet.shizuku

import com.kaiser.rivet.runtime.BoundedCapture
import com.kaiser.rivet.runtime.CommandOutput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal interface ShizukuShellExecutor {
    val blockReason: String?
    suspend fun run(
        command: String,
        cwd: String,
        timeoutMs: Long,
        onChunk: (Boolean, ByteArray, Int) -> Unit,
    ): CommandOutput
}

internal class ShizukuController(
    private val backend: ShizukuBackend,
    private val scope: CoroutineScope,
    private val requestCode: Int = SHIZUKU_REQUEST_CODE,
    private val bindTimeoutMs: Long = BIND_TIMEOUT_MS,
) : ShizukuShellExecutor, ShizukuWatch, ShellServiceEvents {
    private val lock = Any()
    private val commands = Mutex()
    private val fileOperations = Mutex()
    private val mutableState = MutableStateFlow(ShizukuUiState(ShizukuStatus.NotInstalled))
    val state: StateFlow<ShizukuUiState> = mutableState.asStateFlow()

    private var installed = false
    private var binderAlive = false
    private var permitted = false
    private var shellUid: Int? = null
    private var rootIdentity = false
    private var unsupported = false
    private var binding = false
    private var serviceConnected = false
    private var requesting = false
    private var bindingJob: Job? = null
    private var message: String? = null
    @Volatile private var channel: ShizukuShellChannel? = null

    init {
        backend.watch(this)
        refresh()
    }

    override val blockReason: String?
        get() = when (state.value.status) {
            ShizukuStatus.Connected -> null
            ShizukuStatus.WrongIdentity -> "shizuku_wrong_identity"
            ShizukuStatus.Unsupported -> "shizuku_unsupported"
            else -> "shizuku_not_connected"
        }

    /** Re-reads install, binder, permission and identity; lifecycle resume also calls this. */
    fun refresh() = synchronized(lock) {
        installed = backend.installed()
        binderAlive = backend.binderAlive()
        unsupported = binderAlive && backend.unsupportedVersion()
        permitted = binderAlive && !unsupported && backend.permissionGranted()
        shellUid = if (permitted) backend.shellUid() else null
        rootIdentity = shellUid == SHIZUKU_ROOT_UID

        if (!binderAlive || !permitted || unsupported || !shizukuIdentityAllowed(shellUid)) {
            val wasConnected = serviceConnected || binding
            bindingJob?.cancel()
            bindingJob = null
            binding = false
            serviceConnected = false
            channel = null
            requesting = false
            if (wasConnected && binderAlive) runCatching { backend.unbindShell(remove = true) }
        }
        publish()
    }

    fun setEnabled(enabled: Boolean) = synchronized(lock) {
        if (!enabled) {
            turnOff()
            return
        }
        if (binding || requesting) return
        when (mutableState.value.status) {
            ShizukuStatus.NotInstalled -> {
                message = ShizukuCopy.NOT_INSTALLED
                publish()
            }
            ShizukuStatus.NotRunning -> {
                message = ShizukuCopy.NOT_RUNNING
                publish()
            }
            ShizukuStatus.NotAuthorized -> {
                message = null
                requesting = true
                publish()
                try {
                    backend.requestPermission(requestCode)
                } catch (_: Exception) {
                    requesting = false
                    message = ShizukuCopy.REQUEST_FAILED
                    publish()
                }
            }
            ShizukuStatus.Available -> startBind()
            ShizukuStatus.WrongIdentity -> {
                message = ShizukuCopy.WRONG_IDENTITY
                publish()
            }
            ShizukuStatus.Unsupported -> {
                message = ShizukuCopy.UNSUPPORTED
                publish()
            }
            ShizukuStatus.Connecting, ShizukuStatus.Connected -> Unit
        }
    }

    private fun turnOff() {
        bindingJob?.cancel()
        bindingJob = null
        val wasConnected = serviceConnected || binding || channel != null
        binding = false
        serviceConnected = false
        requesting = false
        message = null
        channel = null
        publish()
        if (wasConnected) {
            runCatching { backend.unbindShell(remove = true) }
        }
    }

    private fun startBind() {
        if (binding) return
        binding = true
        message = null
        publish()
        bindingJob = scope.launch {
            delay(bindTimeoutMs)
            synchronized(lock) {
                if (binding) {
                    bindingJob = null
                    binding = false
                    serviceConnected = false
                    channel = null
                    message = ShizukuCopy.BIND_FAILED
                    publish()
                    runCatching { backend.unbindShell(remove = true) }
                }
            }
        }
        try {
            backend.bindShell(this)
        } catch (_: Exception) {
            bindingJob?.cancel()
            bindingJob = null
            binding = false
            serviceConnected = false
            channel = null
            message = ShizukuCopy.BIND_FAILED
            publish()
        }
    }

    override fun onBinderReceived() = synchronized(lock) {
        bindingJob?.cancel()
        bindingJob = null
        binding = false
        serviceConnected = false
        requesting = false
        channel = null
        message = null
        refresh()
    }

    override fun onBinderDead() = synchronized(lock) {
        val wasActive = binding || serviceConnected || requesting || channel != null
        bindingJob?.cancel()
        bindingJob = null
        binderAlive = false
        permitted = false
        shellUid = null
        rootIdentity = false
        unsupported = false
        binding = false
        serviceConnected = false
        requesting = false
        channel = null
        installed = backend.installed()
        message = if (wasActive && installed) ShizukuCopy.STOPPED else null
        publish()
    }

    override fun onPermissionResult(requestCode: Int, granted: Boolean) = synchronized(lock) {
        if (requestCode != this.requestCode || !requesting) return
        requesting = false
        if (!backend.binderAlive()) {
            binderAlive = false
            permitted = false
            shellUid = null
            rootIdentity = false
            message = ShizukuCopy.STOPPED
            publish()
            return
        }
        if (!granted) {
            permitted = false
            message = ShizukuCopy.DENIED
            publish()
            return
        }
        permitted = backend.permissionGranted()
        if (!permitted) {
            message = ShizukuCopy.REQUEST_FAILED
            publish()
            return
        }
        shellUid = backend.shellUid()
        rootIdentity = shellUid == SHIZUKU_ROOT_UID
        if (!shizukuIdentityAllowed(shellUid)) {
            message = ShizukuCopy.WRONG_IDENTITY
            publish()
            return
        }
        startBind()
    }

    override fun onConnected(channel: ShizukuShellChannel) = synchronized(lock) {
        if (serviceConnected) {
            this.channel = channel
            return
        }
        if (!binding) {
            runCatching { backend.unbindShell(remove = true) }
            return
        }
        bindingJob?.cancel()
        bindingJob = null
        binding = false
        serviceConnected = true
        this.channel = channel
        message = null
        publish()
    }

    override fun onDisconnected() = synchronized(lock) {
        if (!binding && !serviceConnected) return
        bindingJob?.cancel()
        bindingJob = null
        binding = false
        serviceConnected = false
        channel = null
        message = if (backend.binderAlive()) ShizukuCopy.SHELL_STOPPED else ShizukuCopy.STOPPED
        publish()
    }

    override suspend fun run(
        command: String,
        cwd: String,
        timeoutMs: Long,
        onChunk: (Boolean, ByteArray, Int) -> Unit,
    ): CommandOutput = commands.withLock {
        blockReason?.let { throw ShizukuShellException(it) }
        val current = channel ?: throw ShizukuShellException("shizuku_not_connected")
        val stdout = BoundedCapture()
        val stderr = BoundedCapture()
        try {
            val finished = withTimeoutOrNull(timeoutMs + COMMAND_GRACE_MS) {
                current.run(
                    command,
                    cwd,
                    timeoutMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                ) { isStderr, bytes, count ->
                    val chunk = bytes.copyOf(count)
                    (if (isStderr) stderr else stdout).append(chunk, count)
                    onChunk(isStderr, chunk, count)
                }
            } ?: run {
                runCatching { current.cancel() }
                throw ShizukuShellException("shizuku_unresponsive", stdout.text(), stderr.text())
            }
            finished.startError?.let {
                throw ShizukuShellException(
                    if (it == "cwd") "shizuku_cwd_unavailable" else "shizuku_start_failed",
                    stdout.text(),
                    stderr.text(),
                )
            }
            return CommandOutput(
                finished.exitCode,
                stdout.text(),
                stderr.text(),
                stdout.truncated,
                stderr.truncated,
                finished.timedOut,
            )
        } catch (e: CancellationException) {
            runCatching { current.cancel() }
            throw e
        } catch (e: ShizukuShellException) {
            throw e
        } catch (_: Exception) {
            throw ShizukuShellException(
                if (backend.binderAlive()) "shizuku_shell_failed" else "shizuku_dead",
                stdout.text(),
                stderr.text(),
            )
        }
    }

    suspend fun fileList(path: String): String = fileCall { it.fileList(path) }

    suspend fun fileStat(path: String): String = fileCall { it.fileStat(path) }

    suspend fun fileRead(path: String, offset: Long, maxBytes: Int): String =
        fileCall { it.fileRead(path, offset, maxBytes) }

    suspend fun fileWrite(path: String, offset: Long, data: ByteArray, append: Boolean): String =
        fileCall { it.fileWrite(path, offset, data, append) }

    suspend fun fileMkdir(path: String, parents: Boolean): String = fileCall { it.fileMkdir(path, parents) }

    suspend fun fileCopy(source: String, target: String, recursive: Boolean, overwrite: Boolean): String =
        fileCall { it.fileCopy(source, target, recursive, overwrite) }

    suspend fun fileMove(source: String, target: String, overwrite: Boolean): String =
        fileCall { it.fileMove(source, target, overwrite) }

    suspend fun fileDelete(path: String, recursive: Boolean): String = fileCall { it.fileDelete(path, recursive) }

    private suspend fun fileCall(block: suspend (ShizukuShellChannel) -> String): String =
        fileOperations.withLock {
            blockReason?.let { throw ShizukuShellException(it) }
            val current = channel ?: throw ShizukuShellException("shizuku_not_connected")
            val result = try {
                withTimeoutOrNull(FILE_TIMEOUT_MS) { block(current) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ShizukuShellException) {
                throw e
            } catch (_: Exception) {
                throw ShizukuShellException(if (backend.binderAlive()) "shizuku_file_failed" else "shizuku_dead")
            }
            result ?: throw ShizukuShellException("shizuku_unresponsive")
        }

    private fun publish() {
        mutableState.value = ShizukuUiState(
            status = status(),
            busy = requesting || binding,
            message = message,
            root = rootIdentity,
        )
    }

    private fun status(): ShizukuStatus = when {
        unsupported -> ShizukuStatus.Unsupported
        !binderAlive -> if (installed) ShizukuStatus.NotRunning else ShizukuStatus.NotInstalled
        !permitted -> ShizukuStatus.NotAuthorized
        !shizukuIdentityAllowed(shellUid) -> ShizukuStatus.WrongIdentity
        binding -> ShizukuStatus.Connecting
        serviceConnected -> ShizukuStatus.Connected
        else -> ShizukuStatus.Available
    }

    private companion object {
        const val BIND_TIMEOUT_MS = 35_000L
        const val COMMAND_GRACE_MS = 5_000L
        const val FILE_TIMEOUT_MS = 120_000L
    }
}
