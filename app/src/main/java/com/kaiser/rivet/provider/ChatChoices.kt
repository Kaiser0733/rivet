package com.kaiser.rivet.provider

// A missing list means a pre-H provider: its remembered models were explicitly picked in chat.
internal fun ProviderConfig.chatChoices(query: String = ""): List<ModelInfo> {
    val ids = linkedSetOf(model).apply { addAll(chatModelIds ?: rememberedModels.keys) }
    val term = query.trim()
    return ids.mapNotNull { id ->
        if (id.isBlank() || id in unavailableModels) return@mapNotNull null
        val info = rememberedModels[id]?.takeIf { it.id == id } ?: if (id == model) ModelInfo(id, id) else null
        info?.takeIf {
            it.id.contains(term, ignoreCase = true) || it.label.contains(term, ignoreCase = true) ||
                name.contains(term, ignoreCase = true)
        }
    }
}

internal fun ProviderConfig.withChoice(info: ModelInfo, selected: Boolean): ProviderConfig {
    if (info.id.isBlank()) return this
    if (info.id == model) {
        if (selected) return this
        // Unticking the default promotes the first remaining visible model; the last
        // visible model cannot be hidden because chat still needs a default.
        val fallback = chatChoices().firstOrNull { it.id != info.id } ?: return this
        val ids = chatModelIds ?: rememberedModels.keys
        return selectChatModel(fallback).copy(chatModelIds = (ids - info.id) + fallback.id)
    }
    val ids = chatModelIds ?: rememberedModels.keys
    // Visibility and historical bindings have different lifetimes.
    return if (selected) copy(
        chatModelIds = ids + info.id,
        rememberedModels = rememberedModels + (info.id to info),
        unavailableModels = unavailableModels - info.id,
    ) else copy(chatModelIds = ids - info.id)
}

internal fun ProviderConfig.rememberDefault(): ProviderConfig {
    if (model.isBlank() || type == ProviderType.Local) return this
    val limit = modelContextLimit?.takeIf { it.model == model && it.baseUrl == baseUrl }
    val info = rememberedModels[model] ?: ModelInfo(
        model, model, limit?.inputLimitTokens, trustedAnthropicModelMetadata(), limit?.maxOutputTokens,
        limit?.supportsVision, inputModalities = limit?.inputModalities.orEmpty(),
    )
    val settings = modelTokenSettings[model] ?: ModelTokenSettings()
    val migrated = settings.copy(
        manualContextWindowTokens = manualContextWindowForModel(),
        manualMaxOutputTokens = manualMaxOutputForModel(),
    )
    return copy(
        modelTokenSettings = if (settings == migrated) modelTokenSettings else modelTokenSettings + (model to migrated),
        rememberedModels = rememberedModels + (model to info),
        chatModelIds = (chatModelIds ?: rememberedModels.keys) + model,
    )
}
