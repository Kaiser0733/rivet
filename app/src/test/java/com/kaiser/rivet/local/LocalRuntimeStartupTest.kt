package com.kaiser.rivet.local

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.storage.ProviderStore
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class LocalRuntimeStartupTest {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    private fun isolatedApp(
        filesDir: File,
        onSharedPrefs: (String, Thread) -> Unit = { _, _ -> },
    ): Application {
        val base = RuntimeEnvironment.getApplication()
        return object : Application() {
            init {
                attachBaseContext(base)
            }

            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = filesDir
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                onSharedPrefs(name, Thread.currentThread())
                return super.getSharedPreferences(name, mode)
            }
        }
    }

    private fun fileStem(id: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(id.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(32)

    private fun entry(
        repo: String,
        file: String = "model.gguf",
        size: Long = 16L,
        blurb: String = "Startup fixture model.",
    ) = LocalModelEntry(
        name = "Fixture $repo",
        repo = repo,
        file = file,
        size = size,
        params = "1B",
        ramFloor = 1024,
        contextMax = 4096,
        categories = listOf(LocalCategory.Coding),
        toolCalling = LocalToolCalling.Verified,
        blurb = blurb,
    )

    private fun writeInstalledJournal(filesDir: File, models: List<InstalledLocalModel>) {
        val root = File(filesDir, "local-models").apply { mkdirs() }
        val encoded = json.encodeToString(ListSerializer(InstalledLocalModel.serializer()), models)
        File(root, "installed.json").writeText("""{"schema":1,"installed":$encoded}""")
    }

    private fun writeDownloadsJournal(filesDir: File, jobs: List<DownloadJob>) {
        val root = File(filesDir, "local-models").apply { mkdirs() }
        val encoded = json.encodeToString(ListSerializer(DownloadJob.serializer()), jobs)
        File(root, "downloads.json").writeText("""{"jobs":$encoded}""")
    }

    private fun writeGguf(filesDir: File, entry: LocalModelEntry) {
        val root = File(filesDir, "local-models").apply { mkdirs() }
        File(root, "${fileStem(entry.id)}.gguf").writeBytes(ByteArray(entry.size.toInt()) { 1 })
    }

    private fun writePart(filesDir: File, entry: LocalModelEntry, bytes: Int) {
        val root = File(filesDir, "local-models").apply { mkdirs() }
        File(root, "${fileStem(entry.id)}.gguf.part").writeBytes(ByteArray(bytes) { 2 })
    }

    // Measures only allocations performed on the calling thread, unaffected by background IO work.
    private fun allocatedOnCurrentThread(block: () -> Unit): Long = runCatching {
        val bean = Class.forName("java.lang.management.ManagementFactory")
            .getMethod("getThreadMXBean").invoke(null)
        val beanType = Class.forName("com.sun.management.ThreadMXBean")
        val method = beanType.getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
        val before = method.invoke(bean, Thread.currentThread().id) as Long
        block()
        (method.invoke(bean, Thread.currentThread().id) as Long) - before
    }.getOrDefault(-1L)

    @Test
    fun constructingLocalManagersDoesNotReadOrParseJournalsOnCallingThread() = runBlocking {
        val warmupDir = Files.createTempDirectory("local-startup-warmup-").toFile()
        val emptyDir = Files.createTempDirectory("local-startup-empty-").toFile()
        val populatedDir = Files.createTempDirectory("local-startup-populated-").toFile()
        try {
            val installedEntries = (1..120).map { index ->
                entry(
                    repo = "startup-installed/m$index",
                    file = "model-$index.gguf",
                    size = 16L,
                    blurb = "x".repeat(12_000),
                )
            }
            val downloadEntries = (1..120).map { index ->
                entry(
                    repo = "startup-download/d$index",
                    file = "dl-$index.gguf",
                    size = 32L,
                    blurb = "y".repeat(12_000),
                )
            }
            installedEntries.forEach { writeGguf(populatedDir, it) }
            downloadEntries.forEach { writePart(populatedDir, it, bytes = 8) }
            writeInstalledJournal(
                populatedDir,
                installedEntries.map { InstalledLocalModel(it, byo = false, checksumVerified = true) },
            )
            writeDownloadsJournal(
                populatedDir,
                downloadEntries.map {
                    DownloadJob(entry = it, status = DownloadStatus.Downloading, downloaded = 8L, total = it.size)
                },
            )

            // Warm up classloading (OkHttp, serialization, DataStore) before measuring allocation delta.
            val warmupApp = isolatedApp(warmupDir)
            ModelDownloadManager(warmupApp, LocalModelManager(warmupApp))

            val emptyApp = isolatedApp(emptyDir)
            val emptyBytes = allocatedOnCurrentThread {
                val manager = LocalModelManager(emptyApp)
                ModelDownloadManager(emptyApp, manager)
            }

            val populatedApp = isolatedApp(populatedDir)
            var populatedManager: LocalModelManager? = null
            var populatedDownloads: ModelDownloadManager? = null
            val populatedBytes = allocatedOnCurrentThread {
                val manager = LocalModelManager(populatedApp)
                val downloads = ModelDownloadManager(populatedApp, manager)
                populatedManager = manager
                populatedDownloads = downloads
            }

            val delta = populatedBytes - emptyBytes
            println(
                "PERF|startup.local_journals_calling_thread_alloc|" +
                    "empty=$emptyBytes|populated=$populatedBytes|delta=$delta",
            )
            assertTrue("ThreadMXBean allocation tracking must be available on JDK 17", emptyBytes >= 0 && populatedBytes >= 0)
            assertTrue(
                "LocalModelManager/ModelDownloadManager allocated $delta extra bytes on the calling thread " +
                    "with ~3 MB of journals on disk; journal I/O and parsing must run off the main thread",
                delta < 1_000_000L,
            )

            // Verify both journals still load completely when awaited by local consumers.
            val manager = populatedManager!!
            val downloads = populatedDownloads!!
            val client = LocalProviderClient(manager.providerConfig(installedEntries.first()), manager, populatedApp)
            assertEquals(installedEntries.size, client.listModels().size)
            val restoredJobs = withTimeout(5_000L) {
                downloads.jobs.first { it.size == downloadEntries.size }
            }
            assertEquals(downloadEntries.size, restoredJobs.size)
        } finally {
            warmupDir.deleteRecursively()
            emptyDir.deleteRecursively()
            populatedDir.deleteRecursively()
        }
    }

    @Test
    fun cloudOnlyManagerConstructionDoesNotTouchLocalModelsDirOrPrefsOnCallingThread() {
        val filesDir = Files.createTempDirectory("local-startup-cloud-only-").toFile()
        val callingThread = Thread.currentThread()
        val prefsOnCallingThread = CopyOnWriteArrayList<String>()
        try {
            val app = isolatedApp(filesDir) { name, thread ->
                if (thread === callingThread) prefsOnCallingThread += name
            }
            val manager = LocalModelManager(app)
            ModelDownloadManager(app, manager)

            assertFalse(
                "Cloud-only startup must not eagerly create local-models/ on disk",
                File(filesDir, "local-models").exists(),
            )
            assertTrue(
                "Cloud-only startup must not open local-models SharedPreferences on the calling thread; " +
                    "opened=$prefsOnCallingThread",
                prefsOnCallingThread.none { it == "local-models" },
            )
        } finally {
            filesDir.deleteRecursively()
        }
    }

    @Test
    fun localProviderClientAwaitsJournalLoadBeforeListingTestingAndStreaming() = runBlocking {
        val filesDir = Files.createTempDirectory("local-startup-client-").toFile()
        val app = isolatedApp(filesDir)
        val modelEntry = entry(repo = "startup-client/qwen")
        writeGguf(filesDir, modelEntry)
        writeInstalledJournal(filesDir, listOf(InstalledLocalModel(modelEntry, byo = false, checksumVerified = true)))

        val manager = LocalModelManager(app)
        try {
            manager.runner = object : LocalModelManager.NativeRunner {
                override fun isAvailable() = true
                override fun load(path: String, contextTokens: Int, threads: Int) = LlamaModel(51L)
                override fun free(model: LlamaModel) {}
                override fun applyTemplate(
                    model: LlamaModel,
                    roles: List<String>,
                    contents: List<String>,
                    addAssistant: Boolean,
                ) = contents.joinToString("\n")

                override fun promptTokens(model: LlamaModel, prompt: String) = 32

                override fun generate(
                    model: LlamaModel,
                    prompt: String,
                    maxTokens: Int,
                    temperature: Float,
                    topP: Float,
                    grammar: String?,
                    onToken: (String) -> Unit,
                ) = "Answer after async load."
            }

            val config = manager.providerConfig(modelEntry)
            val client = LocalProviderClient(config, manager, app)

            val listed = client.listModels()
            assertEquals(listOf(modelEntry.id), listed.map { it.id })

            val connection = client.testConnection()
            assertFalse(
                "testConnection must await installed models and not report an installed model missing: ${connection.message}",
                connection.message.contains("isn't installed", ignoreCase = true),
            )

            val response = client.streamAgent(
                AgentRequest(
                    model = config.model,
                    messages = listOf(AgentMessage.user("Ping")),
                    system = "Be concise.",
                    reasoning = config.reasoning,
                    tools = emptyList(),
                ),
                onDelta = {},
            )
            assertEquals("Answer after async load.", response.text)
        } finally {
            manager.close()
            filesDir.deleteRecursively()
        }
    }

    @Test
    fun installRemoveAndSyncProvidersAwaitJournalLoadWithoutLosingExistingModels() = runBlocking {
        val filesDir = Files.createTempDirectory("local-startup-mutations-").toFile()
        val app = isolatedApp(filesDir)
        val store = ProviderStore(app)
        val entryA = entry(repo = "startup-mutate/model-a", file = "a.gguf")
        val entryB = entry(repo = "startup-mutate/model-b", file = "b.gguf")
        val helperManager = LocalModelManager(app)
        val providerIdA = helperManager.providerId(entryA)
        val providerIdB = helperManager.providerId(entryB)
        try {
            // 1) syncProviders on a freshly constructed manager must preserve already-installed providers.
            writeGguf(filesDir, entryA)
            writeGguf(filesDir, entryB)
            writeInstalledJournal(
                filesDir,
                listOf(
                    InstalledLocalModel(entryA, byo = false, checksumVerified = true),
                    InstalledLocalModel(entryB, byo = false, checksumVerified = true),
                ),
            )
            store.save(helperManager.providerConfig(entryA))
            store.save(helperManager.providerConfig(entryB))

            val syncManager = LocalModelManager(app)
            syncManager.syncProviders()
            val afterSyncIds = store.configSnapshot().map { it.id }.toSet()
            assertTrue("syncProviders must not drop model A before journal load", providerIdA in afterSyncIds)
            assertTrue("syncProviders must not drop model B before journal load", providerIdB in afterSyncIds)

            // 2) install(B) on a freshly constructed manager with A on disk must retain A.
            writeInstalledJournal(filesDir, listOf(InstalledLocalModel(entryA, byo = false, checksumVerified = true)))
            writeGguf(filesDir, entryB)
            val installManager = LocalModelManager(app)
            installManager.install(entryB, byo = false, checksumVerified = true)
            assertEquals(
                setOf(entryA.id, entryB.id),
                installManager.installed.value.map { it.entry.id }.toSet(),
            )
            val reloadAfterInstall = LocalModelManager(app)
            val listedAfterInstall = LocalProviderClient(
                reloadAfterInstall.providerConfig(entryA),
                reloadAfterInstall,
                app,
            ).listModels()
            assertEquals(setOf(entryA.id, entryB.id), listedAfterInstall.map { it.id }.toSet())

            // 3) remove(A) on a freshly constructed manager with A and B on disk must keep B.
            val removeManager = LocalModelManager(app)
            removeManager.remove(entryA)
            assertEquals(listOf(entryB.id), removeManager.installed.value.map { it.entry.id })
            val reloadAfterRemove = LocalModelManager(app)
            val listedAfterRemove = LocalProviderClient(
                reloadAfterRemove.providerConfig(entryB),
                reloadAfterRemove,
                app,
            ).listModels()
            assertEquals(listOf(entryB.id), listedAfterRemove.map { it.id })
        } finally {
            runCatching { store.delete(providerIdA) }
            runCatching { store.delete(providerIdB) }
            filesDir.deleteRecursively()
        }
    }

    @Test
    fun downloadJournalLoadWaitsForInstalledModelsAndRestoresInFlightJobsAsPaused() = runBlocking {
        val filesDir = Files.createTempDirectory("local-startup-downloads-").toFile()
        val app = isolatedApp(filesDir)
        val installedEntry = entry(repo = "startup-dl/already-installed", file = "installed.gguf", size = 16L)
        val inFlightEntry = entry(repo = "startup-dl/in-flight", file = "inflight.gguf", size = 64L)
        val failedEntry = entry(repo = "startup-dl/failed", file = "failed.gguf", size = 64L)
        try {
            writeGguf(filesDir, installedEntry)
            writePart(filesDir, inFlightEntry, bytes = 7)
            writeInstalledJournal(
                filesDir,
                listOf(InstalledLocalModel(installedEntry, byo = false, checksumVerified = true)),
            )
            writeDownloadsJournal(
                filesDir,
                listOf(
                    DownloadJob(
                        entry = installedEntry,
                        status = DownloadStatus.Downloading,
                        downloaded = 16L,
                        total = 16L,
                    ),
                    DownloadJob(
                        entry = inFlightEntry,
                        status = DownloadStatus.Downloading,
                        downloaded = 3L,
                        total = 64L,
                    ),
                    DownloadJob(
                        entry = failedEntry,
                        status = DownloadStatus.Failed,
                        downloaded = 0L,
                        total = 64L,
                        error = "Checksum mismatch.",
                    ),
                ),
            )

            val manager = LocalModelManager(app)
            val downloads = ModelDownloadManager(app, manager)

            val loadedModels = withTimeout(5_000L) {
                manager.installed.first { list -> list.any { it.entry.id == installedEntry.id } }
            }
            assertEquals(listOf(installedEntry.id), loadedModels.map { it.entry.id })

            val loadedJobs = withTimeout(5_000L) {
                downloads.jobs.first { inFlightEntry.id in it && failedEntry.id in it }
            }
            assertFalse(
                "Already-installed model must be filtered out of restored download jobs",
                installedEntry.id in loadedJobs,
            )
            val resumed = loadedJobs.getValue(inFlightEntry.id)
            assertEquals(DownloadStatus.Paused, resumed.status)
            assertEquals(7L, resumed.downloaded)
            assertEquals("Rivet closed while this was downloading. Resume to finish it.", resumed.error)
            assertEquals(DownloadStatus.Failed, loadedJobs.getValue(failedEntry.id).status)
        } finally {
            filesDir.deleteRecursively()
        }
    }
}
