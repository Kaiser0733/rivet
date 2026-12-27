package com.kaiser.rivet.shizuku

import android.annotation.SuppressLint
import androidx.annotation.Keep
import com.kaiser.rivet.runtime.ProcTree
import com.kaiser.rivet.runtime.descendants
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs one shell command as the Linux UID of the Shizuku UserService. The app reaches
 * this class through Shizuku's binder, so the process never inherits Rivet's UID.
 */
@Keep
@SuppressLint("PrivateApi")
class ShizukuShellService @Keep constructor() : IShizukuShellService.Stub() {
    @Volatile private var current: Running? = null

    override fun destroy() {
        current?.cancel()
        System.exit(0)
    }

    override fun cancel() {
        current?.cancel()
    }

    override fun run(
        command: String,
        cwd: String,
        timeoutMs: Int,
        output: IShizukuShellOutput?,
    ): ShizukuShellResult {
        if (output == null) return ShizukuShellResult(-1, false, false, "start")
        val directory = File(cwd.ifBlank { DEFAULT_CWD })
        if (!directory.isDirectory) return ShizukuShellResult(-1, false, false, "cwd")
        val process = try {
            ProcessBuilder("/system/bin/sh", "-c", command)
                .directory(directory)
                .apply { environment()["TMPDIR"] = "/data/local/tmp" }
                .start()
        } catch (_: Exception) {
            return ShizukuShellResult(-1, false, false, "start")
        }
        val running = Running(process)
        current = running
        val stdout = pump(process.inputStream, isStderr = false, output, running)
        val stderr = pump(process.errorStream, isStderr = true, output, running)
        stdout.start()
        stderr.start()

        val finished = try {
            process.waitFor(timeoutMs.coerceAtLeast(1).toLong(), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            running.cancel()
            Thread.currentThread().interrupt()
            false
        }
        if (!finished) {
            if (!running.cancelled.get()) running.timedOut = true
            running.cancel()
        }
        if (!finished) awaitExit(process, 2_000) ?: run {
            process.destroyForcibly()
            awaitExit(process, 1_000)
        }
        stdout.join(2_000)
        stderr.join(2_000)
        val exit = runCatching { process.exitValue() }.getOrDefault(-1)
        if (current === running) current = null
        return ShizukuShellResult(
            exitCode = exit,
            timedOut = running.timedOut,
            cancelled = running.cancelled.get(),
            startError = null,
        )
    }

    private fun pump(
        input: InputStream,
        isStderr: Boolean,
        output: IShizukuShellOutput,
        running: Running,
    ): Thread = Thread({
        val buffer = ByteArray(16 * 1024)
        try {
            while (!running.cancelled.get()) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                try {
                    output.onOutput(isStderr, buffer.copyOf(count))
                } catch (_: Throwable) {
                    running.cancel()
                    break
                }
            }
        } catch (_: Exception) {
            // A killed process closes its pipes; the wait path reports the outcome.
        }
    }, if (isStderr) "RivetShizukuErr" else "RivetShizukuOut").apply { isDaemon = true }

    private class Running(val process: Process) {
        val cancelled = AtomicBoolean(false)
        @Volatile var timedOut = false

        fun cancel() {
            cancelled.set(true)
            killTree(process)
        }
    }

    private companion object {
        const val DEFAULT_CWD = "/sdcard"

        fun awaitExit(process: Process, millis: Long): Int? = try {
            if (process.waitFor(millis, TimeUnit.MILLISECONDS)) process.exitValue() else null
        } catch (_: Exception) {
            null
        }

        fun killTree(process: Process) {
            val pid = pidOf(process)
            if (pid != null) {
                descendants(pid, ProcTree.parents()).forEach(ProcTree::kill)
                ProcTree.kill(pid)
            }
            process.destroy()
            if (awaitExit(process, 500) == null) {
                process.destroyForcibly()
                awaitExit(process, 1_000)
            }
        }

        /** Android's Process hides its pid; this service runs without hidden-API limits. */
        fun pidOf(process: Process): Int? {
            runCatching {
                val method = process.javaClass.getMethod("pid")
                return (method.invoke(process) as Number).toInt()
            }
            var type: Class<*>? = process.javaClass
            while (type != null) {
                try {
                    val field = type.getDeclaredField("pid")
                    field.isAccessible = true
                    return (field.get(process) as Number).toInt()
                } catch (_: NoSuchFieldException) {
                    type = type.superclass
                } catch (_: Exception) {
                    return null
                }
            }
            return null
        }
    }
}
