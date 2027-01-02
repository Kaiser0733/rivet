package com.kaiser.rivet.local

import android.app.Application
import android.os.Debug
import android.net.Uri
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.storage.ProviderStore
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

class LocalFailure(message: String) : Exception(message)
internal class LocalPromptCapacityUnavailable : Exception()

/**
 * Refresh the detected local limit without turning a previous user edit into
 * the new default. The old code wrote the device budget into manual and then
 * regenerated it on every activation, so a real manual value could not survive.
 */
internal fun mergeLocalProviderConfig(base: ProviderConfig, existing: ProviderConfig?): ProviderConfig {
    if (existing == null) return base
    return base.copy(
        name = existing.name.ifBlank { base.name },
        reasoning = existing.reasoning,
        headers = existing.headers,
        manualContextWindowTokens = existing.manualContextWindowTokens,
        manualMaxOutputTokens = existing.manualMaxOutputTokens,
        modelTokenSettings = existing.modelTokenSettings,
        modelLimitLearning = existing.modelLimitLearning,
        localContextCeilingTokens = base.localContextCeilingTokens,
    )
}

@Serializable
data class InstalledLocalModel(
    val entry: LocalModelEntry,
    val byo: Boolean = false,
    val checksumVerified: Boolean = false,
    val installedAt: Long = System.currentTimeMillis(),
    /** Training context declared by the GGUF, independent of the device budget. */
    val trainingContextTokens: Int? = null,
    val trainingContextSource: String? = null,
)

@Serializable
private data class LocalStateDocument(
    val schema: Int = 1,
    val installed: List<InstalledLocalModel> = emptyList(),
)

/** Owns the GGUF files, installed-model metadata, and the one native model slot. */
class LocalModelManager(val app: Application) {
    private val root = File(app.filesDir, "local-models")
    private val stateFile = File(root, "installed.json")
    private val providers by lazy { ProviderStore(app) }
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()
    private val nativeLock = Any()
    private val initialLoad = CompletableDeferred<Unit>()

    private val _installed = MutableStateFlow<List<InstalledLocalModel>>(emptyList())
    val installed: StateFlow<List<InstalledLocalModel>> = _installed.asStateFlow()
    private val _loadedId = MutableStateFlow<String?>(null)
    val loadedId: StateFlow<String?> = _loadedId.asStateFlow()
    // Own-process PSS delta across load; the browser governor reserves this. It is a
    // measurement of OUR process, not a claim about the WebView renderer's PSS.
    private val _modelFootprintBytes = MutableStateFlow(0L)
    val modelFootprintBytes: StateFlow<Long> = _modelFootprintBytes.asStateFlow()
    @Volatile private var active: LoadedLocal? = null
    @Volatile private var generatingOwner: Any? = null
    @Volatile private var requestedContextTokens: Int? = null

    init {
        scope.launch {
            try {
                val loaded = loadInstalled()
                synchronized(stateLock) {
                    if (_installed.value.isEmpty()) {
                        _installed.value = loaded
                    } else {
                        val existingIds = _installed.value.map { it.entry.id }.toSet()
                        _installed.value = loaded.filterNot { it.entry.id in existingIds } + _installed.value
                    }
                }
            } finally {
                initialLoad.complete(Unit)
            }
        }
    }

    internal suspend fun awaitLoaded() {
        initialLoad.await()
    }

    internal interface NativeRunner {
        fun isAvailable(): Boolean = LlamaBridge.isAvailable()
        fun load(path: String, contextTokens: Int, threads: Int): LlamaModel? =
            LlamaBridge.load(path, contextTokens, threads)
        fun free(model: LlamaModel) = LlamaBridge.free(model)
        fun stop(model: LlamaModel) = LlamaBridge.stop(model)
        fun applyTemplate(
            model: LlamaModel,
            roles: List<String>,
            contents: List<String>,
            addAssistant: Boolean,
        ): String = LlamaBridge.applyTemplate(model, roles, contents, addAssistant)
        fun promptTokens(model: LlamaModel, prompt: String): Int =
            LlamaBridge.tokenize(model, prompt, addSpecial = true).size
        fun generate(
            model: LlamaModel,
            prompt: String,
            maxTokens: Int,
            temperature: Float,
            topP: Float,
            grammar: String?,
            onToken: (String) -> Unit,
        ): String = LlamaBridge.generate(model, prompt, maxTokens, temperature, topP, grammar, onToken)
    }

    internal var runner: NativeRunner = object : NativeRunner {}

    private data class LoadedLocal(val entry: LocalModelEntry, val model: LlamaModel, val contextTokens: Int)

    fun entry(id: String?): LocalModelEntry? =
        _installed.value.firstOrNull { it.entry.id == id }?.entry

    fun installedFor(id: String?): InstalledLocalModel? =
        _installed.value.firstOrNull { it.entry.id == id }

    fun fileFor(entry: LocalModelEntry): File = File(root, "${hash(entry.id).take(32)}.gguf")

