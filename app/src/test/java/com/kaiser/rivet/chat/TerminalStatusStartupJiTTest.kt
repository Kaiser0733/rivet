package com.kaiser.rivet.chat

import android.app.Application
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class TerminalStatusStartupJiTTest {
    @Test fun firstFrameDoesNotMeasureTheToolchainTree() = runBlocking<Unit> {
        val app: Application = RuntimeEnvironment.getApplication()
        val root = File(app.filesDir, "toolchain")
        root.deleteRecursively()
        repeat(20) { directory ->
            val folder = File(root, "site-packages/pkg$directory").apply { mkdirs() }
            repeat(250) { index -> File(folder, "file$index.py").writeText("x".repeat(256)) }
        }
        val file = File(root, "site-packages/big.bin").apply { parentFile?.mkdirs() }
        RandomAccessFile(file, "rw").use { it.setLength(1_100_000_000L) }

        Dispatchers.setMain(UnconfinedTestDispatcher())
        val registry = SessionRunRegistry(app)
        val started = System.nanoTime()
        val viewModel = ChatViewModel(app, registry.sessions,
            ProviderRuntimeSource { ProviderRuntimeResult.Failure("No provider") },
            { _, _ -> error("No provider client in this test") },
            runRegistry = registry)
        val constructionMs = (System.nanoTime() - started) / 1_000_000.0
        try {
            // The tree walk belongs to the IO-backed refresh, not to construction on the main thread.
            assertEquals("Terminal: ready", viewModel.terminalStatusLine.value)
            println("PERF|startup.terminal_status_initial|construction_ms=$constructionMs")
        } finally {
            runBlocking { viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
            runBlocking { registry.scope.coroutineContext[Job]?.cancelAndJoin() }
            Dispatchers.resetMain()
            root.deleteRecursively()
        }
    }
}
