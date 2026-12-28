package es.zombielawng.nom.homeandi.data.mcp

import android.net.Uri
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import es.zombielawng.nom.homeandi.data.local.McpServerDao
import es.zombielawng.nom.homeandi.data.security.SecretStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Phase 8.2: hand-rolled MCP client over the Streamable HTTP transport
 * (iOS `MCPClientManager.swift` parity; decision D6 resolved in the 8.1
 * spike — the kotlin-sdk has no Android target and drags in incompatible
 * coroutines/Ktor/okhttp versions, so the small documented wire protocol is
 * implemented directly on OkHttp).
 *
 * Wire protocol (2025-11-25 Streamable HTTP, as used by the iOS SDK):
 *  - POST JSON-RPC 2.0 requests to the endpoint URL;
 *  - responses arrive either as inline `application/json` or as
 *    `text/event-stream` SSE frames (`data:` lines carrying the JSON-RPC
 *    response);
 *  - `initialize` handshake first, then `notifications/initialized`
 *    (expects HTTP 202, no body);
 *  - the server may assign a session via the `Mcp-Session-Id` response
 *    header, which is echoed on every subsequent request;
 *  - `tools/list` is cursor-paginated (max 20 pages);
 *  - `tools/call` carries `name` + `arguments`.
 *
 * Sessions are cached per server and invalidated when the endpoint URL, the
 * self-signed flag or the bearer-token fingerprint changes
 * ([tokenFingerprint] = "<len>:<hash>", iOS parity). Every tool call gets one
 * automatic reconnect retry (iOS `executeToolCall` parity).
 *
 * Networking: each server gets its own OkHttpClient — ephemeral semantics
 * (no cache), no proxy, 60 s request / 600 s resource timeouts (iOS
 * `makeSessionConfiguration` parity) — and crucially NO
 * `DynamicUrlInterceptor`: MCP endpoints are absolute URLs unrelated to the
 * HomeAndI server. Per-server self-signed trust (8.3) is applied via a
 * scoped [SelfSignedTrustManager] on that client only.
 */