    fun partFor(entry: LocalModelEntry): File = File(root, "${hash(entry.id).take(32)}.gguf.part")

    fun hash(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") {
            "%02x".format(it)
        }

    fun providerId(entry: LocalModelEntry): String = "local-${hash(entry.id).take(12)}"

    fun effectiveContextTokens(entry: LocalModelEntry): Int =
        LocalLimitPolicy.effectiveContext(entry.contextMax, installedFor(entry.id)?.trainingContextTokens)

    /** Called by the provider client before a turn; a manual lower value is honored. */
    fun requestContext(tokens: Int) {
        requestedContextTokens = tokens.takeIf { it > 0 }
    }

    fun providerConfig(entry: LocalModelEntry): ProviderConfig {
        val effective = effectiveContextTokens(entry)
        return ProviderConfig(
            id = providerId(entry),
            type = ProviderType.Local,
            name = "Local · ${entry.name}",
            baseUrl = ProviderType.Local.defaultBaseUrl,
            model = entry.id,
            // The old code wrote the device budget into manual, which made a
            // phone guess look like a user decision and let syncProviders
            // overwrite real edits. The effective context is detected/local;
            // a real manual value stays in manual and is preserved below.
            modelContextLimit = com.kaiser.rivet.provider.ModelContextLimit(
                model = entry.id,
                baseUrl = ProviderType.Local.defaultBaseUrl,
                inputLimitTokens = effective,
                maxOutputTokens = LocalLimitPolicy.effectiveOutput(effective),
                inputLimitKind = com.kaiser.rivet.provider.LimitKind.TotalWindow,
                fetchedAt = System.currentTimeMillis(),
            ),
            localContextCeilingTokens = effective,
        )
    }

    /** Registers one local provider per installed GGUF; removes providers whose file disappeared. */
    suspend fun syncProviders(selectEntry: LocalModelEntry? = null) {
        awaitLoaded()
        val current = providers.configSnapshot()
        val models = _installed.value
        val wanted = models.map { entry -> mergedProviderConfig(entry.entry, current) }
        for (config in wanted) providers.save(config)
        val wantedIds = wanted.map { it.id }.toSet()
        for (old in current.filter { it.type == ProviderType.Local && it.id !in wantedIds }) {
            providers.delete(old.id)
        }
        if (selectEntry != null) {
            val target = mergedProviderConfig(selectEntry, providers.configSnapshot())
            providers.save(target)
            providers.setActive(target.id)
        }
    }

    private fun mergedProviderConfig(
        entry: LocalModelEntry,
        current: List<ProviderConfig>,
    ): ProviderConfig {
        val base = providerConfig(entry)
        return mergeLocalProviderConfig(base, current.firstOrNull { it.id == base.id })
    }

    suspend fun activate(entry: LocalModelEntry) {
        syncProviders(entry)
    }

    suspend fun install(entry: LocalModelEntry, byo: Boolean, checksumVerified: Boolean) {
        awaitLoaded()
        withContext(Dispatchers.IO) {
            val file = fileFor(entry)
            if (!file.isFile || file.length() != entry.size) {
                throw LocalFailure("The downloaded model file is incomplete.")
            }
            val training = GgufMetadata.read(file)
            val model = InstalledLocalModel(
                entry, byo, checksumVerified,
                trainingContextTokens = training?.tokens,
                trainingContextSource = training?.source,
            )
            synchronized(stateLock) {
                val next = _installed.value.filterNot { it.entry.id == entry.id } + model
                _installed.value = next
                persist(next)
            }
        }
        syncProviders()
    }

    suspend fun remove(entry: LocalModelEntry) {
        awaitLoaded()
        val remainingLoaded = withContext(Dispatchers.IO) {
            val loaded = synchronized(nativeLock) {
                if (active?.entry?.id == entry.id) closeLocked()
                active?.entry?.id
            }
            fileFor(entry).delete()
            partFor(entry).delete()
            synchronized(stateLock) {
                val next = _installed.value.filterNot { it.entry.id == entry.id }
                _installed.value = next
                persist(next)
            }
            loaded
        }
        // Removing model A must not erase the loaded id of a different model B.
        _loadedId.value = remainingLoaded
        syncProviders()
    }

    /** Loads B only after freeing A, all under one lock. */
    @Suppress("UNUSED_PARAMETER")
    fun generate(
        entry: LocalModelEntry,
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        grammar: String?,
        owner: Any? = null,
        expectExactPrompt: Boolean = true,
        onToken: (String) -> Unit,
    ): String = synchronized(nativeLock) {
        val model = ensureLoadedLocked(entry)
        // Always check the templated prompt against the loaded context so neither
        // current nor older native builds silently drop middle tokens.
        val room = checkNotNull(active).contextTokens - maxTokens.coerceAtLeast(64)
        val tokens = runner.promptTokens(model, prompt)
        if (tokens !in 1..room) throw LocalPromptCapacityUnavailable()
        generatingOwner = owner
        try {
            runner.generate(model, prompt, maxTokens, temperature, topP, grammar, onToken)
        } finally {
            if (generatingOwner === owner) {
                generatingOwner = null
            }
        }
    }

