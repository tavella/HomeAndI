package es.zombielawng.nom.homeandi.ui.settings

import es.zombielawng.nom.homeandi.data.remote.OmlxModelSettings

/**
 * Phase 6.2: form state for the per-model settings sheet — a pure Kotlin
 * mirror of the iOS `ModelSettingsViewModel` field set + parsing/clamping
 * rules, kept UI-free so the mapping is unit-testable.
 *
 * Text fields hold the raw user input; [toSettings] applies the same
 * rules as iOS `buildSettings()`: blank → null ("use server default"),
 * model type "auto" → null, temperature clamped to 0.0–2.0, top-P to
 * 0.0–1.0 (iOS `updateTemperature/updateTopP(fromText:)`).
 */
data class ModelSettingsForm(
    // Basic tab
    val modelAlias: String = "",
    val modelTypeOverride: String = "auto",
    val contextWindowText: String = "",
    val maxTokensText: String = "",
    val temperatureText: String = "0.7",
    val topPText: String = "1.0",
    val topKText: String = "",
    val minPText: String = "",
    val repetitionPenaltyText: String = "",
    val presencePenaltyText: String = "",
    val ttlSecondsText: String = "",
    // Advanced tab
    val enableThinking: Boolean = false,
    val thinkingBudgetEnabled: Boolean = false,
    val thinkingBudgetText: String = "4096",
    val mtpEnabled: Boolean = false,
    val mtpAdaptiveDepthText: String = "4",
    val turboquantKvEnabled: Boolean = false,
    val turboquantKvBits: Double = 4.0,
    val dflashEnabled: Boolean = false,
    val anePrefillEnabled: Boolean = false,
    val forceSampling: Boolean = false,
    val maxToolResultTokensText: String = "",
    val isPinned: Boolean = false,
    val isFavorite: Boolean = false,
    val activeProfileName: String? = null
) {

    /** iOS `buildSettings()` parity. */
    fun toSettings(): OmlxModelSettings {
        val alias = modelAlias.trim()
        return OmlxModelSettings(
            modelAlias = alias.ifEmpty { null },
            modelTypeOverride = modelTypeOverride.ifBlank { null }
                .takeIf { it != "auto" },
            maxContextWindow = contextWindowText.trim().toIntOrNull(),
            maxTokens = maxTokensText.trim().toIntOrNull(),
            temperature = temperatureText.trim().toDoubleOrNull()?.coerceIn(0.0, 2.0) ?: 0.7,
            topP = topPText.trim().toDoubleOrNull()?.coerceIn(0.0, 1.0) ?: 1.0,
            topK = topKText.trim().toIntOrNull(),
            minP = minPText.trim().toDoubleOrNull(),
            repetitionPenalty = repetitionPenaltyText.trim().toDoubleOrNull(),
            presencePenalty = presencePenaltyText.trim().toDoubleOrNull(),
            ttlSeconds = ttlSecondsText.trim().toIntOrNull(),
            enableThinking = enableThinking,
            thinkingBudgetEnabled = thinkingBudgetEnabled,
            thinkingBudgetTokens = thinkingBudgetText.trim().toIntOrNull(),
            mtpEnabled = mtpEnabled,
            mtpAdaptiveMaxDepth = mtpAdaptiveDepthText.trim().toIntOrNull(),
            turboquantKvEnabled = turboquantKvEnabled,
            turboquantKvBits = turboquantKvBits,
            dflashEnabled = dflashEnabled,
            qwen35AnePrefillEnabled = anePrefillEnabled,
            forceSampling = forceSampling,
            maxToolResultTokens = maxToolResultTokensText.trim().toIntOrNull(),
            isPinned = isPinned,
            isFavorite = isFavorite,
            activeProfileName = activeProfileName
        )
    }

    companion object {
        /**
         * iOS `populateFields(from:)` parity: nulls fall back to the field
         * defaults ("auto", "0.7", "1.0", "4096", "4", empty strings).
         */
        fun fromSettings(settings: OmlxModelSettings?): ModelSettingsForm = ModelSettingsForm(
            modelAlias = settings?.modelAlias ?: "",
            modelTypeOverride = settings?.modelTypeOverride ?: "auto",
            contextWindowText = settings?.maxContextWindow?.toString() ?: "",
            maxTokensText = settings?.maxTokens?.toString() ?: "",
            temperatureText = settings?.temperature?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "0.7",
            topPText = settings?.topP?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "1.0",
            topKText = settings?.topK?.toString() ?: "",
            minPText = settings?.minP?.toString() ?: "",
            repetitionPenaltyText = settings?.repetitionPenalty?.toString() ?: "",
            presencePenaltyText = settings?.presencePenalty?.toString() ?: "",
            ttlSecondsText = settings?.ttlSeconds?.toString() ?: "",
            enableThinking = settings?.enableThinking ?: false,
            thinkingBudgetEnabled = settings?.thinkingBudgetEnabled ?: false,
            thinkingBudgetText = settings?.thinkingBudgetTokens?.toString() ?: "4096",
            mtpEnabled = settings?.mtpEnabled ?: false,
            mtpAdaptiveDepthText = settings?.mtpAdaptiveMaxDepth?.toString() ?: "4",
            turboquantKvEnabled = settings?.turboquantKvEnabled ?: false,
            turboquantKvBits = settings?.turboquantKvBits ?: 4.0,
            dflashEnabled = settings?.dflashEnabled ?: false,
            anePrefillEnabled = settings?.qwen35AnePrefillEnabled ?: false,
            forceSampling = settings?.forceSampling ?: false,
            maxToolResultTokensText = settings?.maxToolResultTokens?.toString() ?: "",
            isPinned = settings?.isPinned ?: false,
            isFavorite = settings?.isFavorite ?: false,
            activeProfileName = settings?.activeProfileName
        )

        /**
         * iOS `resetSettings` catch-block fallback defaults
         * (`modelAlias: modelId, temperature: 0.7, topP: 1.0, topK: 40`).
         */
        fun resetDefaults(modelId: String): ModelSettingsForm = ModelSettingsForm().let { base ->
            base.copy(
                modelAlias = modelId,
                temperatureText = "0.70",
                topPText = "1.00",
                topKText = "40"
            )
        }
    }
}