package com.kaiser.rivet.runtime

import android.os.ParcelFileDescriptor
import android.system.OsConstants
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// A fast allocator can add a gigabyte between slower PSS samples.
private const val TREE_POLL_MS = 100L

/**
 * The agent sandbox caps resident memory with the PSS watchdog below. RLIMIT_AS is
 * deliberately not applied: Go binaries reserve hundreds of MiB to GiB of virtual
 * address space before main (gh and its git credential helper both exit with
 * "failed to reserve page summary memory" under the old ~2.4 GiB cap), while their
 * resident pages stay small and remain governed by the PSS cap. Zero means no rlimit.
 */
@Suppress("UNUSED_PARAMETER")
internal fun addressSpaceLimitBytes(memoryCapBytes: Long?): Long = 0L

internal enum class TreeWatchStop { TooManyChildren, MemoryLimit }

/** RLIMIT_AS turns an allocation loop into an ordinary interpreter error on some
 * kernels; treat that as the same governor stop as a watchdog kill. */
internal fun reportsMemoryFailure(stderr: String): Boolean =
    stderr.contains("MemoryError", ignoreCase = true) ||
        stderr.contains("Cannot allocate memory", ignoreCase = true) ||
        stderr.contains("can't allocate memory", ignoreCase = true) ||
        stderr.contains("out of memory", ignoreCase = true)

/** The rule 6/7 watchdog, shared by every command path (agent, terminal panel). */
internal suspend fun watchCommandTree(
    root: Int,
    memoryCapBytes: Long?,
    onSample: (Set<Int>) -> Unit,
    onTooManyChildren: () -> Unit,
    onMemoryLimit: () -> Unit,
    terminate: suspend () -> Unit,
    monitorChildren: Int = 0,
): TreeWatchStop {
    var memorySamples = 0
    while (true) {
        delay(TREE_POLL_MS)
        val tree = try { descendants(root, ProcTree.parents()) }
            catch (_: Exception) { emptySet<Int>() }
        if (tree.isNotEmpty()) onSample(tree)
        if (tree.size > MAX_DESCENDANTS + monitorChildren) {
            onTooManyChildren()
            terminate()
            return TreeWatchStop.TooManyChildren
        }
        if (memoryCapBytes != null) {
            // Rule 7: the leader is part of its tree, so its PSS counts too.
            val pids = tree + root
            val readings = HashMap<Int, Long>()
            for (member in pids) ProcTree.pssKb(member)?.let { readings[member] = it }
            memorySamples = memoryBreachSamples(memorySamples,
                pssBytes(readings, pids), memoryCapBytes)
            if (memoryLimitReached(memorySamples)) {
                onMemoryLimit()
                terminate()
                return TreeWatchStop.MemoryLimit
            }
        }
    }
}

internal object CommandNative {
    init { System.loadLibrary("termux") }
    external fun start(command: String, cwd: String, environment: Array<String>,
                       addressSpaceLimitBytes: Long): IntArray
    external fun startWithState(command: String, cwd: String, environment: Array<String>,
                                addressSpaceLimitBytes: Long): IntArray
    external fun waitFor(pid: Int): Int
    external fun stop(pid: Int, signal: Int)
    external fun reapStaleMonitors()
    external fun closeFd(fd: Int)
}

internal data class CommandOutput(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val stdoutTruncated: Boolean,
    val stderrTruncated: Boolean,
    val timedOut: Boolean,
    val tooManyChildren: Boolean = false,
    val memoryLimit: Boolean = false,
)

internal data class CommandExitOutcome(
    val exitCode: Int,
    val timedOut: Boolean,
)

internal suspend fun awaitExitOrTimeout(
    exited: CompletableDeferred<Int>,
    timeoutMs: Long,
    onTimeout: suspend () -> Int,
): CommandExitOutcome {
    val completed = withTimeoutOrNull(timeoutMs) { exited.await() }
    return when {
        completed != null -> CommandExitOutcome(completed, timedOut = false)
        exited.isCompleted -> CommandExitOutcome(exited.await(), timedOut = false)
        else -> CommandExitOutcome(onTimeout(), timedOut = true)
    }
}