    /**
     * Stops the native generation loop only when [owner] is the caller currently holding
     * [nativeLock]. Cancelling a waiting or already-finished caller never stops another
     * agent's active generation.
     */
    fun stopGeneration(owner: Any) {
        if (generatingOwner === owner) {
            active?.let { runner.stop(it.model) }
        }
    }

    fun stopGeneration() {
        // Do not take nativeLock here: the generation thread holds it while
        // nativeGenerate runs. The atomic stop flag is the only safe crossing.
        active?.let { runner.stop(it.model) }
    }

    fun templateForPrompt(entry: LocalModelEntry, roles: List<String>, contents: List<String>): String =
        synchronized(nativeLock) {
            runner.applyTemplate(ensureLoadedLocked(entry), roles, contents, true)
        }

    private fun ensureLoadedLocked(entry: LocalModelEntry): LlamaModel {
        val current = active
        if (current?.entry?.id == entry.id) return current.model
        if (current != null) closeLocked()
        val file = fileFor(entry)
        if (!file.isFile || file.length() != entry.size) {
            throw LocalFailure("This model's file is missing. Download it again from Models.")
        }
        if (!runner.isAvailable()) {
            throw LocalFailure("Local inference isn't available in this build of Rivet.")
        }
        // Models installed before this build have no training context yet.
        // Read it once, outside the provider store, and persist it for the
        // next activation. This is a header read, not a model load.
        if (installedFor(entry.id)?.let { it.trainingContextTokens == null } == true) {
            GgufMetadata.read(file)?.let { header ->
                synchronized(stateLock) {
                    val next = _installed.value.map {
                        if (it.entry.id == entry.id) {
                            it.copy(
                                trainingContextTokens = header.tokens,
                                trainingContextSource = header.source,
                            )
                        } else it
                    }
                    _installed.value = next
                    persist(next)
                }
            }
        }
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
        val before = ownPssBytes()
        val ceiling = effectiveContextTokens(entry)
        val effective = minOf(ceiling, requestedContextTokens ?: ceiling)
        val loaded = runner.load(file.absolutePath, effective, threads)
            ?: throw LocalFailure("Rivet couldn't load this model. The file may be damaged.")
        active = LoadedLocal(entry, loaded, effective.coerceAtLeast(512))
        _loadedId.value = entry.id
        // The delta is noisy and can be negative after GC. Keep the weights size as a
        // floor so the governor never reserves less than the file it just loaded.
        val delta = (ownPssBytes() - before).coerceAtLeast(0L)
        _modelFootprintBytes.value = delta.coerceAtLeast(entry.size)
        return loaded
    }

    private fun closeLocked() {
        active?.let { runner.free(it.model) }
        active = null
        generatingOwner = null
        _loadedId.value = null
        _modelFootprintBytes.value = 0L
    }

    fun close() {
        synchronized(nativeLock) { closeLocked() }
    }

    private fun ownPssBytes(): Long = runCatching {
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        info.totalPss.toLong() * 1024L
    }.getOrDefault(0L)

    private fun loadInstalled(): List<InstalledLocalModel> {
        val parsed = runCatching {
            if (!stateFile.isFile) emptyList()
            else json.decodeFromString(LocalStateDocument.serializer(), stateFile.readText()).installed
        }.getOrDefault(emptyList())
        // A file deleted or truncated outside Rivet must not leave a provider pointing
        // at a model that cannot load.
        return parsed.filter { model ->
            model.entry.size > 0 &&
                fileFor(model.entry).let { file -> file.isFile && file.length() == model.entry.size }
        }
    }

    private fun persist(models: List<InstalledLocalModel>) {
        runCatching {
            root.mkdirs()
            val temp = File(root, "installed.json.tmp")
            temp.writeText(json.encodeToString(LocalStateDocument.serializer(),
                LocalStateDocument(installed = models)))
            if (!temp.renameTo(stateFile)) {
                stateFile.writeText(temp.readText())
                temp.delete()
            }
        }
    }

    suspend fun storageBytes(): Long = withContext(Dispatchers.IO) {
        root.listFiles()?.sumOf { it.length() } ?: 0L
    }

    suspend fun export(entry: LocalModelEntry, uri: Uri) = withContext(Dispatchers.IO) {
        val file = fileFor(entry)
        if (!file.isFile) throw LocalFailure("This model's file is missing.")
        val output = app.contentResolver.openOutputStream(uri)
            ?: throw LocalFailure("Rivet couldn't open the export destination.")
        output.use { target -> file.inputStream().use { source -> source.copyTo(target) } }
    }

    suspend fun activeProvider(): ProviderConfig? {
        val id = providers.activeIdSnapshot() ?: return null
        return providers.configSnapshot().firstOrNull { it.id == id && it.type == ProviderType.Local }
    }
}