class McpClientManager(
    private val mcpServerDao: McpServerDao,
    private val secretStore: SecretStore
) {

    private val gson = Gson()

    /** Live connection states keyed by server id (iOS `connectionStates`). */
    private val _connectionStates = MutableStateFlow<Map<String, McpConnectionState>>(emptyMap())
    val connectionStates: StateFlow<Map<String, McpConnectionState>> = _connectionStates.asStateFlow()

    /** Discovered tools keyed by server id (iOS `discoveredToolsByServer`). */
    private val _discoveredTools = MutableStateFlow<Map<String, List<McpDiscoveredTool>>>(emptyMap())
    val discoveredTools: StateFlow<Map<String, List<McpDiscoveredTool>>> = _discoveredTools.asStateFlow()

    private data class ActiveSession(
        val client: OkHttpClient,
        val endpointURLString: String,
        val allowSelfSignedTLS: Boolean,
        val tokenFingerprint: String,
        val sessionId: String?
    )

    private val activeSessions = mutableMapOf<String, ActiveSession>()
    private var toolRoutes: Map<String, McpToolRoute> = emptyMap()
    private val sessionLock = Mutex()
    private val requestIds = AtomicInteger(0)

    // MARK: - Tool Namespacing

    companion object {
        const val CLIENT_NAME = "HomeAndI"
        const val CLIENT_VERSION = "1.0.0"
        private const val MAX_TOOL_LIST_PAGES = 20
        private const val SESSION_HEADER = "Mcp-Session-Id"
        private const val JSON_MEDIA = "application/json"
        private const val MAX_RESPONSE_BYTES = 16L * 1024 * 1024 // iOS 16 MiB frame cap

        /**
         * iOS `exposedToolName` parity: `mcp_<first 8 hex of uuid>__<sanitized>`
         * truncated so the whole name stays ≤ 64 chars. Sanitization keeps
         * ASCII letters/digits/underscore/hyphen; everything else becomes `_`.
         */
        fun exposedToolName(serverID: String, rawToolName: String): String {
            val hex = serverID.replace("-", "").lowercase(Locale.US)
            val prefix = "mcp_" + hex.take(8) + "__"
            val sanitized = buildString {
                for (char in rawToolName) {
                    append(
                        if (char.code < 128 &&
                            (char.isLetter() || char.isDigit() || char == '_' || char == '-')
                        ) char else '_'
                    )
                }
            }
            val maxSuffixLen = maxOf(1, 64 - prefix.length)
            return prefix + sanitized.take(maxSuffixLen)
        }

        /**
         * iOS `decodeArguments` parity: empty or `{}` payloads decode to null
         * (no `arguments` key on the wire); anything else must be a JSON
         * object.
         */
        fun decodeArguments(argumentsJSON: String): JsonObject? {
            val trimmed = argumentsJSON.trim()
            if (trimmed.isEmpty() || trimmed == "{}") return null
            val decoded = runCatching {
                Gson().fromJson(trimmed, JsonObject::class.java)
            }.getOrNull() ?: throw McpClientException.invalidToolArguments("Non-object arguments payload")
            return if (decoded.entrySet().isEmpty()) null else decoded
        }

        /**
         * iOS `tokenFingerprint` parity: "<len>:<hash>" — enough to detect a
         * changed bearer token without storing or logging the token itself.
         */
        fun tokenFingerprint(token: String?): String {
            if (token.isNullOrEmpty()) return ""
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(token.toByteArray(Charsets.UTF_8))
            val hash = digest.joinToString("") { "%02x".format(it) }
            return "${token.length}:$hash"
        }

        /**
         * iOS `serializeToolContent` parity: flatten a `tools/call` result's
         * `content` array into the text the model sees. Text parts pass
         * through; image/audio become bracketed summaries; embedded resources
         * and resource links get their own shapes; anything else falls back to
         * sorted-key JSON. Empty output becomes the iOS placeholder string.
         */
        fun serializeToolContent(content: JsonArray?): String {
            if (content == null || content.size() == 0) return "(Tool completed with no output)"

            val parts = mutableListOf<String>()
            for (element in content) {
                val item = element.asJsonObject
                when (item.get("type")?.takeIf { it.isJsonPrimitive }?.asString ?: "") {
                    "text" -> {
                        item.get("text")?.takeIf { it.isJsonPrimitive }?.asString
                            ?.takeIf { it.isNotEmpty() }?.let(parts::add)
                    }
                    "image" -> {
                        val mime = item.get("mimeType")?.takeIf { it.isJsonPrimitive }?.asString ?: "image/*"
                        val len = item.get("data")?.takeIf { it.isJsonPrimitive }?.asString?.length ?: 0
                        parts.add("[Image result: $mime, $len base64 chars]")
                    }
                    "audio" -> {
                        val mime = item.get("mimeType")?.takeIf { it.isJsonPrimitive }?.asString ?: "audio/*"
                        val len = item.get("data")?.takeIf { it.isJsonPrimitive }?.asString?.length ?: 0
                        parts.add("[Audio result: $mime, $len base64 chars]")
                    }
                    "resource" -> {
                        val resource = item.get("resource")?.takeIf { it.isJsonObject }?.asJsonObject
                        if (resource != null) {
                            val uri = resource.get("uri")?.takeIf { it.isJsonPrimitive }?.asString
                            val text = resource.get("text")?.takeIf { it.isJsonPrimitive }?.asString
                            when {
                                text != null && !uri.isNullOrEmpty() -> parts.add("[Resource: $uri]\n$text")
                                text != null -> parts.add(text)
                                else -> parts.add(sortedJson(resource))
                            }
                        }
                    }
                    "resource_link" -> {
                        val uri = item.get("uri")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
                        val name = item.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: uri
                        parts.add("[$name]($uri)")
                    }
                    else -> parts.add(sortedJson(item))
                }
            }

            val joined = parts.joinToString("\n\n").trim()
            return joined.ifEmpty() { "(Tool completed with no output)" }
        }

        private fun sortedJson(obj: JsonObject): String {
            val keys = obj.keySet().sorted()
            val builder = StringBuilder("{")
            keys.forEachIndexed { index, key ->
                if (index > 0) builder.append(',')
                builder.append("\"").append(key).append("\":").append(obj.get(key).toString())
            }
            builder.append('}')
            return builder.toString()
        }
    }

    // MARK: - Display Info

    /**
     * iOS `displayInfo(forExposedToolName:)` parity: resolve an exposed
     * (namespaced) tool name back to (serverName?, rawToolName) for pill
     * labels. Falls back to stripping the `mcp_<8hex>__` prefix when the
     * route table has no entry (e.g. after a process restart).
     */
    fun displayInfo(forExposedToolName: String): Pair<String?, String> {
        toolRoutes[forExposedToolName]?.let { return it.serverName to it.rawToolName }
        if (forExposedToolName.startsWith("mcp_")) {
            val separatorIndex = forExposedToolName.indexOf("__")
            if (separatorIndex >= 0) {
                val prefixPart = forExposedToolName.substring(0, separatorIndex)
                if (prefixPart.length == 12) { // "mcp_" (4) + 8 hex chars
                    val raw = forExposedToolName.substring(separatorIndex + 2)
                    return null to raw.ifEmpty() { forExposedToolName }
                }
            }
        }
        return null to forExposedToolName
    }

    // MARK: - Connection & Discovery

    /**
     * iOS `testConnection` parity: full reconnect + tool listing for one
     * snapshot. [bearerTokenOverride] lets the settings editor test an
     * unsaved token. Throws [McpClientException] on invalid URL / transport
     * failure; records the outcome in [connectionStates] either way.
     */
    suspend fun testConnection(
        snapshot: McpServerSnapshot,
        bearerTokenOverride: String? = null
    ): List<McpDiscoveredTool> {
        val endpointURL = snapshot.endpointURL
            ?: run {
                setState(snapshot.id, McpConnectionState.Failed(McpClientException.invalidEndpointUrl().message))
                throw McpClientException.invalidEndpointUrl()
            }

        setState(snapshot.id, McpConnectionState.Connecting)
        disconnectInternal(snapshot.id, preserveState = true)

        val resolvedToken = if (bearerTokenOverride != null) {
            bearerTokenOverride.trim().takeIf { it.isNotEmpty() }
        } else {
            secretStore.get(SecretStore.mcpAccount(snapshot.id))?.trim()?.takeIf { it.isNotEmpty() }
        }

        return try {
            val session = connect(endpointURL, resolvedToken, snapshot.allowSelfSignedTLS)
            val tools = fetchAllTools(session.client, endpointURL, session.sessionId, resolvedToken)

            sessionLock.withLock {
                activeSessions[snapshot.id] = ActiveSession(
                    client = session.client,
                    endpointURLString = endpointURL.toString(),
                    allowSelfSignedTLS = snapshot.allowSelfSignedTLS,
                    tokenFingerprint = tokenFingerprint(resolvedToken),
                    sessionId = session.sessionId
                )
            }
            _discoveredTools.value = _discoveredTools.value + (snapshot.id to tools)
            setState(snapshot.id, McpConnectionState.Connected(tools.size))
            tools
        } catch (e: Exception) {
            val message = e.message ?: "Connection failed"
            setState(snapshot.id, McpConnectionState.Failed(message))
            throw e
        }
    }

    suspend fun disconnect(serverID: String) = disconnectInternal(serverID, preserveState = false)

    suspend fun disconnectAll() {
        val ids = sessionLock.withLock { activeSessions.keys.toList() }
        ids.forEach { disconnectInternal(it, preserveState = false) }
    }

    private suspend fun disconnectInternal(serverID: String, preserveState: Boolean) {
        sessionLock.withLock { activeSessions.remove(serverID) }
        if (!preserveState) {
            setState(serverID, McpConnectionState.Disconnected)
            _discoveredTools.value = _discoveredTools.value - serverID
            sessionLock.withLock {
                toolRoutes = toolRoutes.filterValues { it.serverID != serverID }
            }
        }
    }

    // MARK: - OpenAI Tool Definitions

    /**
     * iOS `prepareOpenAITools` parity: for every enabled server, ensure a
     * connection, then emit OpenAI `tools` entries for all tools not in the
     * server's disabled set, with collision-safe namespaced names and the
     * raw input schema passed through. Sessions for servers that vanished or
     * got disabled are disconnected. A failing server is skipped (logged via
     * its connection state), never fatal to the turn.
     */
    suspend fun prepareOpenAITools(servers: List<McpServerSnapshot>): List<JsonObject> {
        val enabledServers = servers.filter { it.isEnabled }
        val enabledIDs = enabledServers.map { it.id }.toSet()

        for (activeID in sessionLock.withLock { activeSessions.keys.toList() }) {
            if (!enabledIDs.contains(activeID)) disconnectInternal(activeID, preserveState = false)
        }

        val openAITools = mutableListOf<JsonObject>()
        val updatedRoutes = mutableMapOf<String, McpToolRoute>()

        for (server in enabledServers) {
            if (server.endpointURL == null) continue

            val tools = try {
                ensureConnectedAndListTools(server)
            } catch (e: Exception) {
                continue // state already recorded by ensureConnectedAndListTools
            }

            for (tool in tools) {
                if (server.disabledToolNames.contains(tool.name)) continue

                var exposed = exposedToolName(server.id, tool.name)
                if (updatedRoutes.containsKey(exposed)) {
                    var suffix = 2
                    while (updatedRoutes.containsKey("${exposed.take(60)}_$suffix")) {
                        suffix += 1
                    }
                    exposed = "${exposed.take(60)}_$suffix"
                }

                updatedRoutes[exposed] = McpToolRoute(
                    serverID = server.id,
                    serverName = server.name.ifBlank { "MCP Server" },
                    rawToolName = tool.name,
                    exposedToolName = exposed
                )

                val functionDef = JsonObject().apply {
                    addProperty("name", exposed)
                    add("parameters", tool.parametersObject(gson))
                    val desc = tool.description?.trim()
                    val title = tool.title?.trim()
                    when {
                        !desc.isNullOrEmpty() -> addProperty("description", desc)
                        !title.isNullOrEmpty() -> addProperty("description", title)
                    }
                }
                openAITools.add(
                    JsonObject().apply {
                        addProperty("type", "function")
                        add("function", functionDef)
                    }
                )
            }
        }

        sessionLock.withLock { toolRoutes = updatedRoutes }
        return openAITools
    }

    // MARK: - Tool Execution

    /**
     * iOS `executeToolCall` parity: resolve the route, decode arguments, then
     * execute with one automatic reconnect retry when the cached session has
     * expired. Cancellation surfaces as an error result; never throws.
     */
    suspend fun executeToolCall(
        exposedName: String,
        argumentsJSON: String,
        enabledServers: List<McpServerSnapshot>
    ): McpToolExecutionResult {
        val startedAt = System.currentTimeMillis()

        val route = resolveRoute(exposedName, enabledServers)
        val server = route?.let { rid ->
            enabledServers.firstOrNull { it.id == rid.serverID && it.isEnabled }
        }
        if (route == null || server == null) {
            val info = displayInfo(exposedName)
            val duration = (System.currentTimeMillis() - startedAt).toInt()
            return McpToolExecutionResult(
                output = "Error: MCP tool '${info.second}' is unavailable or its server is disabled.",
                isError = true,
                serverName = info.first ?: "MCP",
                rawToolName = info.second,
                exposedToolName = exposedName,
                durationMs = duration
            )
        }

        val decodedArgs = try {
            decodeArguments(argumentsJSON)
        } catch (e: McpClientException) {
            val duration = (System.currentTimeMillis() - startedAt).toInt()
            return McpToolExecutionResult(
                output = "Error: Invalid JSON arguments for '${route.rawToolName}': ${e.message}",
                isError = true,
                serverName = route.serverName,
                rawToolName = route.rawToolName,
                exposedToolName = exposedName,
                durationMs = duration
            )
        }

        // One automatic reconnect attempt if the HTTP/SSE session expired.
        for (attempt in 0..1) {
            try {
                val session = ensureActiveClient(server, forceReconnect = attempt > 0)
                val params = JsonObject().apply {
                    addProperty("name", route.rawToolName)
                    if (decodedArgs != null) add("arguments", decodedArgs)
                }
                val result = rpcRequest(
                    client = session.client,
                    endpointURL = server.endpointURL!!,
                    sessionId = session.sessionId,
                    bearerToken = secretStore.get(SecretStore.mcpAccount(server.id)),
                    method = "tools/call",
                    params = params
                )
                val output = serializeToolContent(result.getAsJsonArray("content"))
                val isError = result.get("isError")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false
                val duration = maxOf(1, (System.currentTimeMillis() - startedAt).toInt())
                return McpToolExecutionResult(
                    output = output,
                    isError = isError,
                    serverName = route.serverName,
                    rawToolName = route.rawToolName,
                    exposedToolName = exposedName,
                    durationMs = duration
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                val duration = (System.currentTimeMillis() - startedAt).toInt()
                return McpToolExecutionResult(
                    output = "Tool call cancelled.",
                    isError = true,
                    serverName = route.serverName,
                    rawToolName = route.rawToolName,
                    exposedToolName = exposedName,
                    durationMs = duration
                )
            } catch (e: Exception) {
                if (attempt == 0) {
                    disconnectInternal(server.id, preserveState = true)
                    continue
                }
                val duration = maxOf(1, (System.currentTimeMillis() - startedAt).toInt())
                setState(server.id, McpConnectionState.Failed(e.message ?: "Tool call failed"))
                return McpToolExecutionResult(
                    output = "Error calling MCP tool '${route.rawToolName}': ${e.message}",
                    isError = true,
                    serverName = route.serverName,
                    rawToolName = route.rawToolName,
                    exposedToolName = exposedName,
                    durationMs = duration
                )
            }
        }

        val duration = (System.currentTimeMillis() - startedAt).toInt()
        return McpToolExecutionResult(
            output = "Error calling MCP tool '${route.rawToolName}'.",
            isError = true,
            serverName = route.serverName,
            rawToolName = route.rawToolName,
            exposedToolName = exposedName,
            durationMs = duration
        )
    }

    // MARK: - Internal Helpers

    private data class ConnectedSession(
        val client: OkHttpClient,
        val sessionId: String?
    )

    /**
     * Full connect handshake: `initialize` → capture `Mcp-Session-Id` →
     * `notifications/initialized` (202). Returns the live client + session id.
     */
    private suspend fun connect(
        endpointURL: Uri,
        bearerToken: String?,
        allowSelfSignedTLS: Boolean
    ): ConnectedSession {
        val client = buildHttpClient(endpointURL, bearerToken, allowSelfSignedTLS)

        val initParams = JsonObject().apply {
            addProperty("protocolVersion", "2025-11-25")
            add(
                "capabilities",
                JsonObject().apply {
                    add("tools", JsonObject().apply { addProperty("listChanged", false) })
                }
            )
            add(
                "clientInfo",
                JsonObject().apply {
                    addProperty("name", CLIENT_NAME)
                    addProperty("version", CLIENT_VERSION)
                }
            )
        }

        // initialize: needs the response headers to pick up the session id,
        // so it goes through the raw path rather than rpcRequest.
        val initResponse = executePost(client, endpointURL, bearerToken, null, buildRequestEnvelope("initialize", initParams))
        val sessionId = initResponse.response.header(SESSION_HEADER)
        // Parse the result so a JSON-RPC error in the handshake throws here.
        parseRpcResult(initResponse)

        // notifications/initialized: fire-and-forget, expects 202.
        runCatching {
            executeNotification(client, endpointURL, bearerToken, sessionId, "notifications/initialized")
        }

        return ConnectedSession(client = client, sessionId = sessionId)
    }

    private suspend fun fetchAllTools(
        client: OkHttpClient,
        endpointURL: Uri,
        sessionId: String?,
        bearerToken: String?
    ): List<McpDiscoveredTool> {
        val collected = mutableListOf<JsonObject>()
        var cursor: String? = null
        var pageCount = 0

        do {
            val params = JsonObject().apply {
                if (!cursor.isNullOrEmpty()) addProperty("cursor", cursor)
            }
            val result = rpcRequest(client, endpointURL, sessionId, bearerToken, "tools/list", params)
            result.getAsJsonArray("tools")?.forEach { element ->
                if (element.isJsonObject) collected.add(element.asJsonObject)
            }
            val next = result.get("nextCursor")?.takeIf { it.isJsonPrimitive }?.asString
            cursor = next?.takeIf { it.isNotEmpty() }
            pageCount += 1
        } while (cursor != null && pageCount < MAX_TOOL_LIST_PAGES)

        return collected.map { tool ->
            McpDiscoveredTool(
                serverID = "", // filled by caller context; see ensureConnectedAndListTools
                serverName = "",
                name = tool.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: "",
                title = tool.get("title")?.takeIf { it.isJsonPrimitive }?.asString,
                description = tool.get("description")?.takeIf { it.isJsonPrimitive }?.asString,
                inputSchemaJson = tool.get("inputSchema")?.takeIf { it.isJsonObject }?.toString()
                    ?: """{"type":"object","properties":{}}"""
            )
        }
    }

    private suspend fun ensureConnectedAndListTools(server: McpServerSnapshot): List<McpDiscoveredTool> {
        val endpointURL = server.endpointURL ?: throw McpClientException.invalidEndpointUrl()

        val token = secretStore.get(SecretStore.mcpAccount(server.id))?.trim()?.takeIf { it.isNotEmpty() }
        val fingerprint = tokenFingerprint(token)

        val existing = sessionLock.withLock { activeSessions[server.id] }
        if (existing != null &&
            existing.endpointURLString == endpointURL.toString() &&
            existing.allowSelfSignedTLS == server.allowSelfSignedTLS &&
            existing.tokenFingerprint == fingerprint
        ) {
            _discoveredTools.value[server.id]?.let { return it }
        }

        val tools = testConnection(server, bearerTokenOverride = token)
        // Stamp server identity onto the discovered tools (iOS parity: the
        // snapshot's display name, defaulting to "MCP Server").
        val displayServerName = server.name.trim().ifEmpty { "MCP Server" }
        val stamped = tools.map { it.copy(serverID = server.id, serverName = displayServerName) }
        _discoveredTools.value = _discoveredTools.value + (server.id to stamped)
        return stamped
    }

    private suspend fun ensureActiveClient(
        server: McpServerSnapshot,
        forceReconnect: Boolean
    ): ActiveSession {
        val endpointURL = server.endpointURL ?: throw McpClientException.invalidEndpointUrl()

        val token = secretStore.get(SecretStore.mcpAccount(server.id))?.trim()?.takeIf { it.isNotEmpty() }
        val fingerprint = tokenFingerprint(token)

        if (!forceReconnect) {
            sessionLock.withLock { activeSessions[server.id] }?.let { existing ->
                if (existing.endpointURLString == endpointURL.toString() &&
                    existing.allowSelfSignedTLS == server.allowSelfSignedTLS &&
                    existing.tokenFingerprint == fingerprint
                ) {
                    return existing
                }
            }
        }

        disconnectInternal(server.id, preserveState = true)
        setState(server.id, McpConnectionState.Connecting)
        val session = connect(endpointURL, token, server.allowSelfSignedTLS)
        val active = ActiveSession(
            client = session.client,
            endpointURLString = endpointURL.toString(),
            allowSelfSignedTLS = server.allowSelfSignedTLS,
            tokenFingerprint = fingerprint,
            sessionId = session.sessionId
        )
        sessionLock.withLock { activeSessions[server.id] = active }
        val cachedCount = _discoveredTools.value[server.id]?.size ?: 0
        setState(server.id, McpConnectionState.Connected(cachedCount))
        return active
    }

    /**
     * iOS `resolveRoute` parity, three tiers: direct route table hit →
     * unambiguous raw-name match → scan discovered tools of enabled servers
     * (honouring the disabled set) and synthesize the route.
     */
    private suspend fun resolveRoute(name: String, enabledServers: List<McpServerSnapshot>): McpToolRoute? {
        sessionLock.withLock { toolRoutes[name] }?.let { return it }

        val matchingRoutes = sessionLock.withLock { toolRoutes.values.filter { it.rawToolName == name } }
        if (matchingRoutes.size == 1) return matchingRoutes.first()

        for (server in enabledServers.filter { it.isEnabled }) {
            val tools = _discoveredTools.value[server.id] ?: continue
            val match = tools.firstOrNull {
                !server.disabledToolNames.contains(it.name) &&
                    (exposedToolName(server.id, it.name) == name || it.name == name)
            } ?: continue
            return McpToolRoute(
                serverID = server.id,
                serverName = server.name.ifBlank { "MCP Server" },
                rawToolName = match.name,
                exposedToolName = exposedToolName(server.id, match.name)
            )
        }
        return null
    }

    // MARK: - Transport

    /**
     * One JSON-RPC request/response round trip. Handles both response shapes:
     * inline `application/json` and `text/event-stream` (the response is the
     * first `data:` frame carrying a matching JSON-RPC id).
     */
    private suspend fun rpcRequest(
        client: OkHttpClient,
        endpointURL: Uri,
        sessionId: String?,
        bearerToken: String?,
        method: String,
        params: JsonObject
    ): JsonObject {
        val envelope = buildRequestEnvelope(method, params)
        val response = executePost(client, endpointURL, bearerToken, sessionId, envelope)
        return parseRpcResult(response)
    }

    private fun buildRequestEnvelope(method: String, params: JsonObject?): JsonObject {
        val id = requestIds.incrementAndGet()
        return JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("id", id)
            addProperty("method", method)
            if (params != null) add("params", params)
        }
    }

    private class HttpResponse(val response: Response, val bodyText: String)

    private suspend fun executePost(
        client: OkHttpClient,
        endpointURL: Uri,
        bearerToken: String?,
        sessionId: String?,
        envelope: JsonObject
    ): HttpResponse = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val builder = Request.Builder()
            .url(endpointURL.toString())
            .post(gson.toJson(envelope).toRequestBody(JSON_MEDIA.toMediaType()))
            .header("Accept", "application/json, text/event-stream")
        bearerToken?.takeIf { it.isNotEmpty() }?.let { builder.header("Authorization", "Bearer $it") }
        sessionId?.takeIf { it.isNotEmpty() }?.let { builder.header(SESSION_HEADER, it) }

        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                val errorBody = runCatching { response.peekBody(4096).string() }.getOrDefault("")
                throw IOException(
                    "MCP server returned HTTP ${response.code}" +
                        if (errorBody.isNotBlank()) ": $errorBody" else ""
                )
            }
            val bodyText = response.peekBody(MAX_RESPONSE_BYTES).string()
            HttpResponse(response, bodyText)
        }
    }

    private suspend fun executeNotification(
        client: OkHttpClient,
        endpointURL: Uri,
        bearerToken: String?,
        sessionId: String?,
        method: String
    ) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val notification = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("method", method)
        }
        val builder = Request.Builder()
            .url(endpointURL.toString())
            .post(gson.toJson(notification).toRequestBody(JSON_MEDIA.toMediaType()))
            .header("Accept", "application/json, text/event-stream")
        bearerToken?.takeIf { it.isNotEmpty() }?.let { builder.header("Authorization", "Bearer $it") }
        sessionId?.takeIf { it.isNotEmpty() }?.let { builder.header(SESSION_HEADER, it) }

        client.newCall(builder.build()).execute().use { response ->
            // 202 Accepted (or any 2xx) with no body is the contract; drain.
            response.peekBody(1024)
            if (!response.isSuccessful) {
                throw IOException("MCP notification '$method' rejected with HTTP ${response.code}")
            }
        }
    }

    /**
     * Extract the JSON-RPC `result` object from a response body, whether the
     * body is inline JSON or an SSE stream. JSON-RPC `error` objects become
     * [IOException]s carrying the server message.
     */
    private fun parseRpcResult(response: HttpResponse): JsonObject {
        val contentType = response.response.header("Content-Type") ?: ""
        val payloadText = if (contentType.contains("text/event-stream", ignoreCase = true)) {
            extractSseData(response.bodyText)
        } else {
            response.bodyText
        }

        val payload = runCatching { gson.fromJson(payloadText, JsonObject::class.java) }.getOrNull()
            ?: throw IOException("MCP server sent an unparseable response")

        payload.get("error")?.takeIf { it.isJsonObject }?.let { error ->
            val message = error.asJsonObject.get("message")?.takeIf { it.isJsonPrimitive }?.asString
                ?: "Unknown JSON-RPC error"
            throw IOException("MCP error: $message")
        }

        return payload.get("result")?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw IOException("MCP response missing result")
    }

    /**
     * SSE frame extraction for RPC responses: concatenate `data:` payload
     * lines until the first frame that parses as a JSON object (skipping
     * notifications the server may have interleaved).
     */
    internal fun extractSseData(bodyText: String): String {
        var dataBuffer = StringBuilder()
        for (rawLine in bodyText.lineSequence()) {
            val line = rawLine.trimEnd('\r')
            when {
                line.startsWith("data:") -> {
                    dataBuffer.append(line.substring(5).trimStart())
                    if (dataBuffer.isEmpty()) continue
                    val candidate = dataBuffer.toString()
                    val parsed = runCatching { gson.fromJson(candidate, JsonObject::class.java) }.getOrNull()
                    if (parsed != null && parsed.has("jsonrpc")) {
                        return candidate
                    }
                    dataBuffer.setLength(0)
                }
                line.isEmpty() -> dataBuffer.setLength(0)
            }
        }
        return bodyText
    }

    // MARK: - HTTP Client Construction

    /**
     * iOS `makeSessionConfiguration` parity as an OkHttp client: no cache,
     * no proxy, 60 s request / 600 s call (resource) timeouts, Bearer header
     * when a token is present, and — for `allowSelfSignedTLS` https
     * endpoints — a scoped TrustManager registered in
     * [SelfSignedTrustRegistry]. Never touches the global SSL defaults.
     */
    private fun buildHttpClient(
        endpointURL: Uri,
        bearerToken: String?,
        allowSelfSignedTLS: Boolean
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .proxy(java.net.Proxy.NO_PROXY)
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(600, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)

        if (allowSelfSignedTLS && endpointURL.scheme?.lowercase(Locale.US) == "https") {
            SelfSignedTrustRegistry.registerTrustedEndpoint(endpointURL)
            val trustManager = SelfSignedTrustManager(SelfSignedTrustRegistry)
            builder.sslSocketFactory(
                trustManager.socketFactory,
                trustManager.trustManager
            )
        }

        bearerToken?.takeIf { it.isNotEmpty() }?.let { token ->
            builder.addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header("Authorization", "Bearer $token")
                        .build()
                )
            }
        }

        return builder.build()
    }

    private fun setState(serverID: String, state: McpConnectionState) {
        _connectionStates.value = _connectionStates.value + (serverID to state)
    }
}
