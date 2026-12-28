package es.zombielawng.nom.homeandi.data.remote

import com.google.gson.annotations.SerializedName

/**
 * Phase 6.2: oMLX per-model inference settings, mirroring iOS
 * `HomeAIModelSettings` (OpenAIModels.swift) 1:1 — same field set, same
 * snake_case wire names.
 *
 * Every field is nullable: `null` means "not set / use server default" and
 * Gson omits nulls from serialized payloads by default, which reproduces the
 * iOS `toDictionary()` nil-skip behaviour when the settings object is PUT to
 * `/admin/api/models/{id}/settings` or merged into a chat request body
 * (iOS `HomeAIClient.streamChatEvents` "Apply Model-specific Inference
 * Settings" block).
 */
data class OmlxModelSettings(
    // MARK: - Basic Settings
    @SerializedName("model_alias") val modelAlias: String? = null,
    @SerializedName("model_type_override") val modelTypeOverride: String? = null,
    @SerializedName("max_context_window") val maxContextWindow: Int? = null,
    @SerializedName("max_tokens") val maxTokens: Int? = null,
    @SerializedName("temperature") val temperature: Double? = null,
    @SerializedName("top_p") val topP: Double? = null,
    @SerializedName("top_k") val topK: Int? = null,
    @SerializedName("min_p") val minP: Double? = null,
    @SerializedName("repetition_penalty") val repetitionPenalty: Double? = null,
    @SerializedName("presence_penalty") val presencePenalty: Double? = null,
    @SerializedName("ttl_seconds") val ttlSeconds: Int? = null,

    // MARK: - Advanced Settings
    @SerializedName("enable_thinking") val enableThinking: Boolean? = null,
    @SerializedName("thinking_budget_enabled") val thinkingBudgetEnabled: Boolean? = null,
    @SerializedName("thinking_budget_tokens") val thinkingBudgetTokens: Int? = null,
    @SerializedName("mtp_enabled") val mtpEnabled: Boolean? = null,
    @SerializedName("mtp_adaptive_max_depth") val mtpAdaptiveMaxDepth: Int? = null,
    @SerializedName("turboquant_kv_enabled") val turboquantKvEnabled: Boolean? = null,
    @SerializedName("turboquant_kv_bits") val turboquantKvBits: Double? = null,
    @SerializedName("dflash_enabled") val dflashEnabled: Boolean? = null,
    @SerializedName("qwen35_ane_prefill_enabled") val qwen35AnePrefillEnabled: Boolean? = null,
    @SerializedName("force_sampling") val forceSampling: Boolean? = null,
    @SerializedName("max_tool_result_tokens") val maxToolResultTokens: Int? = null,
    @SerializedName("is_pinned") val isPinned: Boolean? = null,
    @SerializedName("is_favorite") val isFavorite: Boolean? = null,
    @SerializedName("active_profile_name") val activeProfileName: String? = null
)

/**
 * Phase 6.3: a named parameter preset stored server-side by oMLX
 * (`GET /admin/api/models/{id}/profiles`). Mirrors iOS `OMLXProfile`.
 */
data class OmlxProfile(
    @SerializedName("name") val name: String,
    @SerializedName("display_name") val displayName: String? = null,
    @SerializedName("description") val description: String? = null,
    @SerializedName("settings") val settings: OmlxModelSettings? = null,
    @SerializedName("created_at") val createdAt: String? = null,
    @SerializedName("updated_at") val updatedAt: String? = null,
    @SerializedName("is_default") val isDefault: Boolean? = null
)

/** Envelope for the profiles list endpoint. Mirrors iOS `OMLXProfilesResponse`. */
data class OmlxProfilesResponse(
    @SerializedName("profiles") val profiles: List<OmlxProfile>? = null
)

/**
 * Envelope returned by settings PUT / profile apply / settings reset.
 * Mirrors iOS `OMLXUpdateSettingsResponse` (snake_case CodingKeys).
 */
data class OmlxUpdateSettingsResponse(
    @SerializedName("success") val success: Boolean? = null,
    @SerializedName("model_id") val modelId: String? = null,
    @SerializedName("status") val status: String? = null,
    @SerializedName("settings") val settings: OmlxModelSettings? = null,
    @SerializedName("requires_reload") val requiresReload: Boolean? = null
)