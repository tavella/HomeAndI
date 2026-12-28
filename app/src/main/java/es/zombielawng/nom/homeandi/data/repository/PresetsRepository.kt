package es.zombielawng.nom.homeandi.data.repository

import es.zombielawng.nom.homeandi.data.local.BuiltinPromptPresets
import es.zombielawng.nom.homeandi.data.local.HostPresetDao
import es.zombielawng.nom.homeandi.data.local.HostPresetEntity
import es.zombielawng.nom.homeandi.data.local.PromptPresetDao
import es.zombielawng.nom.homeandi.data.local.PromptPresetEntity
import es.zombielawng.nom.homeandi.data.security.SecretStore
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * Phase 5.1/5.4: CRUD + built-in seeding for connection and system-prompt
 * presets (iOS `ConnectionManager` preset methods + `SystemPromptPreset`
 * parity). API keys for host presets are encrypted in [SecretStore] under
 * `preset.<id>`; the DB row only records [HostPresetEntity.keyRef].
 */
class PresetsRepository(
    private val hostPresetDao: HostPresetDao,
    private val promptPresetDao: PromptPresetDao,
    private val secretStore: SecretStore
) {

    // ---- Host presets ----

    fun observeHostPresets(): Flow<List<HostPresetEntity>> = hostPresetDao.getHostPresets()

    suspend fun getHostPreset(id: String): HostPresetEntity? = hostPresetDao.getHostPresetById(id)

    suspend fun addHostPreset(
        name: String,
        host: String,
        port: Int,
        apiKey: String?
    ): HostPresetEntity {
        val id = UUID.randomUUID().toString()
        val preset = HostPresetEntity(id = id, name = name, host = host, port = port)
        if (!apiKey.isNullOrBlank()) {
            val account = SecretStore.presetAccount(id)
            secretStore.put(account, apiKey)
            hostPresetDao.insertHostPreset(preset.copy(keyRef = account))
            return preset.copy(keyRef = account)
        }
        hostPresetDao.insertHostPreset(preset)
        return preset
    }

    suspend fun updateHostPreset(preset: HostPresetEntity, apiKey: String?) {
        hostPresetDao.insertHostPreset(preset)
        if (!apiKey.isNullOrBlank()) {
            secretStore.put(SecretStore.presetAccount(preset.id), apiKey)
        }
    }

    suspend fun deleteHostPreset(preset: HostPresetEntity) {
        // Best-effort secret cleanup — a missing entry is not an error.
        preset.keyRef?.let { runCatching { secretStore.delete(it) } }
        hostPresetDao.deleteHostPreset(preset)
    }

    suspend fun getHostPresetApiKey(preset: HostPresetEntity): String? {
        val account = preset.keyRef ?: return null
        return secretStore.get(account)
    }

    // ---- Prompt presets ----

    fun observePromptPresets(): Flow<List<PromptPresetEntity>> = promptPresetDao.getPromptPresets()

    suspend fun getPromptPresetsOnce(): List<PromptPresetEntity> = promptPresetDao.getPromptPresetsOnce()

    suspend fun getPromptPreset(id: String): PromptPresetEntity? = promptPresetDao.getPromptPresetById(id)

    /**
     * Phase 5.4: seeds the five built-in personas when the table is empty
     * (iOS seeds on model load; Android does it at app init — same effect,
     * idempotent because [PromptPresetDao.seedPromptPresets] is IGNORE-on-conflict).
     */
    suspend fun seedBuiltinsIfEmpty() {
        if (promptPresetDao.countPromptPresets() == 0) {
            promptPresetDao.seedPromptPresets(BuiltinPromptPresets.all())
        }
    }

    suspend fun addPromptPreset(name: String, instructions: String): PromptPresetEntity {
        val preset = PromptPresetEntity(
            id = UUID.randomUUID().toString(),
            name = name,
            instructions = instructions,
            isBuiltIn = false
        )
        promptPresetDao.insertPromptPreset(preset)
        return preset
    }

    suspend fun updatePromptPreset(preset: PromptPresetEntity) {
        promptPresetDao.updatePromptPreset(preset)
    }

    suspend fun deletePromptPreset(preset: PromptPresetEntity) {
        promptPresetDao.deletePromptPreset(preset)
    }

    /** Phase 5.4: wipe everything and re-seed the five originals (iOS reset semantics). */
    suspend fun resetPromptPresetsToDefaults() {
        promptPresetDao.deleteAllPromptPresets()
        promptPresetDao.seedPromptPresets(BuiltinPromptPresets.all())
    }
}