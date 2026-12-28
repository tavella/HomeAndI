package es.zombielawng.nom.homeandi.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import es.zombielawng.nom.homeandi.data.local.McpServerEntity
import es.zombielawng.nom.homeandi.data.mcp.*
import kotlinx.coroutines.launch

/**
 * Phase 8.5: MCP servers settings screen (iOS MCPServersSettingsView parity).
 * Lists configured servers with connection status badges, enable toggles,
 * discovered tools with per-tool enable/disable, and add/edit dialogs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun McpServersScreen(
    viewModel: McpServersViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var showAddDialog by remember { mutableStateOf(false) }
    var serverToEdit by remember { mutableStateOf<McpServerEntity?>(null) }
    var expandedToolListServerIDs by remember { mutableStateOf(setOf<String>()) }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("MCP Servers") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { showAddDialog = true }) {
                        Icon(Icons.Rounded.Add, contentDescription = "Add MCP Server")
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (state.servers.isEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Text(
                        text = "No MCP servers configured. Add your remote or local Streamable HTTP MCP endpoint (e.g., https://mcp.local:8443/mcp) to give local models access to external MCP tools.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            } else {
                state.servers.forEach { server ->
                    McpServerRow(
                        server = server,
                        connectionState = state.connectionStates[server.id] ?: McpConnectionState.Disconnected,
                        discoveredTools = state.discoveredTools[server.id] ?: emptyList(),
                        isToolsExpanded = expandedToolListServerIDs.contains(server.id),
                        onToggleExpanded = {
                            expandedToolListServerIDs = if (expandedToolListServerIDs.contains(server.id)) {
                                expandedToolListServerIDs - server.id
                            } else {
                                expandedToolListServerIDs + server.id
                            }
                        },
                        onToggleEnabled = { enabled ->
                            scope.launch {
                                viewModel.setServerEnabled(server.id, enabled)
                            }
                        },
                        onTestConnection = {
                            scope.launch {
                                viewModel.testConnection(server)
                                if ((state.discoveredTools[server.id] ?: emptyList()).isNotEmpty()) {
                                    expandedToolListServerIDs = expandedToolListServerIDs + server.id
                                }
                            }
                        },
                        onEdit = { serverToEdit = server },
                        onDelete = {
                            scope.launch {
                                viewModel.deleteServer(server.id)
                            }
                        },
                        onToggleTool = { toolName, enabled ->
                            scope.launch {
                                viewModel.setToolEnabled(server.id, toolName, enabled)
                            }
                        },
                        onEnableAllTools = {
                            scope.launch {
                                viewModel.enableAllTools(server.id)
                            }
                        },
                        onDisableAllTools = {
                            scope.launch {
                                viewModel.disableAllTools(server.id)
                            }
                        }
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        McpServerEditorDialog(
            serverToEdit = null,
            onDismiss = { showAddDialog = false },
            onSave = { entity, bearerToken ->
                scope.launch {
                    viewModel.saveServer(entity, bearerToken)
                    showAddDialog = false
                }
            }
        )
    }

    serverToEdit?.let { server ->
        McpServerEditorDialog(
            serverToEdit = server,
            onDismiss = { serverToEdit = null },
            onSave = { entity, bearerToken ->
                scope.launch {
                    viewModel.saveServer(entity, bearerToken)
                    serverToEdit = null
                }
            }
        )
    }

    // Show error messages as snackbars.
    LaunchedEffect(state.errorMessage) {
        state.errorMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearError()
        }
    }
}

@Composable
private fun McpServerRow(
    server: McpServerEntity,
    connectionState: McpConnectionState,
    discoveredTools: List<McpDiscoveredTool>,
    isToolsExpanded: Boolean,
    onToggleExpanded: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onTestConnection: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onToggleTool: (String, Boolean) -> Unit,
    onEnableAllTools: () -> Unit,
    onDisableAllTools: () -> Unit
) {
    val disabledToolNames = McpDisabledTools.decode(server.disabledToolNamesJson)
    val enabledToolCount = discoveredTools.count { !disabledToolNames.contains(it.name) }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Header row: Name, Badges, Enable Toggle
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = server.name.ifBlank { "MCP Server" },
                            style = MaterialTheme.typography.titleSmall
                        )
                        if (server.allowSelfSigned) {
                            Spacer(modifier = Modifier.width(6.dp))
                            AssistChip(
                                onClick = {},
                                label = { Text("Self-Signed TLS", style = MaterialTheme.typography.labelSmall) },
                                leadingIcon = {
                                    Icon(
                                        Icons.Rounded.Warning,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                colors = AssistChipDefaults.assistChipColors(
                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer
                                )
                            )
                        }
                    }
                    Text(
                        text = server.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = server.enabled,
                    onCheckedChange = onToggleEnabled
                )
            }

            // Connection status & action buttons row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ConnectionStatusBadge(state = connectionState, isEnabled = server.enabled)

                Spacer(modifier = Modifier.weight(1f))

                IconButton(onClick = onTestConnection, enabled = connectionState !is McpConnectionState.Connecting) {
                    if (connectionState is McpConnectionState.Connecting) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Bolt, contentDescription = "Test Connection")
                    }
                }

                IconButton(onClick = onEdit) {
                    Icon(Icons.Rounded.Settings, contentDescription = "Edit ${server.name}")
                }

                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Rounded.Delete,
                        contentDescription = "Delete ${server.name}",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }

            if (connectionState is McpConnectionState.Failed) {
                Text(
                    text = connectionState.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            // Discovered Tools collapsible list
            if (discoveredTools.isNotEmpty()) {
                HorizontalDivider()

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleExpanded() }
                ) {
                    Icon(
                        imageVector = if (isToolsExpanded) Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Discovered Tools ($enabledToolCount/${discoveredTools.size} enabled)",
                        style = MaterialTheme.typography.labelLarge
                    )

                    if (isToolsExpanded) {
                        Spacer(modifier = Modifier.weight(1f))
                        TextButton(onClick = onEnableAllTools) {
                            Text("Enable All", style = MaterialTheme.typography.labelSmall)
                        }
                        Text("•", style = MaterialTheme.typography.labelSmall)
                        TextButton(onClick = onDisableAllTools) {
                            Text("Disable All", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                if (isToolsExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        discoveredTools.forEach { tool ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = tool.name,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    tool.description?.let { desc ->
                                        if (desc.isNotEmpty()) {
                                            Text(
                                                text = desc,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2
                                            )
                                        }
                                    }
                                }
                                Switch(
                                    checked = !disabledToolNames.contains(tool.name),
                                    onCheckedChange = { enabled -> onToggleTool(tool.name, enabled) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionStatusBadge(state: McpConnectionState, isEnabled: Boolean) {
    when (state) {
        is McpConnectionState.Disconnected -> {
            AssistChip(
                onClick = {},
                label = { Text(if (isEnabled) "Not Connected" else "Disabled", style = MaterialTheme.typography.labelSmall) },
                leadingIcon = {
                    Icon(
                        if (isEnabled) Icons.Rounded.Circle else Icons.Rounded.Pause,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
        }
        is McpConnectionState.Connecting -> {
            AssistChip(
                onClick = {},
                label = { Text("Connecting...", style = MaterialTheme.typography.labelSmall) },
                leadingIcon = {
                    Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer
                )
            )
        }
        is McpConnectionState.Connected -> {
            AssistChip(
                onClick = {},
                label = {
                    Text(
                        "Connected • ${state.toolCount} tool${if (state.toolCount == 1) "" else "s"}",
                        style = MaterialTheme.typography.labelSmall
                    )
                },
                leadingIcon = {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            )
        }
        is McpConnectionState.Failed -> {
            AssistChip(
                onClick = {},
                label = { Text("Connection Failed", style = MaterialTheme.typography.labelSmall) },
                leadingIcon = {
                    Icon(Icons.Rounded.Error, contentDescription = null, modifier = Modifier.size(16.dp))
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                )
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun McpServerEditorDialog(
    serverToEdit: McpServerEntity?,
    onDismiss: () -> Unit,
    onSave: (McpServerEntity, String?) -> Unit
) {
    val viewModel: McpServersViewModel = androidx.compose.ui.platform.LocalContext.current
        .let { context ->
            es.zombielawng.nom.homeandi.ui.settings.McpServersViewModel.create(
                context.applicationContext as es.zombielawng.nom.homeandi.HomeAndIApplication
            )
        }

    var nameInput by remember { mutableStateOf(serverToEdit?.name ?: "") }
    var endpointURLInput by remember { mutableStateOf(serverToEdit?.url ?: "") }
    var bearerTokenInput by remember { mutableStateOf("") }
    var isTokenVisible by remember { mutableStateOf(false) }
    var isEnabled by remember { mutableStateOf(serverToEdit?.enabled ?: true) }
    var allowSelfSignedTLS by remember { mutableStateOf(serverToEdit?.allowSelfSigned ?: false) }
    var disabledToolNames by remember { mutableStateOf(McpDisabledTools.decode(serverToEdit?.disabledToolNamesJson)) }

    var isTesting by remember { mutableStateOf(false) }
    var testStatusMessage by remember { mutableStateOf<String?>(null) }
    var testDidFail by remember { mutableStateOf(false) }
    var discoveredTools by remember { mutableStateOf<List<McpDiscoveredTool>>(emptyList()) }
    var saveErrorMessage by remember { mutableStateOf<String?>(null) }

    val scope = rememberCoroutineScope()

    // Load existing bearer token when editing.
    LaunchedEffect(serverToEdit?.id) {
        serverToEdit?.let { server ->
            bearerTokenInput = viewModel.getBearerToken(server.id) ?: ""
            discoveredTools = viewModel.getDiscoveredTools(server.id)
        }
    }

    val isEndpointValid = remember(endpointURLInput) {
        val trimmed = endpointURLInput.trim()
        if (trimmed.isEmpty()) false
        else {
            val uri = android.net.Uri.parse(trimmed)
            val scheme = uri.scheme?.lowercase()
            (scheme == "http" || scheme == "https") && !uri.host.isNullOrEmpty()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (serverToEdit == null) "Add MCP Server" else "Edit MCP Server") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text("Name (e.g. Remote Storage MCP)") },
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = endpointURLInput,
                    onValueChange = { endpointURLInput = it },
                    label = { Text("Endpoint URL (e.g. http://192.168.1.50:8442/mcp)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = bearerTokenInput,
                        onValueChange = { bearerTokenInput = it },
                        label = { Text("Bearer Token (Saved in Keystore)") },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        visualTransformation = if (isTokenVisible) VisualTransformation.None else PasswordVisualTransformation()
                    )
                    IconButton(onClick = { isTokenVisible = !isTokenVisible }) {
                        Icon(
                            if (isTokenVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (isTokenVisible) "Hide Bearer token" else "Show Bearer token"
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Enable Server", modifier = Modifier.weight(1f))
                    Switch(checked = isEnabled, onCheckedChange = { isEnabled = it })
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Allow Self-Signed TLS")
                        Text(
                            text = "Trust self-signed HTTPS certificates for this endpoint (e.g. port 8443).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = allowSelfSignedTLS, onCheckedChange = { allowSelfSignedTLS = it })
                }

                HorizontalDivider()

                // Connection test section
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = isEndpointValid && !isTesting) {
                            scope.launch {
                                isTesting = true
                                testStatusMessage = null
                                testDidFail = false

                                val snapshot = McpServerSnapshot(
                                    id = serverToEdit?.id ?: java.util.UUID.randomUUID().toString(),
                                    name = nameInput.trim().ifEmpty { "MCP Server" },
                                    endpointURLString = endpointURLInput.trim(),
                                    isEnabled = isEnabled,
                                    allowSelfSignedTLS = allowSelfSignedTLS,
                                    disabledToolNames = disabledToolNames
                                )

                                try {
                                    val tools = viewModel.testConnectionWithOverride(
                                        snapshot,
                                        bearerTokenInput.trim().takeIf { it.isNotEmpty() }
                                    )
                                    discoveredTools = tools
                                    testDidFail = false
                                    testStatusMessage = "Connected! Discovered ${tools.size} tool${if (tools.size == 1) "" else "s"}."
                                } catch (e: Exception) {
                                    testDidFail = true
                                    testStatusMessage = "Connection failed: ${e.message}"
                                }

                                isTesting = false
                            }
                        }
                        .padding(vertical = 8.dp)
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Testing Connection...")
                    } else {
                        Icon(Icons.Rounded.Bolt, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Test Connection")
                    }
                }

                testStatusMessage?.let { status ->
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (testDidFail) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                }

                saveErrorMessage?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                // Discovered tools section (after successful test)
                if (discoveredTools.isNotEmpty()) {
                    HorizontalDivider()

                    val enabledCount = discoveredTools.count { !disabledToolNames.contains(it.name) }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "$enabledCount of ${discoveredTools.size} tools enabled",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { disabledToolNames = emptySet() }) {
                            Text("Enable All", style = MaterialTheme.typography.labelSmall)
                        }
                        TextButton(onClick = { disabledToolNames = discoveredTools.map { it.name }.toSet() }) {
                            Text("Disable All", style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    discoveredTools.forEach { tool ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(tool.name, style = MaterialTheme.typography.bodyMedium)
                                tool.description?.let { desc ->
                                    if (desc.isNotEmpty()) {
                                        Text(
                                            text = desc,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2
                                        )
                                    }
                                }
                            }
                            Switch(
                                checked = !disabledToolNames.contains(tool.name),
                                onCheckedChange = { enabled ->
                                    disabledToolNames = if (enabled) {
                                        disabledToolNames - tool.name
                                    } else {
                                        disabledToolNames + tool.name
                                    }
                                }
                            )
                        }
                    }

                    Text(
                        text = "Disable tools you do not need to conserve your local LLM's context window.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmedName = nameInput.trim().ifEmpty { "MCP Server" }
                    val trimmedURL = endpointURLInput.trim()
                    val trimmedToken = bearerTokenInput.trim().takeIf { it.isNotEmpty() }

                    val entity = McpServerEntity(
                        id = serverToEdit?.id ?: java.util.UUID.randomUUID().toString(),
                        name = trimmedName,
                        url = trimmedURL,
                        bearerKeyRef = if (trimmedToken != null) "mcp.${serverToEdit?.id ?: ""}" else null,
                        allowSelfSigned = allowSelfSignedTLS,
                        enabled = isEnabled,
                        disabledToolNamesJson = McpDisabledTools.encode(disabledToolNames),
                        createdAt = serverToEdit?.createdAt ?: System.currentTimeMillis()
                    )

                    onSave(entity, trimmedToken)
                },
                enabled = isEndpointValid
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}