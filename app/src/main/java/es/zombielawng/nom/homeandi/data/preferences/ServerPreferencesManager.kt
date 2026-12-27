package es.zombielawng.nom.homeandi.data.preferences

import android.content.Context
import android.content.SharedPreferences
import es.zombielawng.nom.homeandi.data.local.BuiltinPromptPresets
import es.zombielawng.nom.homeandi.data.remote.OmlxModelSettings
import es.zombielawng.nom.homeandi.data.security.SecretManager
import es.zombielawng.nom.homeandi.data.security.SecretStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class ServerPreferencesManager(
    context: Context,
    /** Exposed so [PresetsRepository]-style consumers share this instance's Keystore. */
    val secretStore: SecretStore = SecretManager(context)
) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("home_and_i_prefs", Context.MODE_PRIVATE)

    init {
        migrateLegacyApiKey()
    }

    /**
     * One-time migration (Phase 1.1): move the legacy plaintext API key from
     * `home_and_i_prefs` into the Keystore-backed [secretStore] and wipe the
     * plaintext. The plaintext is only removed after a successful read-back,
     * so a broken Keystore keeps the key usable (see [getApiKeySync] fallback).
     */
    private fun migrateLegacyApiKey() {
        val legacy = prefs.getString(KEY_API_KEY, null) ?: return
        if (legacy.isEmpty()) {
            prefs.edit().remove(KEY_API_KEY).apply()
            return
        }
        secretStore.put(SecretStore.ACCOUNT_GLOBAL_API_KEY, legacy)
        if (secretStore.get(SecretStore.ACCOUNT_GLOBAL_API_KEY) == legacy) {
            prefs.edit().remove(KEY_API_KEY).apply()
        }
    }

    private val _hostFlow = MutableStateFlow(getHostSync())
    val hostFlow: Flow<String> = _hostFlow.asStateFlow()

    private val _portFlow = MutableStateFlow(getPortSync())
    val portFlow: Flow<Int> = _portFlow.asStateFlow()

    private val _modelFlow = MutableStateFlow(getModelSync())
    val modelFlow: Flow<String> = _modelFlow.asStateFlow()

    private val _apiKeyFlow = MutableStateFlow(getApiKeySync())
    val apiKeyFlow: Flow<String> = _apiKeyFlow.asStateFlow()

    private val _systemPromptFlow = MutableStateFlow(getSystemPromptSync())
    val systemPromptFlow: Flow<String> = _systemPromptFlow.asStateFlow()

    private val _isDarkModeFlow = MutableStateFlow(getDarkModeSync())
    val isDarkModeFlow: Flow<Boolean?> = _isDarkModeFlow.asStateFlow()

    private val _themeModeFlow = MutableStateFlow(getThemeModeSync())
    val themeModeFlow: Flow<String> = _themeModeFlow.asStateFlow()

    private val _screenshotsEnabledFlow = MutableStateFlow(getScreenshotsEnabledSync())
    val screenshotsEnabledFlow: Flow<Boolean> = _screenshotsEnabledFlow.asStateFlow()

    private val _webSearchEnabledFlow = MutableStateFlow(getWebSearchEnabledSync())
    val webSearchEnabledFlow: Flow<Boolean> = _webSearchEnabledFlow.asStateFlow()

    /** Phase 5.2: `http`/`https` scheme selector (key existed since Phase 0; iOS parity). */
    private val _schemeFlow = MutableStateFlow(getSchemeSync())
    val schemeFlow: Flow<String> = _schemeFlow.asStateFlow()

    /** Phase 5.4: globally selected persona preset id (iOS `selectedPromptPresetID` parity). */
    private val _activePromptPresetIdFlow = MutableStateFlow(getActivePromptPresetIdSync())
    val activePromptPresetIdFlow: Flow<String> = _activePromptPresetIdFlow.asStateFlow()

    fun getHostSync(): String {
        return prefs.getString(KEY_HOST, DEFAULT_HOST) ?: DEFAULT_HOST
    }

    fun getLastSessionIdSync(): String? {
        return prefs.getString(KEY_LAST_SESSION, null)
    }

    fun getPortSync(): Int {
        return prefs.getInt(KEY_PORT, DEFAULT_PORT)
    }

    fun getSchemeSync(): String {
        return prefs.getString(KEY_SCHEME, DEFAULT_SCHEME) ?: DEFAULT_SCHEME
    }

    fun getModelSync(): String {
        return prefs.getString(KEY_MODEL, DEFAULT_MODEL) ?: DEFAULT_MODEL
    }

    fun getApiKeySync(): String {
        secretStore.get(SecretStore.ACCOUNT_GLOBAL_API_KEY)?.let { return it }
        // Fallback while a legacy-key migration is pending (e.g. Keystore error).
        val legacy = prefs.getString(KEY_API_KEY, null)
        return if (!legacy.isNullOrEmpty()) legacy else DEFAULT_API_KEY
    }

    fun getSystemPromptSync(modelName: String = getModelSync()): String {
        val key = getSystemPromptKey(modelName)
        return prefs.getString(key, DEFAULT_SYSTEM_PROMPT) ?: DEFAULT_SYSTEM_PROMPT
    }

    private fun getSystemPromptKey(modelName: String): String {
        return "${KEY_SYSTEM_PROMPT}_${modelName.trim()}"
    }

    fun getDarkModeSync(): Boolean? {
        if (!prefs.contains(KEY_THEME_MODE)) return null
        return prefs.getBoolean(KEY_THEME_MODE, false)
    }

    fun getFullBaseUrlSync(): String {
        return "${getSchemeSync()}://${getHostSync()}:${getPortSync()}/"
    }

    fun updateServerConfig(host: String, port: Int, model: String, systemPrompt: String = getSystemPromptSync(model), apiKey: String = getApiKeySync()) {
        // Phase 5: full iOS sanitizeHost parity (scheme, path AND embedded port).
        val cleanHost = es.zombielawng.nom.homeandi.util.HostSanitizer.sanitize(host)
        val cleanModel = model.trim()
        val cleanKey = apiKey.trim()
        val keyForModel = getSystemPromptKey(cleanModel)
        if (cleanKey.isEmpty()) {
            secretStore.delete(SecretStore.ACCOUNT_GLOBAL_API_KEY)
        } else {
            secretStore.put(SecretStore.ACCOUNT_GLOBAL_API_KEY, cleanKey)
        }
        prefs.edit()
            .putString(KEY_HOST, cleanHost)
            .putInt(KEY_PORT, port)
            .putString(KEY_MODEL, cleanModel)
            .putString(keyForModel, systemPrompt)
            .putString(KEY_SYSTEM_PROMPT, systemPrompt)
            .remove(KEY_API_KEY)
            .apply()

        _hostFlow.value = cleanHost
        _portFlow.value = port
        _modelFlow.value = cleanModel
        _systemPromptFlow.value = systemPrompt
        _apiKeyFlow.value = cleanKey
    }

    fun updateLastSessionId(sessionId: String?) {
        if (sessionId == null) {
            prefs.edit().remove(KEY_LAST_SESSION).apply()
        } else {
            prefs.edit().putString(KEY_LAST_SESSION, sessionId).apply()
        }
    }

    fun updateDarkMode(isDark: Boolean?) {
        if (isDark == null) {
            prefs.edit().remove(KEY_THEME_MODE).apply()
        } else {
            prefs.edit().putBoolean(KEY_THEME_MODE, isDark).apply()
        }
        _isDarkModeFlow.value = isDark
    }

    fun getThemeModeSync(): String {
        return prefs.getString(KEY_THEME_SELECTION, "system") ?: "system"
    }

    fun updateThemeMode(mode: String) {
        prefs.edit().putString(KEY_THEME_SELECTION, mode).apply()
        _themeModeFlow.value = mode
    }

    fun getScreenshotsEnabledSync(): Boolean {
        return prefs.getBoolean(KEY_SCREENSHOTS_ENABLED, true)
    }

    fun updateScreenshotsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SCREENSHOTS_ENABLED, enabled).apply()
        _screenshotsEnabledFlow.value = enabled
    }

    fun getWebSearchEnabledSync(): Boolean {
        return prefs.getBoolean(KEY_WEB_SEARCH_ENABLED, true)
    }

    fun updateWebSearchEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WEB_SEARCH_ENABLED, enabled).apply()
        _webSearchEnabledFlow.value = enabled
    }

    // ---------- Phase 5.2: scheme ----------

    fun updateScheme(scheme: String) {
        val clean = if (scheme.equals("https", ignoreCase = true)) "https" else "http"
        prefs.edit().putString(KEY_SCHEME, clean).apply()
        _schemeFlow.value = clean
    }

    // ---------- Phase 5.3: last-successful connection + launch policy ----------

    fun getLastSuccessfulHostSync(): String =
        prefs.getString(KEY_LAST_SUCCESSFUL_HOST, "") ?: ""

    fun getLastSuccessfulPortSync(): Int =
        prefs.getInt(KEY_LAST_SUCCESSFUL_PORT, DEFAULT_PORT)

    fun wasLastConnectionSuccessfulSync(): Boolean =
        prefs.getBoolean(KEY_WAS_LAST_CONNECTION_SUCCESSFUL, false)

    /**
     * iOS `ConnectionManager` parity (fetchModels success path): remember the
     * endpoint that just answered, so the next launch can honour it.
     */
    fun recordSuccessfulConnection(host: String, port: Int) {
        prefs.edit()
            .putBoolean(KEY_WAS_LAST_CONNECTION_SUCCESSFUL, true)
            .putString(KEY_LAST_SUCCESSFUL_HOST, host)
            .putInt(KEY_LAST_SUCCESSFUL_PORT, port)
            .apply()
    }

    /** A manual test failure (or an edited host/port) invalidates the honour flag. */
    fun clearLastConnectionSuccess() {
        prefs.edit().putBoolean(KEY_WAS_LAST_CONNECTION_SUCCESSFUL, false).apply()
    }

    /**
     * iOS `SettingsViewModel.saveSettings` flag semantics: saving the endpoint
     * that already succeeded re-arms the flag; editing host/port disarms it.
     * Call BEFORE [updateServerConfig] overwrites the current values.
     */
    fun syncConnectionSuccessFlag(newHost: String, newPort: Int) {
        val lastHost = getLastSuccessfulHostSync()
        when {
            newHost == lastHost && newPort == getLastSuccessfulPortSync() && lastHost.isNotEmpty() ->
                prefs.edit().putBoolean(KEY_WAS_LAST_CONNECTION_SUCCESSFUL, true).apply()
            getHostSync() != newHost || getPortSync() != newPort ->
                prefs.edit().putBoolean(KEY_WAS_LAST_CONNECTION_SUCCESSFUL, false).apply()
        }
    }

    /**
     * Phase 5.3: Kotlin port of iOS `ConnectionManager.applyConnectionSettingsPolicy`
     * — the 3-rule launch policy:
     *  1. no previous connection → hardcoded defaults;
     *  2. previous session connected successfully → honour those host/port;
     *  3. previous attempt unsuccessful → defaults.
     *
     * iOS also seeds a model here; Android keeps model selection in
     * ChatViewModel.fetchLoadedModels (loaded-model preference already there),
     * so only host/port are applied. Unlike iOS (whose setup gate is dead
     * code), rule 2 arms the real Android setup gate ([hasConfiguredConnectionSync]).
     */
    fun applyConnectionSettingsPolicy() {
        val cleanLastHost = es.zombielawng.nom.homeandi.util.HostSanitizer.sanitize(
            getLastSuccessfulHostSync()
        )
        if (wasLastConnectionSuccessfulSync() && cleanLastHost.isNotEmpty()) {
            val validPort = getLastSuccessfulPortSync().takeIf { it in 1..65535 } ?: DEFAULT_PORT
            prefs.edit()
                .putString(KEY_HOST, cleanLastHost)
                .putInt(KEY_PORT, validPort)
                .putBoolean(KEY_HAS_CONFIGURED_CONNECTION, true)
                .apply()
            _hostFlow.value = cleanLastHost
            _portFlow.value = validPort
        } else {
            prefs.edit()
                .putString(KEY_HOST, DEFAULT_HOST)
                .putInt(KEY_PORT, DEFAULT_PORT)
                .apply()
            _hostFlow.value = DEFAULT_HOST
            _portFlow.value = DEFAULT_PORT
        }
    }

    // ---------- Phase 5.5: first-run setup gate ----------

    /**
     * Real setup gate (iOS `hasConfiguredConnection` is dead code there —
     * it is only ever set to true; Android implements the gate for real).
     * Armed by: setup-screen Connect/Save, the regular Settings save, or Skip.
     */
    fun hasConfiguredConnectionSync(): Boolean =
        prefs.getBoolean(KEY_HAS_CONFIGURED_CONNECTION, false)

    fun markConnectionConfigured() {
        prefs.edit().putBoolean(KEY_HAS_CONFIGURED_CONNECTION, true).apply()
    }

    // ---------- Phase 5.4: active prompt preset ----------

    fun getActivePromptPresetIdSync(): String =
        prefs.getString(KEY_ACTIVE_PROMPT_PRESET_ID, BuiltinPromptPresets.DEFAULT_ID)
            ?: BuiltinPromptPresets.DEFAULT_ID

    fun updateActivePromptPresetId(presetId: String) {
        prefs.edit().putString(KEY_ACTIVE_PROMPT_PRESET_ID, presetId).apply()
        _activePromptPresetIdFlow.value = presetId
    }

    // ---------- Phase 6.2: per-model settings cache ----------

    /**
     * iOS `ConnectionManager.settings(for:)` parity: a JSON dict of model id
     * -> [OmlxModelSettings] persisted in prefs. Used to (a) prefill the
     * settings sheet across restarts and (b) merge per-model inference
     * parameters into outgoing chat requests. Callers mirror alias<->id keys
     * the same way iOS does (both entries point at the same settings object).
     */
    private val settingsCacheGson = com.google.gson.Gson()

    private fun readSettingsCache(): MutableMap<String, OmlxModelSettings> {
        val raw = prefs.getString(KEY_MODEL_SETTINGS_CACHE, null) ?: return mutableMapOf()
        return try {
            val type = object : com.google.gson.reflect.TypeToken<MutableMap<String, OmlxModelSettings>>() {}.type
            settingsCacheGson.fromJson<MutableMap<String, OmlxModelSettings>>(raw, type) ?: mutableMapOf()
        } catch (e: Exception) {
            mutableMapOf()
        }
    }

    fun getModelSettings(modelId: String): OmlxModelSettings? = readSettingsCache()[modelId]

    fun saveModelSettings(modelId: String, settings: OmlxModelSettings) {
        val cache = readSettingsCache()
        cache[modelId] = settings
        prefs.edit()
            .putString(KEY_MODEL_SETTINGS_CACHE, settingsCacheGson.toJson(cache))
            .apply()
    }

    fun removeModelSettings(modelId: String) {
        val cache = readSettingsCache()
        if (cache.remove(modelId) != null) {
            prefs.edit()
                .putString(KEY_MODEL_SETTINGS_CACHE, settingsCacheGson.toJson(cache))
                .apply()
        }
    }



    companion object {
        const val KEY_HOST = "server_host"
        const val KEY_PORT = "server_port"
        const val KEY_SCHEME = "server_scheme"
        const val KEY_MODEL = "server_model"
        const val KEY_API_KEY = "server_api_key"
        const val KEY_SYSTEM_PROMPT = "system_prompt"
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_LAST_SESSION = "last_session_id"
        const val KEY_SCREENSHOTS_ENABLED = "screenshots_enabled"
        const val KEY_THEME_SELECTION = "theme_selection"
        const val KEY_WEB_SEARCH_ENABLED = "web_search_enabled"

        /** Phase 5.3: last-known-good endpoint + honour flag (iOS AppStorage parity). */
        const val KEY_LAST_SUCCESSFUL_HOST = "last_successful_host"
        const val KEY_LAST_SUCCESSFUL_PORT = "last_successful_port"
        const val KEY_WAS_LAST_CONNECTION_SUCCESSFUL = "was_last_connection_successful"
        /** Phase 5.5: real first-run setup gate. */
        const val KEY_HAS_CONFIGURED_CONNECTION = "has_configured_connection"
        /** Phase 5.4: globally selected persona preset id. */
        const val KEY_ACTIVE_PROMPT_PRESET_ID = "active_prompt_preset_id"
        /** Phase 6.2: JSON dict of model id -> per-model inference settings. */
        const val KEY_MODEL_SETTINGS_CACHE = "model_settings_cache"



        const val DEFAULT_HOST = "10.0.2.2" // Emulator default targeting host machine
        const val DEFAULT_PORT = 8000
        const val DEFAULT_SCHEME = "http"
        const val DEFAULT_MODEL = "local-model"
        const val DEFAULT_API_KEY = ""
        const val DEFAULT_SYSTEM_PROMPT = "You are a precise, efficient, and direct AI assistant. Your goal is to provide accurate, well-structured, and actionable answers. Prioritize clarity over verbosity, avoid unnecessary conversational filler, and utilize Markdown (such as bullet points and code blocks) to organize information cleanly. When handling technical tasks, focus on clean implementation and practical utility."
    }
}