internal open class CommandProcess {
    open suspend fun run(command: String, cwd: String, environment: Array<String>, timeoutMs: Long?,
                    onOutput: ((String, String) -> Unit)? = null,
                    memoryCapBytes: Long? = null,
                    onChunk: ((Boolean, ByteArray, Int) -> Unit)? = null,
                    onStarted: () -> Unit = {}): CommandOutput =
        coroutineScope {
            val addressSpaceLimit = addressSpaceLimitBytes(memoryCapBytes)
            val frame = coroutineContext[ShellFrame]
            val started = if (frame == null) CommandNative.start(command, cwd, environment, addressSpaceLimit)
                else CommandNative.startWithState(command, cwd, environment, addressSpaceLimit)
            val pid = started[0]
            val streams = ArrayList<ParcelFileDescriptor>(started.size - 1)
            try {
                for (i in 1 until started.size) streams += ParcelFileDescriptor.adoptFd(started[i])
            } catch (e: Exception) {
                CommandNative.stop(pid, OsConstants.SIGKILL)
                try { CommandNative.waitFor(pid) } catch (_: Exception) { }
                for (i in streams.size + 1 until started.size) CommandNative.closeFd(started[i])
                streams.forEach { it.close() }
                throw e
            }
            val stdoutFd = streams[0]
            val stderrFd = streams[1]
            val stateReader = frame?.let {
                async(Dispatchers.IO) {
                    try { ParcelFileDescriptor.AutoCloseInputStream(streams[2]).use { input -> input.copyTo(it) } }
                    catch (_: IOException) { /* Incomplete state is never applied. */ }
                }
            }
            val stdout = BoundedCapture()
            val stderr = BoundedCapture()
            val stdoutReader = async(Dispatchers.IO) { collect(stdoutFd, stdout) { bytes, count -> onChunk?.invoke(false, bytes, count) } }
            val stderrReader = async(Dispatchers.IO) { collect(stderrFd, stderr) { bytes, count -> onChunk?.invoke(true, bytes, count) } }
            val readers = listOfNotNull(stdoutReader, stderrReader, stateReader)
            val exited = CompletableDeferred<Int>()
            Thread({
                try { exited.complete(CommandNative.waitFor(pid)) }
                catch (e: Exception) { exited.completeExceptionally(e) }
            }, "RivetCommandWait-$pid").apply { isDaemon = true }.start()
            val outputPublisher = onOutput?.let { publish -> launch(Dispatchers.Default) {
                while (true) {
                    delay(250)
                    try { publish(stdout.text(), stderr.text()) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* Display failures do not interrupt the command. */ }
                }
            } }
            val tooManyChildren = AtomicBoolean(false)
            val memoryLimit = AtomicBoolean(false)
            val treeWatch = launch(Dispatchers.IO) {
                watchCommandTree(
                    root = pid,
                    memoryCapBytes = memoryCapBytes,
                    onSample = {},
                    onTooManyChildren = { tooManyChildren.set(true) },
                    onMemoryLimit = { memoryLimit.set(true) },
                    terminate = { terminate(pid, exited) },
                    monitorChildren = 1,
                )
            }
            try {
                onStarted()
                val outcome = if (timeoutMs == null) CommandExitOutcome(exited.await(), timedOut = false)
                    else awaitExitOrTimeout(exited, timeoutMs) { terminate(pid, exited) }
                val exitCode = outcome.exitCode
                val timedOut = outcome.timedOut
                treeWatch.cancel()
                withTimeoutOrNull(3000) { readers.joinAll() }
                CommandOutput(exitCode, stdout.text(), stderr.text(), stdout.truncated,
                    stderr.truncated, timedOut, tooManyChildren.get(),
                    memoryLimit.get() || (exitCode != 0 && reportsMemoryFailure(stderr.text())))
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    terminate(pid, exited)
                    streams.forEach { it.close() }
                    withTimeoutOrNull(3000) { readers.joinAll() }
                }
                throw e
            } finally {
                treeWatch.cancel()
                outputPublisher?.cancel()
                if (!exited.isCompleted) {
                    CommandNative.stop(pid, OsConstants.SIGKILL)
                    withContext(NonCancellable) { withTimeoutOrNull(3_000) { exited.await() } }
                }
                streams.forEach { it.close() }
                readers.forEach { it.cancel() }
            }
        }

    private suspend fun terminate(pid: Int, exited: CompletableDeferred<Int>): Int {
        if (!exited.isCompleted) CommandNative.stop(pid, OsConstants.SIGTERM)
        val graceful = withTimeoutOrNull(750) { exited.await() }
        if (!exited.isCompleted) CommandNative.stop(pid, OsConstants.SIGKILL)
        return graceful ?: withTimeoutOrNull(3000) { exited.await() } ?: -OsConstants.SIGKILL
    }

    private fun collect(
        descriptor: ParcelFileDescriptor,
        output: BoundedCapture,
        onChunk: (ByteArray, Int) -> Unit,
    ) {
        try {
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                val buffer = ByteArray(4096)
                while (true) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    output.append(buffer, size)
                    onChunk(buffer, size)
                }
            }
        } catch (_: IOException) { /* Closing the descriptor interrupts collection. */ }
    }

}

/** Bounded head and tail retain useful diagnostics without retaining whole logs. */
internal class BoundedCapture(private val half: Int = 4096) {
    private val head = ByteArray(half)
    private val tail = ByteArray(half)
    private var headSize = 0
    private var tailSize = 0
    private var tailNext = 0
    private var total = 0L
    val truncated: Boolean get() = total > half * 2L

    @Synchronized fun append(bytes: ByteArray, size: Int) {
        for (index in 0 until size) {
            val value = bytes[index]
            if (headSize < half) head[headSize++] = value
            else {
                tail[tailNext] = value
                tailNext = (tailNext + 1) % half
                if (tailSize < half) tailSize++
            }
            total++
        }
    }

    @Synchronized fun text(): String {
        val first = head.copyOf(headSize).toString(Charsets.UTF_8)
        if (tailSize == 0) return first
        val start = if (tailSize == half) tailNext else 0
        val last = ByteArray(tailSize) { tail[(start + it) % half] }.toString(Charsets.UTF_8)
        return if (truncated) "$first\n… [output truncated] …\n$last" else first + last
    }
}
