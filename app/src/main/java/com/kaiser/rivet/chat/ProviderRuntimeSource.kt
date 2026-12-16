package com.kaiser.rivet.chat

import android.app.Application
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.provider.ChatGptTokenResult
import com.kaiser.rivet.provider.hasPlanScope
import com.kaiser.rivet.provider.nativePlan
import com.kaiser.rivet.provider.decodeChatGptBundleRecord
import java.security.MessageDigest
import com.kaiser.rivet.provider.OpenAiCompatibleClient
import com.kaiser.rivet.provider.GeminiClient
import com.kaiser.rivet.provider.InputCapability
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.VisionCapability
import com.kaiser.rivet.provider.withChatModel
import com.kaiser.rivet.provider.withModelId
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.provider.resolveChatGptToken
import com.kaiser.rivet.runtime.CheckpointFailure
import com.kaiser.rivet.runtime.MirrorFailure
import com.kaiser.rivet.storage.ProviderStore
import com.kaiser.rivet.storage.SecretStore
import com.kaiser.rivet.subagent.RecipientSeal
import com.kaiser.rivet.workspace.ExternalDeleteFailure

internal fun undoFailureMessage(error: Throwable?): String = when {
    error is CheckpointFailure && error.code == "undo_desync" ->
        "Rivet restored its copy but could not write it back to the project, so the two may differ. Check the files before continuing."
    error is CheckpointFailure && error.code == "undo_conflict" ||
        error is MirrorFailure && error.code == "conflict" ->
        "The project changed after Rivet's edits, so Undo stopped before overwriting newer work."
    error is MirrorFailure && error.code in setOf("sync_required", "mirror_dirty", "previous_dirty") ->
        "Rivet found unfinished project changes and stopped Undo to avoid overwriting them."
    error is MirrorFailure && error.code in setOf("workspace_changed", "workspace_unavailable") ->
        "This project is no longer selected. Choose it again before undoing."
    else -> "Rivet couldn't finish Undo. Check the project before trying again."
}

internal fun externalUndoFailureMessage(error: Throwable?): String = when {
    error is ExternalDeleteFailure && error.code == "undo_conflict" ->
        "That file or folder changed after Rivet deleted it, so Undo stopped before overwriting newer work."
    error is ExternalDeleteFailure && error.code in
        setOf("grant_missing", "grant_revoked", "grant_read_only", "permission") ->
        "Rivet no longer has write access to that folder. Allow access again before undoing."
    error is ExternalDeleteFailure && error.code == "undo_unavailable" ->
        "Rivet's copy of that delete is no longer available."
    else -> "Rivet couldn't finish restoring the deleted file. Its copy is still kept in Rivet's storage."
}
internal fun contextUnavailableMessage(): String =
    "Rivet couldn't read the saved conversation context. Your messages are safe. Try again."

internal sealed interface ProviderRuntimeResult {
    data class Ready(val config: ProviderConfig, val apiKey: String) : ProviderRuntimeResult
    data class Failure(val message: String) : ProviderRuntimeResult
}

internal fun interface ProviderRuntimeSource {
    suspend fun load(): ProviderRuntimeResult
    suspend fun loadFor(configId: String): ProviderRuntimeResult =
        ProviderRuntimeResult.Failure("The selected provider no longer exists.")
    suspend fun configs(): List<ProviderConfig> =
        (load() as? ProviderRuntimeResult.Ready)?.let { listOf(it.config) }.orEmpty()
    suspend fun updateReasoning(providerId: String, level: ReasoningLevel) {}
    suspend fun updateLimits(providerId: String, transform: (ProviderConfig) -> ProviderConfig) {}
    suspend fun restoreModel(selection: SessionModelSelection?): SessionModelSelection? = selection
    suspend fun load(selection: SessionModelSelection?): ProviderRuntimeResult = load()
    suspend fun loadForAlarm(selection: SessionModelSelection): ProviderRuntimeResult = load(selection)
    fun alarmAuthorizationCurrent(config: ProviderConfig, key: String): Boolean =
        config.type != ProviderType.ChatGptPlan

    suspend fun attachmentConfig(selection: SessionModelSelection?): ProviderConfig? =
        (load(selection) as? ProviderRuntimeResult.Ready)?.config
    fun confirmsWorker(config: ProviderConfig, seal: RecipientSeal): Boolean = false
    fun composerRoutePin(config: ProviderConfig): ComposerRoutePin? = pin(config, "injected route")
}

