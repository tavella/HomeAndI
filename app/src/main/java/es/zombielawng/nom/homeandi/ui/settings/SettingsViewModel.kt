package es.zombielawng.nom.homeandi.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import es.zombielawng.nom.homeandi.data.local.BuiltinPromptPresets
import es.zombielawng.nom.homeandi.data.local.HostPresetEntity
import es.zombielawng.nom.homeandi.data.local.PromptPresetEntity
import es.zombielawng.nom.homeandi.data.preferences.ServerPreferencesManager
import es.zombielawng.nom.homeandi.data.remote.ModelData
import es.zombielawng.nom.homeandi.data.remote.OmlxProfile
import es.zombielawng.nom.homeandi.data.repository.ChatRepository
import es.zombielawng.nom.homeandi.data.repository.PresetsRepository
import es.zombielawng.nom.homeandi.ui.components.ConnectionState
import es.zombielawng.nom.homeandi.util.HostSanitizer
import es.zombielawng.nom.homeandi.util.NetworkResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val host: String = ServerPreferencesManager.DEFAULT_HOST,
    val port: String = ServerPreferencesManager.DEFAULT_PORT.toString(),
    /** Phase 5.2: `http` / `https`. */
    val scheme: String = ServerPreferencesManager.DEFAULT_SCHEME,
    val apiKey: String = ServerPreferencesManager.DEFAULT_API_KEY,
    val modelName: String = ServerPreferencesManager.DEFAULT_MODEL,
    val systemPrompt: String = ServerPreferencesManager.DEFAULT_SYSTEM_PROMPT,
    val isDarkMode: Boolean? = null, // null means follow system
    val connectionState: ConnectionState = ConnectionState.Idle,
    val availableModels: List<ModelData> = emptyList(),
    val saveMessage: String? = null,
    val isModelActionLoading: Boolean = false,
    val modelActionMessage: String? = null,
    val isScreenshotsEnabled: Boolean = true,
    val themeMode: String = "system",
    val isWebSearchEnabled: Boolean = false,
    /** Phase 4.5: export/import progress + result feedback. */
    val dataActionMessage: String? = null,
    /** Phase 5.1: saved connection presets (iOS "Saved Presets" card). */
    val hostPresets: List<HostPresetEntity> = emptyList(),
    val isApplyingPreset: Boolean = false,
    /** Phase 5.4: persona library + globally active preset id. */
    val promptPresets: List<PromptPresetEntity> = emptyList(),
    val activePromptPresetId: String = BuiltinPromptPresets.DEFAULT_ID,
    /** Phase 5.4: transient "Saved" banner for prompt-library edits (2 s). */
    val promptSaveMessage: String? = null,
    /** Phase 6.4: model-list search filter (field shown when >3 models). */
    val modelSearchQuery: String = "",
    /** Phase 6.2: model being configured in the settings sheet (null = closed). */
    val configuringModel: ModelData? = null,
    /** Phase 6.2: sheet form state, seeded from the local settings cache. */
    val settingsForm: ModelSettingsForm = ModelSettingsForm(),
    val isModelSettingsSaving: Boolean = false,
    val isModelSettingsResetting: Boolean = false,
    val modelSettingsMessage: String? = null,
    val modelSettingsError: String? = null,
    /** Phase 6.3: server-side profiles for the configured model. */
    val modelProfiles: List<OmlxProfile> = emptyList(),
    val isLoadingModelProfiles: Boolean = false,
    val applyingProfileName: String? = null
) {
    /** Phase 5.1: iOS `isDefault`-style Active badge, derived from host+port match. */
    fun isActiveHostPreset(preset: HostPresetEntity): Boolean =
        HostSanitizer.sanitize(preset.host) == HostSanitizer.sanitize(host) &&
                preset.port == (port.toIntOrNull() ?: ServerPreferencesManager.DEFAULT_PORT)
}

