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
        Dispatchers.setMain(UnconfinedTestDispatcher())
        fun construct(): Pair<ChatViewModel, SessionRunRegistry> {
            val registry = SessionRunRegistry(app)
            val viewModel = ChatViewModel(app, registry.sessions,
                ProviderRuntimeSource { ProviderRuntimeResult.Failure("No provider") },
                { _, _ -> error("No provider client in this test") },
                runRegistry = registry)
            return viewModel to registry
        }
        suspend fun close(viewModel: ChatViewModel, registry: SessionRunRegistry) {
            viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            registry.scope.coroutineContext[Job]?.cancelAndJoin()
        }
        suspend fun constructionMedian(): Double {
            repeat(2) {
                val (viewModel, registry) = construct()
                close(viewModel, registry)
            }
            val samples = LongArray(5)
            repeat(5) { index ->
                val started = System.nanoTime()
                val registry = SessionRunRegistry(app)
                val viewModel = ChatViewModel(app, registry.sessions,
                    ProviderRuntimeSource { ProviderRuntimeResult.Failure("No provider") },
                    { _, _ -> error("No provider client in this test") },
                    runRegistry = registry)
                samples[index] = System.nanoTime() - started
                close(viewModel, registry)
            }
            return samples.sorted()[2] / 1_000_000.0
        }
        try {
            root.deleteRecursively()
            println("PERF|startup.viewmodel_no_toolchain|construction_ms=${constructionMedian()}")
            repeat(20) { directory ->
                val folder = File(root, "site-packages/pkg$directory").apply { mkdirs() }
                repeat(250) { index -> File(folder, "file$index.py").writeText("x".repeat(256)) }
            }
            val big = File(root, "site-packages/big.bin").apply { parentFile?.mkdirs() }
            RandomAccessFile(big, "rw").use { it.setLength(1_100_000_000L) }
            val (firstFrame, firstRegistry) = construct()
            // The tree walk belongs to the IO-backed refresh, not to construction on the main thread.
            assertEquals("Terminal: ready", firstFrame.terminalStatusLine.value)
            close(firstFrame, firstRegistry)
            big.delete()
            println("PERF|startup.terminal_status_initial|construction_ms=${constructionMedian()}")
        } finally {
            Dispatchers.resetMain()
            root.deleteRecursively()
        }
    }
}