private fun pin(config: ProviderConfig, accountRevision: String): ComposerRoutePin {
    val digest = MessageDigest.getInstance("SHA-256")
    fun add(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        digest.update(bytes.size.toString().toByteArray(Charsets.UTF_8))
        digest.update(0.toByte())
        digest.update(bytes)
    }
    add("rivet-composer-route/v1")
    add(accountRevision)
    add(config.type.name)
    add(config.baseUrl.trim().trimEnd('/'))
    // Effort is a generation setting, not the recipient. Choosing a lower effort
    // after the provider rejects one must not retarget or refuse the same message.
    for (header in config.headers) {
        add(header.name.lowercase(java.util.Locale.ROOT))
        add(header.value)
    }
    return ComposerRoutePin(config.id, config.model, digest.digest().joinToString("") { "%02x".format(it) })
}

internal suspend fun ProviderRuntimeSource.captureComposerRoute(selection: SessionModelSelection?): ComposerRoutePin? {
    val config = attachmentConfig(selection) ?: return null
    // Some callers historically fall back to the global provider. That cannot admit a
    // queued draft on a different provider or under a different model.
    if (selection != null && (selection.providerId != config.id || selection.modelId != config.model)) return null
    return composerRoutePin(config)
}

internal suspend fun ProviderRuntimeSource.routeIsCurrent(route: ComposerRoutePin): Boolean {
    val selection = SessionModelSelection(route.providerId, route.modelId)
    return captureComposerRoute(selection) == route
}

internal fun selectSessionModel(
    saved: SessionModelSelection?,
    activeProviderId: String?,
    configs: List<ProviderConfig>,
): ProviderConfig? {
    val selected = saved?.let { selection ->
        configs.firstOrNull { it.id == selection.providerId }?.withChatModel(selection.modelId)
    }
    return selected ?: configs.firstOrNull { it.id == activeProviderId && it.model.isNotBlank() }
}

internal fun ProviderRuntimeSource.observeVision(client: ProviderClient, config: ProviderConfig) {
    if (client is OpenAiCompatibleClient) client.onVisionObserved = { model, supportsVision, observedAt ->
        updateLimits(config.id) { current ->
            if (current.type == config.type) {
                VisionCapability.learn(current, model, config.baseUrl, supportsVision, observedAt)
            } else current
        }
    }
    if (client is OpenAiCompatibleClient) client.onImageCapObserved = { model, maxImages, observedAt ->
        updateLimits(config.id) { current ->
            if (current.type == config.type) {
                VisionCapability.learnImageCap(current, model, config.baseUrl, maxImages, observedAt)
            } else current
        }
    }
    if (client is GeminiClient) client.onInputObserved = { model, input, accepted, observedAt ->
        updateLimits(config.id) { current ->
            if (current.type == config.type) {
                InputCapability.learn(current, model, config.baseUrl, input, accepted, observedAt)
            } else current
        }
    }
}

