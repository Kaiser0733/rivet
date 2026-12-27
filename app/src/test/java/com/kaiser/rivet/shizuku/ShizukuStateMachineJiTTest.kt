package com.kaiser.rivet.shizuku

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShizukuStateMachineJiTTest {
    private class FakeBackend : ShizukuBackend {
        var installed = false
        var alive = false
        var granted = false
        var uid: Int? = null
        var unsupported = false
        var permissionRequests = mutableListOf<Int>()
        var binds = 0
        var bindFailure = false
        val unbinds = mutableListOf<Boolean>()
        lateinit var watch: ShizukuWatch
        lateinit var events: ShellServiceEvents

        override fun installed() = installed
        override fun binderAlive() = alive
        override fun permissionGranted() = alive && granted
        override fun shellUid() = uid
        override fun unsupportedVersion() = unsupported
        override fun requestPermission(requestCode: Int) {
            permissionRequests += requestCode
        }

        override fun watch(listener: ShizukuWatch) {
            watch = listener
        }

        override fun bindShell(events: ShellServiceEvents) {
            binds++
            if (bindFailure) throw IllegalStateException("bind failed")
            this.events = events
        }

        override fun unbindShell(remove: Boolean) {
            unbinds += remove
        }

        fun grant(code: Int, granted: Boolean) {
            this.granted = granted
            watch.onPermissionResult(code, granted)
        }
    }

    private class FakeChannel : ShizukuShellChannel {
        var runCalls = 0
        var cancelCalls = 0
        var lastCommand: String? = null
        var lastCwd: String? = null
        var stdoutChunks = listOf<String>()
        var result = ShizukuShellFinished(0, false, false, null)
        var hang: CompletableDeferred<ShizukuShellFinished>? = null
        var throwOnRun: Exception? = null

        override suspend fun run(
            command: String,
            cwd: String,
            timeoutMs: Int,
            onChunk: (Boolean, ByteArray, Int) -> Unit,
        ): ShizukuShellFinished {
            runCalls++
            lastCommand = command
            lastCwd = cwd
            for (text in stdoutChunks) {
                val bytes = text.toByteArray()
                onChunk(false, bytes, bytes.size)
            }
            throwOnRun?.let { throw it }
            hang?.let { return it.await() }
            return result
        }

        override fun cancel() {
            cancelCalls++
        }
    }

    private fun connected(controller: ShizukuController, backend: FakeBackend, channel: FakeChannel) {
        controller.setEnabled(true)
        backend.events.onConnected(channel)
    }

    private fun backend(installed: Boolean = true, alive: Boolean = false,
                        granted: Boolean = false, uid: Int? = null) = FakeBackend().apply {
        this.installed = installed
        this.alive = alive
        this.granted = granted
        this.uid = uid
    }

    @Test
    fun liveStatesFollowInstallBinderPermissionAndIdentity() = runTest {
        val backend = backend(installed = false)
        val controller = ShizukuController(backend, backgroundScope)
        assertEquals(ShizukuStatus.NotInstalled, controller.state.value.status)
        assertFalse(controller.state.value.toggleOn)

        backend.installed = true
        controller.refresh()
        assertEquals(ShizukuStatus.NotRunning, controller.state.value.status)
        assertEquals("Not running", controller.state.value.summary())

        backend.alive = true
        controller.refresh()
        assertEquals(ShizukuStatus.NotAuthorized, controller.state.value.status)
        assertEquals("Running · not authorised", controller.state.value.summary())

        backend.granted = true
        backend.uid = 2000
        controller.refresh()
        assertEquals(ShizukuStatus.Available, controller.state.value.status)
        assertFalse(controller.state.value.toggleOn)

        controller.setEnabled(true)
        assertEquals(ShizukuStatus.Connecting, controller.state.value.status)
        val channel = FakeChannel()
        backend.events.onConnected(channel)
        assertEquals(ShizukuStatus.Connected, controller.state.value.status)
        assertEquals("Connected · ADB shell", controller.state.value.summary())
        assertTrue(controller.state.value.toggleOn)
        assertNull(controller.blockReason)

        controller.setEnabled(false)
        assertEquals(ShizukuStatus.Available, controller.state.value.status)
        assertFalse(controller.state.value.toggleOn)
        assertEquals(listOf(true), backend.unbinds)
    }

    @Test
    fun tappingWhenNotRunningOnlyExplainsWhatToDo() = runTest {
        val backend = backend(installed = true)
        val controller = ShizukuController(backend, backgroundScope)
        controller.setEnabled(true)
        assertEquals(ShizukuStatus.NotRunning, controller.state.value.status)
        assertEquals(ShizukuCopy.NOT_RUNNING, controller.state.value.message)
        assertTrue(backend.permissionRequests.isEmpty())
        assertEquals(0, backend.binds)
        assertFalse(controller.state.value.toggleOn)
    }

    @Test
    fun runningUnAuthorizedAsksShizukuAndDenialStaysOff() = runTest {
        val backend = backend(alive = true)
        val controller = ShizukuController(backend, backgroundScope)
        controller.setEnabled(true)
        assertEquals(listOf(SHIZUKU_REQUEST_CODE), backend.permissionRequests)
        assertEquals(ShizukuStatus.NotAuthorized, controller.state.value.status)
        assertTrue(controller.state.value.busy)

        backend.grant(SHIZUKU_REQUEST_CODE, false)
        assertEquals(ShizukuStatus.NotAuthorized, controller.state.value.status)
        assertEquals(ShizukuCopy.DENIED, controller.state.value.message)
        assertFalse(controller.state.value.busy)
        assertFalse(controller.state.value.toggleOn)
        assertEquals(0, backend.binds)
    }

    @Test
    fun grantedDialogConnectsTheUserService() = runTest {
        val backend = backend(alive = true)
        backend.uid = 2000
        val controller = ShizukuController(backend, backgroundScope)
        controller.setEnabled(true)
        backend.grant(SHIZUKU_REQUEST_CODE, true)
        assertEquals(1, backend.binds)
        assertEquals(ShizukuStatus.Connecting, controller.state.value.status)

        val channel = FakeChannel()
        backend.events.onConnected(channel)
        assertEquals(ShizukuStatus.Connected, controller.state.value.status)
        assertTrue(controller.state.value.toggleOn)
    }

    @Test
    fun binderDeathTurnsTheToggleOffAndRestartRecoversLive() = runTest {
        val backend = backend(alive = true, granted = true, uid = 2000)
        val controller = ShizukuController(backend, backgroundScope)
        connected(controller, backend, FakeChannel())
        assertEquals(ShizukuStatus.Connected, controller.state.value.status)

        backend.alive = false
        backend.watch.onBinderDead()
        assertEquals(ShizukuStatus.NotRunning, controller.state.value.status)
        assertFalse(controller.state.value.toggleOn)
        assertEquals(ShizukuCopy.STOPPED, controller.state.value.message)

        backend.alive = true
        backend.granted = false
        backend.uid = null
        backend.watch.onBinderReceived()
        assertEquals(ShizukuStatus.NotAuthorized, controller.state.value.status)
        assertFalse(controller.state.value.toggleOn)
        assertFalse(controller.state.value.busy)
    }

    @Test
    fun stalledBindTurnsOffWithAPlainMessage() = runTest {
        val backend = backend(alive = true, granted = true, uid = 2000)
        val controller = ShizukuController(backend, backgroundScope)
        controller.setEnabled(true)
        assertEquals(ShizukuStatus.Connecting, controller.state.value.status)

        advanceTimeBy(35_000)
        runCurrent()
        assertEquals(ShizukuStatus.Available, controller.state.value.status)
        assertEquals(ShizukuCopy.BIND_FAILED, controller.state.value.message)
        assertFalse(controller.state.value.toggleOn)
        assertEquals(listOf(true), backend.unbinds)
    }

    @Test
    fun lateServiceConnectAfterTurnOffDoesNotTurnTheToggleBackOn() = runTest {
        val backend = backend(alive = true, granted = true, uid = 2000)
        val controller = ShizukuController(backend, backgroundScope)
        controller.setEnabled(true)
        controller.setEnabled(false)
        val late = FakeChannel()
        backend.events.onConnected(late)
        assertEquals(ShizukuStatus.Available, controller.state.value.status)
        assertFalse(controller.state.value.toggleOn)
        assertEquals(listOf(true, true), backend.unbinds)
    }

    @Test
    fun rootIdentityConnectsAndIsReportedAsRoot() = runTest {
        val backend = backend(alive = true, granted = true, uid = 0)
        val controller = ShizukuController(backend, backgroundScope)
        assertEquals(ShizukuStatus.Available, controller.state.value.status)
        controller.setEnabled(true)
        assertEquals(1, backend.binds)
        val channel = FakeChannel().apply { stdoutChunks = listOf("0\n") }
        backend.events.onConnected(channel)
        assertEquals(ShizukuStatus.Connected, controller.state.value.status)
        assertEquals("Connected · root", controller.state.value.summary())
        assertTrue(controller.state.value.toggleOn)
        assertNull(controller.blockReason)
        assertEquals(0, controller.run("id -u", "/sdcard", 10_000) { _, _, _ -> }.exitCode)
    }

    @Test
    fun unknownIdentityIsRefusedWithAPlainReason() = runTest {
        val backend = backend(alive = true, granted = true, uid = 1000)
        val controller = ShizukuController(backend, backgroundScope)
        assertEquals(ShizukuStatus.WrongIdentity, controller.state.value.status)
        controller.setEnabled(true)
        assertEquals(0, backend.binds)
        assertFalse(controller.state.value.toggleOn)
        assertEquals("shizuku_wrong_identity", controller.blockReason)
        assertTrue(controller.state.value.message.orEmpty(), "ADB shell" in controller.state.value.message.orEmpty())
        assertTrue(controller.state.value.message.orEmpty(), "root" in controller.state.value.message.orEmpty())
    }

    @Test
    fun connectedShellRunsThroughTheServiceAndReturnsOutput() = runTest {
        val backend = backend(alive = true, granted = true, uid = 2000)
        val controller = ShizukuController(backend, backgroundScope)
        val channel = FakeChannel().apply { stdoutChunks = listOf("uid=2000\n") }
        connected(controller, backend, channel)

        val output = controller.run("id -u", "/sdcard", 10_000) { _, _, _ -> }
        assertEquals(0, output.exitCode)
        assertEquals("uid=2000\n", output.stdout)
        assertEquals("id -u", channel.lastCommand)
        assertEquals("/sdcard", channel.lastCwd)
        assertEquals(1, channel.runCalls)
    }

    @Test
    fun shizukuDyingMidCommandFailsOnceWithoutRetry() = runTest {
        val backend = backend(alive = true, granted = true, uid = 2000)
        val controller = ShizukuController(backend, backgroundScope)
        val channel = FakeChannel()
        val gate = CompletableDeferred<ShizukuShellFinished>()
        channel.hang = gate
        connected(controller, backend, channel)

        val running = async {
            runCatching { controller.run("ls /sdcard/Android/data", "/sdcard", 60_000) { _, _, _ -> } }
        }
        while (channel.runCalls == 0) yield()
        backend.alive = false
        backend.watch.onBinderDead()
        gate.completeExceptionally(IllegalStateException("binder died"))

        val failure = running.await().exceptionOrNull()
        assertTrue(failure is ShizukuShellException)
        assertEquals("shizuku_dead", (failure as ShizukuShellException).code)
        assertEquals(1, channel.runCalls)
        assertEquals(ShizukuStatus.NotRunning, controller.state.value.status)
        assertFalse(controller.state.value.toggleOn)
    }

    @Test
    fun unresponsiveShellIsCancelledInsteadOfHanging() = runTest {
        val backend = backend(alive = true, granted = true, uid = 2000)
        val controller = ShizukuController(backend, backgroundScope)
        val channel = FakeChannel().apply { hang = CompletableDeferred() }
        connected(controller, backend, channel)

        var failure: ShizukuShellException? = null
        try {
            controller.run("sleep 60", "/sdcard", 1_000) { _, _, _ -> }
        } catch (e: ShizukuShellException) {
            failure = e
        }
        assertEquals("shizuku_unresponsive", failure?.code)
        assertEquals(1, channel.cancelCalls)
        assertEquals(1, channel.runCalls)
    }

    @Test
    fun shellRunsOnlyWhileConnected() = runTest {
        val backend = backend(alive = true, granted = true, uid = 2000)
        val controller = ShizukuController(backend, backgroundScope)
        var failure: ShizukuShellException? = null
        try {
            controller.run("id -u", "/sdcard", 10_000) { _, _, _ -> }
        } catch (e: ShizukuShellException) {
            failure = e
        }
        assertEquals("shizuku_not_connected", failure?.code)
        assertEquals("shizuku_not_connected", controller.blockReason)
    }
}
