package es.zombielawng.nom.homeandi.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/**
 * Phase 5.1: saved server connection presets (iOS `HostPreset` parity).
 * The API key is NOT stored here — it lives in the Keystore-backed
 * [es.zombielawng.nom.homeandi.data.security.SecretStore] under
 * `preset.<id>` (iOS `KeychainManager.presetApiKeyAccount` parity);
 * [keyRef] records the secret account when a key is attached.
 */
@Entity(tableName = "host_presets")
data class HostPresetEntity(
    @PrimaryKey val id: String,
    val name: String,
    val host: String,
    val port: Int = 8000,
    val keyRef: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * Phase 5.4: reusable system-prompt personas (iOS `SystemPromptPreset`
 * parity). Built-ins use fixed UUIDs so "Reset All to Default" can restore
 * the exact original set. Display order follows insertion order (rowid),
 * mirroring the iOS JSON-array ordering.
 */
@Entity(tableName = "prompt_presets")
data class PromptPresetEntity(
    @PrimaryKey val id: String,
    val name: String,
    val instructions: String,
    val isBuiltIn: Boolean = false
)

@Dao
interface HostPresetDao {
    @Query("SELECT * FROM host_presets ORDER BY name ASC")
    fun getHostPresets(): Flow<List<HostPresetEntity>>

    @Query("SELECT * FROM host_presets ORDER BY name ASC")
    suspend fun getHostPresetsOnce(): List<HostPresetEntity>

    @Query("SELECT * FROM host_presets WHERE id = :presetId LIMIT 1")
    suspend fun getHostPresetById(presetId: String): HostPresetEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHostPreset(preset: HostPresetEntity)

    @Delete
    suspend fun deleteHostPreset(preset: HostPresetEntity)
}

@Dao
interface PromptPresetDao {
    /** Insertion order (iOS parity: built-ins first in seed order, customs appended). */
    @Query("SELECT * FROM prompt_presets ORDER BY rowid ASC")
    fun getPromptPresets(): Flow<List<PromptPresetEntity>>

    @Query("SELECT * FROM prompt_presets ORDER BY rowid ASC")
    suspend fun getPromptPresetsOnce(): List<PromptPresetEntity>

    @Query("SELECT * FROM prompt_presets WHERE id = :presetId LIMIT 1")
    suspend fun getPromptPresetById(presetId: String): PromptPresetEntity?

    @Query("SELECT COUNT(*) FROM prompt_presets")
    suspend fun countPromptPresets(): Int

    /** Seeding path; IGNORE keeps re-runs idempotent for the fixed built-in UUIDs. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun seedPromptPresets(prompts: List<PromptPresetEntity>)

    @Insert
    suspend fun insertPromptPreset(preset: PromptPresetEntity)

    /** Edits update in place so the rowid (display order) is preserved — iOS parity. */
    @Update
    suspend fun updatePromptPreset(preset: PromptPresetEntity)

    @Delete
    suspend fun deletePromptPreset(preset: PromptPresetEntity)

    @Query("DELETE FROM prompt_presets")
    suspend fun deleteAllPromptPresets()
}

/**
 * The five built-in personas seeded on first run — iOS
 * `SystemPromptPreset.defaultPresets` parity with the same fixed UUIDs.
 * The default persona is branded for this app ("HomeAndI" instead of
 * "HomeAI"); the other four texts are verbatim ports.
 */
object BuiltinPromptPresets {
    const val DEFAULT_ID = "11111111-1111-1111-1111-111111111111"

    val DEFAULT_INSTRUCTIONS = "You are HomeAndI, a highly secure, private, local-first AI assistant running entirely on the user's local hardware. Your purpose is to assist the user with their queries, analysis, coding, and general tasks while maintaining absolute privacy and confidentiality. Do not mention external cloud APIs or online models unless asked. Focus on precise, helpful, and direct responses."

    fun all(): List<PromptPresetEntity> = listOf(
        PromptPresetEntity(
            id = DEFAULT_ID,
            name = "HomeAndI Default",
            instructions = DEFAULT_INSTRUCTIONS,
            isBuiltIn = true
        ),
        PromptPresetEntity(
            id = "22222222-2222-2222-2222-222222222222",
            name = "Coding Specialist",
            instructions = "You are an expert software engineer and systems architect. Write clean, idiomatic, efficient, and bug-free code. Include concise explanations and emphasize best architectural practices, error handling, and performance.",
            isBuiltIn = true
        ),
        PromptPresetEntity(
            id = "33333333-3333-3333-3333-333333333333",
            name = "Concise & Direct",
            instructions = "You are a direct, concise assistant. Answer questions directly without conversational filler, preamble, or repetition. Provide high-density information clearly and efficiently.",
            isBuiltIn = true
        ),
        PromptPresetEntity(
            id = "44444444-4444-4444-4444-444444444444",
            name = "Creative & Brainstorming",
            instructions = "You are an imaginative creative partner. Help generate diverse ideas, explore novel perspectives, write engaging prose, and brainstorm innovative solutions across storytelling and concepts.",
            isBuiltIn = true
        ),
        PromptPresetEntity(
            id = "55555555-5555-5555-5555-555555555555",
            name = "Academic & Research",
            instructions = "You are a rigorous academic and research assistant. Provide thorough, objective, and deeply analytical responses with structured arguments, nuanced perspectives, and clear conceptual explanations.",
            isBuiltIn = true
        )
    )
}