internal class StoredProviderRuntimeSource(
    private val providerStore: ProviderStore,
    private val secrets: SecretStore,
) : ProviderRuntimeSource {
    constructor(app: Application) : this(ProviderStore(app), SecretStore(app))

    override suspend fun load(): ProviderRuntimeResult {
        val activeId = providerStore.activeIdSnapshot()
            ?: return ProviderRuntimeResult.Failure("Choose a model first. Add one in Settings.")
        return loadFor(activeId)
    }

    override suspend fun loadFor(configId: String): ProviderRuntimeResult {
        val config = providerStore.configSnapshot().firstOrNull { it.id == configId }
            ?: return ProviderRuntimeResult.Failure("The selected provider no longer exists.")
        return resolveConfig(config)
    }

    override suspend fun configs(): List<ProviderConfig> = providerStore.configSnapshot()

    private suspend fun selectedConfig(selection: SessionModelSelection?): ProviderConfig? {
        val configured = configs()
        // A saved selection is explicit. Failure to restore it is not approval
        // to send its context to whichever provider is active elsewhere.
        return if (selection == null) selectSessionModel(null, providerStore.activeIdSnapshot(), configured)
        else configured.firstOrNull { it.id == selection.providerId }?.withChatModel(selection.modelId)
    }

    override suspend fun restoreModel(selection: SessionModelSelection?): SessionModelSelection? =
        // Reopen should not silently move a saved chat to another account/model. Keep
        // the old binding visible until the user explicitly chooses a replacement.
        selection ?: selectedConfig(null)?.let { SessionModelSelection(it.id, it.model) }

    override suspend fun load(selection: SessionModelSelection?): ProviderRuntimeResult {
        if (selection == null) return load()
        val config = selectedConfig(selection)
            ?: return ProviderRuntimeResult.Failure("This chat's saved model isn't available. Choose a model to continue.")
        return resolveConfig(config)
    }

    // A wake cannot silently refresh a subscription, change account or prompt for sign-in.
    private fun alarmToken(config: ProviderConfig): String? {
        if (!config.nativePlan) return null
        val bundle = decodeChatGptBundleRecord(secrets.oauthBundle(config.id)) ?: return null
        return bundle.accessToken.takeIf {
            it.isNotBlank() && !bundle.accessTokenExpired() && hasPlanScope(bundle.scopes.joinToString(" "))
        }
    }

    override fun alarmAuthorizationCurrent(config: ProviderConfig, key: String): Boolean =
        config.type != ProviderType.ChatGptPlan || key == alarmToken(config)

    override suspend fun loadForAlarm(selection: SessionModelSelection): ProviderRuntimeResult {
        val config = selectedConfig(selection) ?: return ProviderRuntimeResult.Failure("Alarm model unavailable.")
        if (config.type != ProviderType.ChatGptPlan) return resolveConfig(config)
        val key = alarmToken(config) ?: return ProviderRuntimeResult.Failure("Check your plan sign-in before continuing.")
        return ProviderRuntimeResult.Ready(config, key)
    }

    override suspend fun attachmentConfig(selection: SessionModelSelection?): ProviderConfig? =
        selectedConfig(selection)

    override fun confirmsWorker(config: ProviderConfig, seal: RecipientSeal): Boolean =
        secrets.workerRecipients.matches(config, seal)

    override fun composerRoutePin(config: ProviderConfig): ComposerRoutePin? {
        val account = when (config.type) {
            ProviderType.Local -> com.kaiser.rivet.local.LocalRuntime.models()?.entry(config.model)?.let {
                it.sha256 ?: it.id
            } ?: return null
            ProviderType.ChatGptPlan -> decodeChatGptBundleRecord(secrets.oauthBundle(config.id))?.let {
                // Refresh tokens rotate. The verified account, OAuth client and approved scopes do not.
                it.sub.takeIf(String::isNotBlank)?.let { subject ->
                    listOf(subject, it.clientId, it.scopes.sorted().joinToString(" ")).joinToString("\u0000")
                }
            } ?: return null
            else -> secrets.encryptedApiKeyRevision(config.id) ?: return null
        }
        return pin(config, account)
    }

    // Never resolve a replacement account (or refresh OAuth) on the way to checking a saved API route.
    internal suspend fun pinnedApiConfig(route: ComposerRoutePin, typed: Boolean): ProviderConfig? {
        val saved = configs().singleOrNull { it.id == route.providerId } ?: return null
        if (!saved.apiKeyRoute() || route.modelId in saved.unavailableModels) return null
        val selected = saved.withChatModel(route.modelId)
            ?: if (typed) saved.withModelId(route.modelId) else return null
        return selected.takeIf { composerRoutePin(it) == route }
    }

    internal suspend fun loadPinnedApi(route: ComposerRoutePin, typed: Boolean): ProviderRuntimeResult.Ready? {
        val config = pinnedApiConfig(route, typed) ?: return null
        val ready = resolveConfig(config) as? ProviderRuntimeResult.Ready ?: return null
        return ready.takeIf { it.apiKey.isNotBlank() && composerRoutePin(config) == route }
    }

    private suspend fun resolveConfig(config: ProviderConfig): ProviderRuntimeResult {
        if (config.type == ProviderType.Local) {
            // Local GGUF models have no API key and never touch a remote endpoint.
            return ProviderRuntimeResult.Ready(config, "")
        }
        if (config.type == ProviderType.ChatGptPlan) {
            // OAuth access token (refreshed if expired); transient refresh errors stay retryable.
            return when (val token = resolveChatGptToken(secrets, config)) {
                is ChatGptTokenResult.Ready ->
                    ProviderRuntimeResult.Ready(config, token.accessToken)
                ChatGptTokenResult.NetworkFailed ->
                    ProviderRuntimeResult.Failure("Could not reach ChatGPT to refresh your session. Check your connection and try again.")
                ChatGptTokenResult.ReauthRequired ->
                    ProviderRuntimeResult.Failure("ChatGPT sign-in expired. Sign in again in Settings.")
            }
        }
        val apiKey = secrets.apiKey(config.id)
            ?: return ProviderRuntimeResult.Failure("No API key stored for \"${config.name}\".")
        return ProviderRuntimeResult.Ready(config, apiKey)
    }

    override suspend fun updateReasoning(providerId: String, level: ReasoningLevel) {
        val current = providerStore.configSnapshot().firstOrNull { it.id == providerId } ?: return
        if (current.reasoning != level) {
            providerStore.save(current.copy(reasoning = level))
        }
    }

    override suspend fun updateLimits(providerId: String, transform: (ProviderConfig) -> ProviderConfig) {
        providerStore.mutate(providerId, transform)
    }
}

internal fun ProviderConfig.apiKeyRoute(): Boolean =
    id.isNotBlank() && id != "github.com" && !id.endsWith(":oauth") && when (type) {
        ProviderType.Local, ProviderType.ChatGptPlan -> false
        ProviderType.OpenAiCompatible, ProviderType.OpenAi, ProviderType.OpenRouter,
        ProviderType.Anthropic, ProviderType.Gemini -> true
    }