class SettingsViewModel(
    private val preferencesManager: ServerPreferencesManager,
    private val repository: ChatRepository,
    private val presetsRepository: PresetsRepository,
    private val appContext: android.content.Context? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        loadPreferences()
        observePresets()
        fetchModels()
    }

    private fun loadPreferences() {
        val model = preferencesManager.getModelSync()
        _uiState.update {
            it.copy(
                host = preferencesManager.getHostSync(),
                port = preferencesManager.getPortSync().toString(),
                scheme = preferencesManager.getSchemeSync(),
                apiKey = preferencesManager.getApiKeySync(),
                modelName = model,
                systemPrompt = preferencesManager.getSystemPromptSync(model),
                isDarkMode = preferencesManager.getDarkModeSync(),
                isScreenshotsEnabled = preferencesManager.getScreenshotsEnabledSync(),
                themeMode = preferencesManager.getThemeModeSync(),
                isWebSearchEnabled = preferencesManager.getWebSearchEnabledSync(),
                activePromptPresetId = preferencesManager.getActivePromptPresetIdSync()
            )
        }
    }

    /** Phase 5.1/5.4: live preset lists + active persona id into the UI state. */
    private fun observePresets() {
        viewModelScope.launch {
            presetsRepository.observeHostPresets().collect { list ->
                _uiState.update { it.copy(hostPresets = list) }
            }
        }
        viewModelScope.launch {
            presetsRepository.observePromptPresets().collect { list ->
                _uiState.update { it.copy(promptPresets = list) }
            }
        }
        viewModelScope.launch {
            preferencesManager.activePromptPresetIdFlow.collect { id ->
                _uiState.update { it.copy(activePromptPresetId = id) }
            }
        }
    }

    fun updateDarkMode(isDark: Boolean?) {
        _uiState.update { it.copy(isDarkMode = isDark) }
        preferencesManager.updateDarkMode(isDark)
    }

    fun updateThemeMode(mode: String) {
        _uiState.update { it.copy(themeMode = mode) }
        preferencesManager.updateThemeMode(mode)
    }

    fun updateWebSearchEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isWebSearchEnabled = enabled) }
        preferencesManager.updateWebSearchEnabled(enabled)
    }





    fun updateHost(host: String) {
        _uiState.update { it.copy(host = host) }
    }

    fun updatePort(port: String) {
        _uiState.update { it.copy(port = port) }
    }

    /** Phase 5.2: http/https selector — the interceptor consumes it per request. */
    fun updateScheme(scheme: String) {
        _uiState.update { it.copy(scheme = scheme) }
        preferencesManager.updateScheme(scheme)
    }

    fun updateApiKey(apiKey: String) {
        _uiState.update { it.copy(apiKey = apiKey) }
    }

    fun updateModelName(modelName: String) {
        val promptForModel = preferencesManager.getSystemPromptSync(modelName)
        _uiState.update { 
            it.copy(
                modelName = modelName,
                systemPrompt = promptForModel
            ) 
        }
    }

    fun updateSystemPrompt(systemPrompt: String) {
        _uiState.update { it.copy(systemPrompt = systemPrompt) }
    }

    fun resetSystemPrompt() {
        _uiState.update { it.copy(systemPrompt = ServerPreferencesManager.DEFAULT_SYSTEM_PROMPT) }
    }

    fun testConnection() {
        fetchModels()
    }

    fun fetchModels() {
        val portInt = _uiState.value.port.toIntOrNull() ?: ServerPreferencesManager.DEFAULT_PORT
        // Ensure latest config is used for the fetch
        preferencesManager.updateServerConfig(
            host = _uiState.value.host,
            port = portInt,
            model = _uiState.value.modelName,
            systemPrompt = _uiState.value.systemPrompt,
            apiKey = _uiState.value.apiKey
        )

        _uiState.update { it.copy(connectionState = ConnectionState.Testing) }

        viewModelScope.launch {
            when (val result = repository.testConnection()) {
                is NetworkResult.Success -> {
                    val modelList = result.data
                    val firstLoadedModel = modelList.find { it.isLoaded }?.id
                    
                    _uiState.update {
                        it.copy(
                            connectionState = ConnectionState.Connected(modelCount = modelList.size),
                            availableModels = modelList,
                            modelName = if (firstLoadedModel != null && (it.modelName.isBlank() || it.modelName == ServerPreferencesManager.DEFAULT_MODEL)) {
                                firstLoadedModel
                            } else it.modelName,
                            isModelActionLoading = false
                        )
                    }
                }
                is NetworkResult.Error -> {
                    _uiState.update {
                        it.copy(
                            connectionState = ConnectionState.Error(result.message)
                        )
                    }
                }
                is NetworkResult.Loading -> {
                    _uiState.update { it.copy(connectionState = ConnectionState.Testing) }
                }
            }
        }
    }

    fun loadModel(modelId: String) {
        val model = _uiState.value.availableModels.find { it.id == modelId }
        val displayName = model?.displayName ?: modelId
        _uiState.update { it.copy(isModelActionLoading = true, modelActionMessage = "Now loading $displayName...") }
        viewModelScope.launch {
            when (val result = repository.loadModel(modelId)) {
                is NetworkResult.Success -> {
                    _uiState.update { it.copy(saveMessage = "Model loaded successfully!", modelActionMessage = null) }
                    fetchModels()
                }
                is NetworkResult.Error -> {
                    _uiState.update { it.copy(saveMessage = "Error loading model: ${result.message}", isModelActionLoading = false, modelActionMessage = null) }
                }
                else -> {
                    _uiState.update { it.copy(isModelActionLoading = false, modelActionMessage = null) }
                }
            }
        }
    }

    fun unloadModel(modelId: String) {
        val model = _uiState.value.availableModels.find { it.id == modelId || it.loadedInstances?.any { inst -> inst.id == modelId } == true }
        val displayName = model?.displayName ?: modelId
        _uiState.update { it.copy(isModelActionLoading = true, modelActionMessage = "Unloading $displayName...") }
        viewModelScope.launch {
            when (val result = repository.unloadModel(modelId)) {
                is NetworkResult.Success -> {
                    _uiState.update { it.copy(saveMessage = "Model unloaded successfully!", modelActionMessage = null) }
                    fetchModels()
                }
                is NetworkResult.Error -> {
                    _uiState.update { it.copy(saveMessage = "Error unloading model: ${result.message}", isModelActionLoading = false, modelActionMessage = null) }
                }
                else -> {
                    _uiState.update { it.copy(isModelActionLoading = false, modelActionMessage = null) }
                }
            }
        }
    }

    fun saveSettings() {
        val portInt = _uiState.value.port.toIntOrNull() ?: ServerPreferencesManager.DEFAULT_PORT
        val cleanHost = HostSanitizer.sanitize(_uiState.value.host)
        // Phase 5.3 iOS parity: re-arm the honour flag when re-saving the
        // endpoint that already succeeded; disarm when host/port changed.
        preferencesManager.syncConnectionSuccessFlag(cleanHost, portInt)
        preferencesManager.updateServerConfig(
            host = _uiState.value.host,
            port = portInt,
            model = _uiState.value.modelName,
            systemPrompt = _uiState.value.systemPrompt,
            apiKey = _uiState.value.apiKey
        )
        // Phase 5.5: any explicit save counts as a configured connection.
        preferencesManager.markConnectionConfigured()
        _uiState.update { it.copy(saveMessage = "Settings saved successfully!") }
    }

    fun clearSaveMessage() {
        _uiState.update { it.copy(saveMessage = null) }
    }

    // ---------- Phase 5.1: saved host presets ----------

    /**
     * One tap = swap host/port/key into the connection + retest (the parity
     * plan's "apply = swap server prefs + retest"; iOS `applyPreset` itself
     * does not retest, so the retest is this app's addition).
     */
    fun applyHostPreset(preset: HostPresetEntity) {
        viewModelScope.launch {
            _uiState.update { it.copy(isApplyingPreset = true) }
            val cleanHost = HostSanitizer.sanitize(preset.host)
            val apiKey = presetsRepository.getHostPresetApiKey(preset) ?: ""
            preferencesManager.syncConnectionSuccessFlag(cleanHost, preset.port)
            _uiState.update {
                it.copy(
                    host = cleanHost,
                    port = preset.port.toString(),
                    apiKey = apiKey,
                    isApplyingPreset = false
                )
            }
            preferencesManager.markConnectionConfigured()
            fetchModels()
        }
    }

    /**
     * Add-sheet save. Empty name falls back to "New Preset" (documented
     * deviation: iOS falls back to "MacBook Pro"); empty host falls back to
     * the default host, invalid port to 8000 — iOS string surgery parity.
     */
    fun addHostPreset(name: String, host: String, port: String, apiKey: String) {
        viewModelScope.launch {
            val cleanName = name.trim().ifEmpty { "New Preset" }
            val cleanHost = HostSanitizer.sanitize(host)
                .ifEmpty { ServerPreferencesManager.DEFAULT_HOST }
            val portInt = port.trim().toIntOrNull() ?: ServerPreferencesManager.DEFAULT_PORT
            presetsRepository.addHostPreset(
                name = cleanName,
                host = cleanHost,
                port = portInt,
                apiKey = apiKey.trim().ifBlank { null }
            )
            _uiState.update { it.copy(saveMessage = "Preset \"$cleanName\" saved") }
        }
    }

    /** "Save current configuration as preset" — requires a non-empty name (screen gates it). */
    fun saveCurrentAsPreset(name: String) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        viewModelScope.launch {
            val portInt = _uiState.value.port.toIntOrNull() ?: ServerPreferencesManager.DEFAULT_PORT
            presetsRepository.addHostPreset(
                name = cleanName,
                host = _uiState.value.host,
                port = portInt,
                apiKey = _uiState.value.apiKey.trim().ifBlank { null }
            )
            _uiState.update { it.copy(saveMessage = "Preset \"$cleanName\" saved") }
        }
    }

    fun deleteHostPreset(preset: HostPresetEntity) {
        viewModelScope.launch {
            presetsRepository.deleteHostPreset(preset)
        }
    }

    // ---------- Phase 5.4: prompt (persona) library ----------

    /** Tapping a library row makes it the default persona for NEW sessions. */
    fun selectActivePromptPreset(presetId: String) {
        preferencesManager.updateActivePromptPresetId(presetId)
    }

    /** Editor save: [presetId] null → create; non-null → update in place. */
    fun savePromptPreset(presetId: String?, name: String, instructions: String) {
        val cleanName = name.trim()
        if (cleanName.isEmpty() || instructions.isBlank()) return
        viewModelScope.launch {
            if (presetId == null) {
                presetsRepository.addPromptPreset(cleanName, instructions)
            } else {
                presetsRepository.getPromptPreset(presetId)?.let { existing ->
                    presetsRepository.updatePromptPreset(
                        existing.copy(name = cleanName, instructions = instructions)
                    )
                }
            }
            // iOS parity: saving the edited preset also selects it as active.
            val targetId = presetId ?: presetsRepository.getPromptPresetsOnce()
                .lastOrNull { it.name == cleanName }?.id
            if (targetId != null) preferencesManager.updateActivePromptPresetId(targetId)
            _uiState.update { it.copy(promptSaveMessage = "Saved") }
        }
    }

    fun deletePromptPreset(preset: PromptPresetEntity) {
        viewModelScope.launch {
            presetsRepository.deletePromptPreset(preset)
            if (preset.id == _uiState.value.activePromptPresetId) {
                // iOS deleteSystemPromptPreset parity: fall back to the first
                // remaining preset; if none remain, restore the built-ins.
                val remaining = presetsRepository.getPromptPresetsOnce()
                    .filter { it.id != preset.id }
                val fallback = remaining.firstOrNull()
                if (fallback != null) {
                    preferencesManager.updateActivePromptPresetId(fallback.id)
                } else {
                    presetsRepository.resetPromptPresetsToDefaults()
                    preferencesManager.updateActivePromptPresetId(BuiltinPromptPresets.DEFAULT_ID)
                }
            }
        }
    }

    /** Overflow action: wipe all personas and restore the five built-ins. */
    fun resetPromptPresets() {
        viewModelScope.launch {
            presetsRepository.resetPromptPresetsToDefaults()
            preferencesManager.updateActivePromptPresetId(BuiltinPromptPresets.DEFAULT_ID)
            _uiState.update { it.copy(promptSaveMessage = "Prompts reset to defaults") }
        }
    }

    fun clearPromptSaveMessage() {
        _uiState.update { it.copy(promptSaveMessage = null) }
    }

    // ---------- Phase 5.5: initial setup gate ----------

    /** "Skip for now" on the setup screen still arms the gate. */
    fun skipInitialSetup() {
        preferencesManager.markConnectionConfigured()
    }

    fun updateScreenshotsEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isScreenshotsEnabled = enabled) }
        preferencesManager.updateScreenshotsEnabled(enabled)
    }

    // ---------- Phase 4.5: export / import conversations (plan D1 bridge) ----------

    /** Writes the full export JSON to a SAF document [uri] (create-document result). */
    fun exportConversations(uri: android.net.Uri, fileName: String) {
        val context = appContext ?: return
        _uiState.update { it.copy(dataActionMessage = "Exporting conversations...") }
        viewModelScope.launch {
            try {
                val json = repository.exportImportManager.exportToJson()
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                } ?: throw java.io.IOException("Could not open the selected file for writing")
                _uiState.update { it.copy(dataActionMessage = "Exported to $fileName") }
            } catch (e: Exception) {
                _uiState.update { it.copy(dataActionMessage = "Export failed: ${e.message}") }
            }
        }
    }

    /** Reads an export JSON from a SAF document [uri] (open-document result). */
    fun importConversations(uri: android.net.Uri) {
        val context = appContext ?: return
        _uiState.update { it.copy(dataActionMessage = "Importing conversations...") }
        viewModelScope.launch {
            try {
                val json = context.contentResolver
                    .openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                    ?: throw java.io.IOException("Could not open the selected file")
                val report = repository.exportImportManager.importFromJson(json)
                _uiState.update {
                    it.copy(
                        dataActionMessage = "Imported ${report.importedSessions} conversation(s), " +
                                "${report.importedMessages} messages " +
                                "(skipped ${report.skippedDuplicates} duplicate(s), " +
                                "remapped ${report.remappedSessions} on id collision)"
                    )
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(dataActionMessage = "Import failed: ${e.message}") }
            }
        }
    }

    fun clearDataActionMessage() {
        _uiState.update { it.copy(dataActionMessage = null) }
    }

    fun deleteModel(modelId: String) {
        val model = _uiState.value.availableModels.find { it.id == modelId }
        val displayName = model?.displayName ?: modelId
        _uiState.update { it.copy(isModelActionLoading = true, modelActionMessage = "Deleting $displayName...") }
        viewModelScope.launch {
            when (val result = repository.deleteModel(modelId)) {
                is NetworkResult.Success -> {
                    _uiState.update { it.copy(saveMessage = "Model deleted successfully!", modelActionMessage = null) }
                    // Update settings preference if the currently selected model was deleted
                    if (_uiState.value.modelName == modelId) {
                        updateModelName(ServerPreferencesManager.DEFAULT_MODEL)
                    }
                    fetchModels()
                }
                is NetworkResult.Error -> {
                    _uiState.update { it.copy(saveMessage = "Error deleting model: ${result.message}", isModelActionLoading = false, modelActionMessage = null) }
                }
                else -> {
                    _uiState.update { it.copy(isModelActionLoading = false, modelActionMessage = null) }
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // Phase 6.2/6.3: per-model settings sheet + profiles
    // ---------------------------------------------------------------------

    /** Phase 6.4: model-list search filter (Settings + chat picker). */
    fun updateModelSearchQuery(query: String) {
        _uiState.update { it.copy(modelSearchQuery = query) }
    }

    /** Opens the settings sheet, seeding the form from the local cache (iOS `.task` parity). */
    fun openModelSettings(model: ModelData) {
        val cached = preferencesManager.getModelSettings(model.id)
        _uiState.update {
            it.copy(
                configuringModel = model,
                settingsForm = ModelSettingsForm.fromSettings(cached),
                modelProfiles = emptyList(),
                modelSettingsMessage = null,
                modelSettingsError = null,
                applyingProfileName = null
            )
        }
        loadModelProfiles()
    }

    fun closeModelSettings() {
        _uiState.update {
            it.copy(
                configuringModel = null,
                modelSettingsMessage = null,
                modelSettingsError = null,
                modelProfiles = emptyList()
            )
        }
    }

    fun updateSettingsForm(transform: (ModelSettingsForm) -> ModelSettingsForm) {
        _uiState.update { it.copy(settingsForm = transform(it.settingsForm)) }
    }

    fun clearModelSettingsMessage() {
        _uiState.update { it.copy(modelSettingsMessage = null, modelSettingsError = null) }
    }

    /**
     * Phase 6.2 (iOS `saveSettings` parity): the repository caches locally
     * even when the server PUT fails; the message then warns instead of
     * confirming ("Settings updated locally").
     */
    fun saveModelSettings() {
        val model = _uiState.value.configuringModel ?: return
        val settings = _uiState.value.settingsForm.toSettings()
        val displayName = model.displayName ?: model.id
        _uiState.update { it.copy(isModelSettingsSaving = true, modelSettingsMessage = null, modelSettingsError = null) }
        viewModelScope.launch {
            val result = repository.updateModelSettings(model.id, settings)
            _uiState.update {
                it.copy(
                    isModelSettingsSaving = false,
                    settingsForm = ModelSettingsForm.fromSettings(result.settings),
                    modelSettingsMessage = if (result.serverConfirmed) {
                        "Settings saved for $displayName"
                    } else {
                        "Settings updated locally (server unreachable)"
                    }
                )
            }
        }
    }

    /** Phase 6.2 (iOS `resetSettings` parity): server reset with local-defaults fallback. */
    fun resetModelSettings() {
        val model = _uiState.value.configuringModel ?: return
        _uiState.update { it.copy(isModelSettingsResetting = true, modelSettingsMessage = null, modelSettingsError = null) }
        viewModelScope.launch {
            when (val result = repository.resetModelSettings(model.id)) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isModelSettingsResetting = false,
                            settingsForm = ModelSettingsForm.fromSettings(result.data),
                            modelSettingsMessage = "Model settings reset to defaults"
                        )
                    }
                }
                is NetworkResult.Error -> {
                    // iOS fallback: reset to local defaults (alias=id, 0.7/1.0/40).
                    val defaultsForm = ModelSettingsForm.resetDefaults(model.id)
                    preferencesManager.saveModelSettings(model.id, defaultsForm.toSettings())
                    _uiState.update {
                        it.copy(
                            isModelSettingsResetting = false,
                            settingsForm = defaultsForm,
                            modelSettingsMessage = "Model settings reset locally"
                        )
                    }
                }
                else -> _uiState.update { it.copy(isModelSettingsResetting = false) }
            }
        }
    }

    /** Phase 6.3 (iOS `loadProfiles` parity): best-effort; failures show an empty list. */
    fun loadModelProfiles() {
        val model = _uiState.value.configuringModel ?: return
        _uiState.update { it.copy(isLoadingModelProfiles = true) }
        viewModelScope.launch {
            val profiles = repository.fetchModelProfiles(model.id)
            _uiState.update { it.copy(modelProfiles = profiles, isLoadingModelProfiles = false) }
        }
    }

    /** Phase 6.3 (iOS `applyProfile` parity): with local-settings fallback. */
    fun applyModelProfile(profile: OmlxProfile) {
        val model = _uiState.value.configuringModel ?: return
        _uiState.update { it.copy(applyingProfileName = profile.name, modelSettingsMessage = null, modelSettingsError = null) }
        viewModelScope.launch {
            when (val result = repository.applyModelProfile(model.id, profile.name)) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            applyingProfileName = null,
                            settingsForm = ModelSettingsForm.fromSettings(result.data)
                                .copy(activeProfileName = profile.name),
                            modelSettingsMessage = "Profile '${profile.displayName ?: profile.name}' applied!"
                        )
                    }
                }
                is NetworkResult.Error -> {
                    // iOS fallback: apply the profile's embedded settings locally.
                    val profileSettings = profile.settings
                    if (profileSettings != null) {
                        val local = profileSettings.copy(activeProfileName = profile.name)
                        preferencesManager.saveModelSettings(model.id, local)
                        _uiState.update {
                            it.copy(
                                applyingProfileName = null,
                                settingsForm = ModelSettingsForm.fromSettings(local),
                                modelSettingsMessage = "Profile settings applied locally"
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(applyingProfileName = null, modelSettingsError = "Failed to apply profile: ${result.message}")
                        }
                    }
                }
                else -> _uiState.update { it.copy(applyingProfileName = null) }
            }
        }
    }

    class Factory(
        private val preferencesManager: ServerPreferencesManager,
        private val repository: ChatRepository,
        private val presetsRepository: PresetsRepository,
        private val appContext: android.content.Context
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SettingsViewModel(preferencesManager, repository, presetsRepository, appContext) as T
        }
    }
}
