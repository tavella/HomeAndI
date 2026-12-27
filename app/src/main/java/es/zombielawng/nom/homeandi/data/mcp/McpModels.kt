package es.zombielawng.nom.homeandi.data.mcp

import com.google.gson.JsonObject

/**
 * Phase 8.2: a tool discovered on an MCP server (iOS `MCPDiscoveredTool`
 * parity). Tools are never persisted — only the per-server disabled set is
 * (array-on-server-row decision, plan Phase 8). [inputSchemaJson] keeps the
 * raw JSON Schema so arbitrary MCP schemas survive a round trip into the
 * OpenAI `tools` payload.
 */
data class McpDiscoveredTool(
    val serverID: String,
    val serverName: String,
    val name: String,
    val title: String? = null,
    val description: String? = null,
    /** Raw JSON Schema (`inputSchema`); iOS `inputSchemaJSON` parity. */
    val inputSchemaJson: String = """{"type":"object","properties":{}}"""
) {
    /** Stable row identity for list keys (iOS `id` = "serverID::name"). */
    val id: String get() = "$serverID::$name"

    /**
     * iOS `parametersDictionary()` parity: decode the stored schema and
     * guarantee the `type: "object"` + `properties` defaults every OpenAI
     * server expects. Returns an empty object when the schema is unparseable.
     */
    fun parametersObject(gson: com.google.gson.Gson): JsonObject {
        val schema = runCatching {
            gson.fromJson(inputSchemaJson, JsonObject::class.java)
        }.getOrNull() ?: JsonObject()
        if (!schema.has("type") || schema.get("type").isJsonNull) {
            schema.addProperty("type", "object")
        }
        if (!schema.has("properties") || schema.get("properties").isJsonNull) {
            schema.add("properties", JsonObject())
        }
        return schema
    }
}

/**
 * Phase 8.2: connection state machine (iOS `MCPConnectionState` parity).
 * Rendered by the settings screen badges: Not Connected / Disabled /
 * Connecting… / Connected • N tools / Connection Failed.
 */
sealed class McpConnectionState {
    object Disconnected : McpConnectionState()
    object Connecting : McpConnectionState()
    data class Connected(val toolCount: Int) : McpConnectionState()
    data class Failed(val message: String) : McpConnectionState()

    val isConnected: Boolean get() = this is Connected
}

/**
 * Phase 8.2: mapping from a model-called (exposed, namespaced) tool name to
 * the server + raw tool name that executes it (iOS `MCPToolRoute` parity).
 */
data class McpToolRoute(
    val serverID: String,
    val serverName: String,
    val rawToolName: String,
    val exposedToolName: String
)

/**
 * Phase 8.2: outcome of one `tools/call` (iOS `MCPToolExecutionResult`
 * parity). Never throws — failures come back as [isError] results so the
 * tool loop can persist them as `role=tool` messages and re-stream.
 */
data class McpToolExecutionResult(
    val output: String,
    val isError: Boolean,
    val serverName: String,
    val rawToolName: String,
    val exposedToolName: String,
    val durationMs: Int
)

/**
 * Phase 8.2: persisted metadata for `role=tool` MCP rows (iOS
 * `MCPToolCallMetadata` parity). Serialized into `groundingMetadataJson`
 * (the column already exists from Phase 7) and decoded back by the tool-pill
 * UI. Field names match the iOS Codable shape exactly.
 */
data class McpToolCallMetadata(
    val mcpTool: Boolean = true,
    val serverName: String?,
    val rawToolName: String,
    val exposedToolName: String,
    val arguments: String,
    val isError: Boolean,
    val durationMs: Int? = null
)

/**
 * Phase 8.2: typed errors (iOS `MCPClientError` parity) with the same
 * user-facing messages.
 */
class McpClientException(
    val reason: Reason,
    override val message: String
) : Exception(message) {

    enum class Reason { INVALID_ENDPOINT_URL, SERVER_DISABLED, TOOL_NOT_FOUND, INVALID_TOOL_ARGUMENTS }

    companion object {
        fun invalidEndpointUrl() = McpClientException(
            Reason.INVALID_ENDPOINT_URL,
            "Invalid MCP server URL. Use http:// or https:// with a valid host."
        )

        fun serverDisabled() = McpClientException(
            Reason.SERVER_DISABLED,
            "This MCP server is currently disabled."
        )

        fun toolNotFound(name: String) = McpClientException(
            Reason.TOOL_NOT_FOUND,
            "MCP tool '$name' is not available on any enabled server."
        )

        fun invalidToolArguments(detail: String) = McpClientException(
            Reason.INVALID_TOOL_ARGUMENTS,
            "Invalid JSON arguments for tool call: $detail"
        )
    }
}
