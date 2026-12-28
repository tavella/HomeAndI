package es.zombielawng.nom.homeandi.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/**
 * Phase 8: MCP tool server configuration (iOS `MCPServerConfig` parity,
 * array-on-server-row decision). Tools are discovered at runtime and never
 * persisted — only the per-server disabled set is, as a JSON array of raw
 * tool names ([disabledToolNamesJson]). The bearer token is NOT stored here:
 * it lives in the Keystore-backed
 * [es.zombielawng.nom.homeandi.data.security.SecretStore] under
 * `mcp.<id>` (iOS KeychainManager parity); [bearerKeyRef] records the secret
 * account when a token is attached.
 */
@Entity(tableName = "mcp_servers")
data class McpServerEntity(
    @PrimaryKey val id: String,
    val name: String,
    val url: String,
    val bearerKeyRef: String? = null,
    val allowSelfSigned: Boolean = false,
    val enabled: Boolean = true,
    val disabledToolNamesJson: String = "[]",
    val createdAt: Long = System.currentTimeMillis()
)

@Dao
interface McpServerDao {
    @Query("SELECT * FROM mcp_servers ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<McpServerEntity>>

    @Query("SELECT * FROM mcp_servers ORDER BY createdAt ASC")
    suspend fun getAll(): List<McpServerEntity>

    @Query("SELECT * FROM mcp_servers WHERE id = :id")
    suspend fun getById(id: String): McpServerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(server: McpServerEntity)

    @Query("DELETE FROM mcp_servers WHERE id = :id")
    suspend fun deleteById(id: String)
}