package es.zombielawng.nom.homeandi.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import es.zombielawng.nom.homeandi.HomeAndIApplication
import es.zombielawng.nom.homeandi.data.local.McpServerDao
import es.zombielawng.nom.homeandi.data.local.McpServerEntity
import es.zombielawng.nom.homeandi.data.mcp.*
import es.zombielawng.nom.homeandi.data.security.SecretStore
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/**
 * Phase 8.5: ViewModel for the MCP servers settings screen.
 * Manages server CRUD, connection testing, and tool enable/disable state.
 */
class McpServersViewModel(
    application: Application,
    private val mcpServerDao: McpServerDao,
    private val secretStore: SecretStore,
    private val mcpClientManager: McpClientManager
) : AndroidViewModel(application) {

    data class UiState(
        val servers: List<McpServerEntity> = emptyList(),
        val connectionStates: Map<String, McpConnectionState> = emptyMap(),
        val discoveredTools: Map<String, List<McpDiscoveredTool>> = emptyMap(),
        val errorMessage: String? = null
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    init {
        observeServers()
        observeConnectionStates()
        observeDiscoveredTools()
    }

    private fun observeServers() {
        viewModelScope.launch {
            mcpServerDao.observeAll().collect { servers ->
                _uiState.update { it.copy(servers = servers) }
            }
        }
    }

    private fun observeConnectionStates() {
        viewModelScope.launch {
            mcpClientManager.connectionStates.collect { states ->
                _uiState.update { it.copy(connectionStates = states) }
            }
        }
    }

    private fun observeDiscoveredTools() {
        viewModelScope.launch {
            mcpClientManager.discoveredTools.collect { tools ->
                _uiState.update { it.copy(discoveredTools = tools) }
            }
        }
    }

    suspend fun setServerEnabled(serverID: String, enabled: Boolean) {
        val server = mcpServerDao.getById(serverID) ?: return
        mcpServerDao.upsert(server.copy(enabled = enabled))
        if (!enabled) {
            mcpClientManager.disconnect(serverID)
        }
    }

    suspend fun deleteServer(serverID: String) {
        mcpServerDao.deleteById(serverID)
        mcpClientManager.disconnect(serverID)
        secretStore.delete(SecretStore.mcpAccount(serverID))
    }

    suspend fun saveServer(entity: McpServerEntity, bearerToken: String?) {
        mcpServerDao.upsert(entity)
        if (bearerToken != null) {
            secretStore.put(SecretStore.mcpAccount(entity.id), bearerToken)
        } else {
            secretStore.delete(SecretStore.mcpAccount(entity.id))
        }
        if (!entity.enabled) {
            mcpClientManager.disconnect(entity.id)
        }
    }

    suspend fun testConnection(server: McpServerEntity) {
        try {
            val snapshot = McpServerSnapshot.from(server)
            mcpClientManager.testConnection(snapshot)
        } catch (e: Exception) {
            _uiState.update { it.copy(errorMessage = "Connection failed: ${e.message}") }
        }
    }

    suspend fun testConnectionWithOverride(
        snapshot: McpServerSnapshot,
        bearerTokenOverride: String?
    ): List<McpDiscoveredTool> {
        return mcpClientManager.testConnection(snapshot, bearerTokenOverride)
    }

    suspend fun setToolEnabled(serverID: String, toolName: String, enabled: Boolean) {
        val server = mcpServerDao.getById(serverID) ?: return
        val currentDisabled = McpDisabledTools.decode(server.disabledToolNamesJson).toMutableSet()
        if (enabled) {
            currentDisabled.remove(toolName)
        } else {
            currentDisabled.add(toolName)
        }
        mcpServerDao.upsert(
            server.copy(disabledToolNamesJson = McpDisabledTools.encode(currentDisabled))
        )
    }

    suspend fun enableAllTools(serverID: String) {
        val server = mcpServerDao.getById(serverID) ?: return
        mcpServerDao.upsert(server.copy(disabledToolNamesJson = "[]"))
    }

    suspend fun disableAllTools(serverID: String) {
        val server = mcpServerDao.getById(serverID) ?: return
        val tools = _uiState.value.discoveredTools[serverID] ?: emptyList()
        val allToolNames = tools.map { it.name }
        mcpServerDao.upsert(
            server.copy(disabledToolNamesJson = McpDisabledTools.encode(allToolNames))
        )
    }

    fun getBearerToken(serverID: String): String? {
        return secretStore.get(SecretStore.mcpAccount(serverID))
    }

    fun getDiscoveredTools(serverID: String): List<McpDiscoveredTool> {
        return _uiState.value.discoveredTools[serverID] ?: emptyList()
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    companion object {
        fun factory(application: Application): androidx.lifecycle.ViewModelProvider.Factory =
            object : androidx.lifecycle.ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                    val app = application as HomeAndIApplication
                    return McpServersViewModel(
                        application,
                        app.database.mcpServerDao(),
                        app.secretStore,
                        app.mcpClientManager
                    ) as T
                }
            }

        fun create(application: Application): McpServersViewModel {
            val app = application as HomeAndIApplication
            return McpServersViewModel(
                application,
                app.database.mcpServerDao(),
                app.secretStore,
                app.mcpClientManager
            )
        }
    }
}