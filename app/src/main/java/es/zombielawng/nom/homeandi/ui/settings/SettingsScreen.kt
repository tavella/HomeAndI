package es.zombielawng.nom.homeandi.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import es.zombielawng.nom.homeandi.data.export.ExportFormat
import es.zombielawng.nom.homeandi.ui.components.ConnectionState
import es.zombielawng.nom.homeandi.ui.components.ConnectionStatusBadge
import es.zombielawng.nom.homeandi.util.PrivateAddressDetector

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    onOpenDeletedChats: () -> Unit = {},
    /** Phase 8.5: navigate to MCP servers settings. */
    onOpenMcpServers: () -> Unit = {},
    /** Phase 5.5: real first-run setup gate (iOS "Setup Connection" mode). */
    isInitialSetup: Boolean = false,
    onSetupComplete: () -> Unit = {}
) {
    val state by viewModel.uiState.collectAsState()
    val diagnosticsContext = androidx.compose.ui.platform.LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var expanded by remember { mutableStateOf(false) }
    var showApiKey by remember { mutableStateOf(false) }
    var modelToDelete by remember { mutableStateOf<String?>(null) }
    // Phase 5.1/5.4 dialog state.
    var showAddPresetDialog by remember { mutableStateOf(false) }
    var showSavePresetAlert by remember { mutableStateOf(false) }
    var presetNameInput by remember { mutableStateOf("") }
    var presetToDelete by remember { mutableStateOf<es.zombielawng.nom.homeandi.data.local.HostPresetEntity?>(null) }
    var editingPrompt by remember { mutableStateOf<es.zombielawng.nom.homeandi.data.local.PromptPresetEntity?>(null) }
    var showNewPromptDialog by remember { mutableStateOf(false) }
    var promptToDelete by remember { mutableStateOf<es.zombielawng.nom.homeandi.data.local.PromptPresetEntity?>(null) }
    var showResetPromptsConfirm by remember { mutableStateOf(false) }
    var showPromptLibraryMenu by remember { mutableStateOf(false) }

    LaunchedEffect(state.saveMessage) {
        state.saveMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearSaveMessage()
        }
    }

    // Phase 5.4: iOS-style transient "Saved" banner near the prompt library.
    LaunchedEffect(state.promptSaveMessage) {
        state.promptSaveMessage?.let {
            kotlinx.coroutines.delay(2_000)
            viewModel.clearPromptSaveMessage()
        }
    }

    // Phase 5.5: setup mode advances automatically once a connection succeeds.
    LaunchedEffect(state.connectionState, isInitialSetup) {
        if (isInitialSetup && state.connectionState is ConnectionState.Connected) {
            onSetupComplete()
        }
    }

    // Phase 4.5: export/import feedback shares the snackbar lane.
    LaunchedEffect(state.dataActionMessage) {
        state.dataActionMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearDataActionMessage()
        }
    }

    // Phase 4.5: SAF launchers for the JSON export/import bridge.
    val exportLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.CreateDocument(
            ExportFormat.MIME_TYPE
        )
    ) { uri ->
        if (uri != null) {
            val fileName = "${ExportFormat.FILE_NAME_PREFIX}-" +
                    java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                        .format(java.util.Date()) + ".json"
            viewModel.exportConversations(uri, fileName)
        }
    }
    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importConversations(uri)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (isInitialSetup) "Setup Connection" else "Server & Model Settings") },
                navigationIcon = {
                    if (!isInitialSetup) {
                        IconButton(onClick = onBack) {
                            Icon(imageVector = Icons.Rounded.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
                actions = {
                    if (isInitialSetup) {
                        TextButton(onClick = {
                            viewModel.skipInitialSetup()
                            onSetupComplete()
                        }) {
                            Text("Skip")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .consumeWindowInsets(paddingValues)
                .imePadding()
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Appearance Section
            Text(text = "Appearance", style = MaterialTheme.typography.titleMedium)
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = "Theme Mode", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = when(state.themeMode) {
                                    "light" -> "Always Light"
                                    "dark" -> "Always Dark"
                                    "warm_navy" -> "Warm Navy"
                                    else -> "Follow System"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }

                        Row {
                            IconButton(onClick = { viewModel.updateThemeMode("light") }) {
                                Icon(
                                    imageVector = Icons.Rounded.LightMode,
                                    contentDescription = "Light Mode",
                                    tint = if (state.themeMode == "light") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                )
                            }
                            IconButton(onClick = { viewModel.updateThemeMode("dark") }) {
                                Icon(
                                    imageVector = Icons.Rounded.DarkMode,
                                    contentDescription = "Dark Mode",
                                    tint = if (state.themeMode == "dark") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                )
                            }
                            IconButton(onClick = { viewModel.updateThemeMode("warm_navy") }) {
                                Icon(
                                    imageVector = Icons.Rounded.Palette,
                                    contentDescription = "Warm Navy Mode",
                                    tint = if (state.themeMode == "warm_navy") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                )
                            }
                            IconButton(onClick = { viewModel.updateThemeMode("system") }) {
                                Icon(
                                    imageVector = Icons.Rounded.Contrast,
                                    contentDescription = "System Mode",
                                    tint = if (state.themeMode == "system") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                )
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            Text(text = "Show Conversation Previews", style = MaterialTheme.typography.bodyLarge)
                            Text(text = "Display screenshots in session slideout", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                        }
                        Switch(
                            checked = state.isScreenshotsEnabled,
                            onCheckedChange = { viewModel.updateScreenshotsEnabled(it) }
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            Text(text = "Enable Web Search Tool", style = MaterialTheme.typography.bodyLarge)
                            Text(text = "Allows local LLMs to perform client-side web searches", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                        }
                        Switch(
                            checked = state.isWebSearchEnabled,
                            onCheckedChange = { viewModel.updateWebSearchEnabled(it) }
                        )
                    }
                }
            }

            // Phase 4.4/4.5: Data section — trash + export/import bridge
            Text(text = "Data", style = MaterialTheme.typography.titleMedium)
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenDeletedChats() }
                            .padding(vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RestoreFromTrash,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = "Deleted Chats", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = "Recover chats deleted in the last 30 days",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.outline
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                    // Phase 8.5: MCP servers settings entry point.
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenMcpServers() }
                            .padding(vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SettingsRemote,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = "MCP Servers", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = "Connect remote & local Streamable HTTP MCP tool servers",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.outline
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val fileName = "${ExportFormat.FILE_NAME_PREFIX}-" +
                                        java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                                            .format(java.util.Date()) + ".json"
                                exportLauncher.launch(fileName)
                            }
                            .padding(vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.UploadFile,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = "Export Conversations", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = "Save all chats to a JSON file",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { importLauncher.launch(arrayOf(ExportFormat.MIME_TYPE, "text/*")) }
                            .padding(vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = "Import Conversations", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = "Merge chats from a JSON export file",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                }
            }


            // Connection Status Section
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Connection Status",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val connectionState = state.connectionState
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        ConnectionStatusBadge(state = connectionState)

                        Button(
                            onClick = { viewModel.testConnection() },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
                        ) {
                            Icon(imageVector = Icons.Rounded.NetworkCheck, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Test Ping")
                        }
                    }

                    if (connectionState is ConnectionState.Error) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = connectionState.message,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }

            // Host & Port Settings
            Text(text = "HomeAndI Server Connection", style = MaterialTheme.typography.titleMedium)

            OutlinedTextField(
                value = state.host,
                onValueChange = { viewModel.updateHost(it) },
                label = { Text("Hostname / IP Address") },
                placeholder = { Text("10.0.2.2 or 192.168.1.100") },
                leadingIcon = { Icon(Icons.Rounded.Dns, contentDescription = null) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )

            // Phase 5.2: port + scheme selector (iOS ServerConnectionSettings parity;
            // DynamicUrlInterceptor already consumes the scheme per request).
            // Scheme picker uses an AlertDialog rather than ExposedDropdownMenuBox:
            // the material3 1.2.x dropdown's menuAnchor() click wiring does not
            // open on Android 17 devices (verified on Pixel 10 Pro Fold).
            var schemePickerOpen by remember { mutableStateOf(false) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                OutlinedTextField(
                    value = state.port,
                    onValueChange = { viewModel.updatePort(it) },
                    label = { Text("Port Number") },
                    placeholder = { Text("8000") },
                    leadingIcon = { Icon(Icons.Rounded.Numbers, contentDescription = null) },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )

                OutlinedTextField(
                    value = state.scheme,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Scheme") },
                    trailingIcon = {
                        IconButton(onClick = { schemePickerOpen = true }) {
                            Icon(
                                imageVector = Icons.Rounded.ArrowDropDown,
                                contentDescription = "Choose scheme"
                            )
                        }
                    },
                    modifier = Modifier
                        .weight(0.6f)
                        .clickable { schemePickerOpen = true },
                    singleLine = true
                )
            }

            if (schemePickerOpen) {
                AlertDialog(
                    onDismissRequest = { schemePickerOpen = false },
                    title = { Text("Scheme") },
                    text = {
                        Column {
                            listOf("http", "https").forEach { option ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            viewModel.updateScheme(option)
                                            schemePickerOpen = false
                                        }
                                        .padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = state.scheme == option,
                                        onClick = {
                                            viewModel.updateScheme(option)
                                            schemePickerOpen = false
                                        }
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Text(option)
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { schemePickerOpen = false }) {
                            Text("Done")
                        }
                    }
                )
            }

            OutlinedTextField(
                value = state.apiKey,
                onValueChange = { viewModel.updateApiKey(it) },
                label = { Text("API Key") },
                placeholder = { Text("Optional - for servers that require a key") },
                leadingIcon = { Icon(Icons.Rounded.Key, contentDescription = null) },
                trailingIcon = {
                    IconButton(onClick = { showApiKey = !showApiKey }) {
                        Icon(
                            imageVector = if (showApiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (showApiKey) "Hide API key" else "Show API key"
                        )
                    }
                },
                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )

            // Phase 1.4: over cleartext HTTP the Bearer token is suppressed
            // for non-private hosts — warn the user instead of failing silently.
            if (state.apiKey.isNotBlank() &&
                !PrivateAddressDetector.isPrivateOrLocalAddress(state.host)
            ) {
                Spacer(modifier = Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Cleartext HTTP to a non-private host: the API key will not be sent with requests.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }



            Button(
                onClick = { viewModel.saveSettings() },
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium
            ) {
                Icon(imageVector = Icons.Rounded.Save, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (isInitialSetup) "Connect" else "Save Server Configuration")
            }

            // Phase 5.1: Saved Presets card (iOS HostPresetsView parity).
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = "Saved Presets", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Fast switching between VPN, local, or cloud hosts",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        TextButton(onClick = { showAddPresetDialog = true }) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Add", style = MaterialTheme.typography.labelLarge)
                        }
                        TextButton(onClick = { showSavePresetAlert = true }) {
                            Icon(Icons.Rounded.BookmarkAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Save Current", style = MaterialTheme.typography.labelLarge)
                        }
                    }

                    if (state.hostPresets.isEmpty()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "No saved presets. You can save Tailscale VPN IPs or local host connections for quick switching.",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.outline
                        )
                    } else {
                        state.hostPresets.forEach { preset ->
                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !state.isApplyingPreset) {
                                        viewModel.applyHostPreset(preset)
                                    }
                                    .padding(vertical = 8.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = preset.name,
                                            style = MaterialTheme.typography.bodyLarge,
                                            maxLines = 1
                                        )
                                        if (state.isActiveHostPreset(preset)) {
                                            Spacer(modifier = Modifier.width(6.dp))
                                            AssistChip(
                                                onClick = {},
                                                label = { Text("Active", style = MaterialTheme.typography.labelSmall) },
                                                leadingIcon = {
                                                    Icon(
                                                        Icons.Rounded.CheckCircle,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(14.dp),
                                                        tint = MaterialTheme.colorScheme.primary
                                                    )
                                                },
                                                colors = AssistChipDefaults.assistChipColors(
                                                    containerColor = MaterialTheme.colorScheme.primaryContainer
                                                )
                                            )
                                        }
                                        if (preset.keyRef != null) {
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Icon(
                                                imageVector = Icons.Rounded.Key,
                                                contentDescription = "API key stored encrypted",
                                                modifier = Modifier.size(14.dp),
                                                tint = MaterialTheme.colorScheme.outline
                                            )
                                        }
                                    }
                                    Text(
                                        text = "${preset.host}:${preset.port}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.outline
                                    )
                                }
                                if (state.isApplyingPreset) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                }
                                IconButton(onClick = { presetToDelete = preset }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Delete,
                                        contentDescription = "Delete preset ${preset.name}",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = "Model Management", style = MaterialTheme.typography.titleMedium)
                    if (state.availableModels.isNotEmpty()) {
                        // Phase 6.4: iOS "N discovered • M in memory" header subtitle.
                        Text(
                            text = "${state.availableModels.size} discovered • " +
                                    "${state.availableModels.count { it.isLoaded }} in memory",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
                if (state.connectionState is ConnectionState.Testing) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    TextButton(
                        onClick = { viewModel.fetchModels() },
                        // Phase 6.4: global action lock while a load/unload/delete runs.
                        enabled = !state.isModelActionLoading
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Fetch Models", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            // Server Model Management
            if (state.availableModels.isNotEmpty()) {
                // Phase 6.4: search filter (iOS parity — field only when >3 models).
                val modelQuery = state.modelSearchQuery.trim().lowercase()
                val visibleModels = if (modelQuery.isEmpty()) {
                    state.availableModels
                } else {
                    state.availableModels.filter {
                        (it.displayName ?: it.id).lowercase().contains(modelQuery) ||
                                it.id.lowercase().contains(modelQuery)
                    }
                }
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        if (state.availableModels.size > 3) {
                            OutlinedTextField(
                                value = state.modelSearchQuery,
                                onValueChange = { viewModel.updateModelSearchQuery(it) },
                                placeholder = { Text("Search models...", style = MaterialTheme.typography.labelMedium) },
                                singleLine = true,
                                trailingIcon = {
                                    if (state.modelSearchQuery.isNotEmpty()) {
                                        IconButton(onClick = { viewModel.updateModelSearchQuery("") }) {
                                            Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                            )
                        }

                        // Header
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Model ID", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1.6f))
                            Text("Status", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(0.9f))
                            Text("Action", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1.1f))
                            Text("Config", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(0.7f))
                            Text("Delete", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(0.7f))
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                        visibleModels.forEach { model ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = model.displayName ?: model.id,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier
                                        .weight(1.6f)
                                        // Phase 6.2: tapping the row opens the settings sheet.
                                        .clickable { viewModel.openModelSettings(model) },
                                    maxLines = 1
                                )
                                
                                val isLoaded = model.isLoaded
                                Text(
                                    text = if (isLoaded) "LOADED" else "Idle",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isLoaded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                    modifier = Modifier.weight(0.9f)
                                )

                                Box(modifier = Modifier.weight(1.1f)) {
                                    if (isLoaded) {
                                        val instanceId = model.loadedInstances?.firstOrNull()?.id ?: model.id
                                        TextButton(
                                            onClick = { viewModel.unloadModel(instanceId) },
                                            contentPadding = PaddingValues(0.dp),
                                            enabled = !state.isModelActionLoading
                                        ) {
                                            Text("Unload", color = MaterialTheme.colorScheme.error)
                                        }
                                    } else {
                                        TextButton(
                                            onClick = { viewModel.loadModel(model.id) },
                                            contentPadding = PaddingValues(0.dp),
                                            enabled = !state.isModelActionLoading
                                        ) {
                                            Text("Load")
                                        }
                                    }
                                }

                                // Phase 6.2: settings sheet entry point.
                                IconButton(
                                    onClick = { viewModel.openModelSettings(model) },
                                    modifier = Modifier.weight(0.7f),
                                    enabled = !state.isModelActionLoading
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Tune,
                                        contentDescription = "Configure ${model.displayName ?: model.id}",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }

                                IconButton(
                                    onClick = { modelToDelete = model.id },
                                    modifier = Modifier.weight(0.7f),
                                    enabled = !state.isModelActionLoading
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Delete,
                                        contentDescription = "Delete Model",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }

            val connectionState = state.connectionState
            if (state.availableModels.isEmpty() && connectionState is ConnectionState.Error) {
                Text(
                    text = "⚠️ Error: ${connectionState.message}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            // Phase 5.4: System Prompt library (iOS SystemPromptSettingsView parity).
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = "System Prompts", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "${state.promptPresets.size} preset persona(s) configured",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
                if (state.promptSaveMessage != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = state.promptSaveMessage!!,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                TextButton(onClick = { showNewPromptDialog = true }) {
                    Icon(Icons.Rounded.AddCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("New Prompt", style = MaterialTheme.typography.labelLarge)
                }
                Box {
                    IconButton(onClick = { showPromptLibraryMenu = true }) {
                        Icon(Icons.Rounded.MoreVert, contentDescription = "Prompt library options")
                    }
                    DropdownMenu(
                        expanded = showPromptLibraryMenu,
                        onDismissRequest = { showPromptLibraryMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Reset All Prompts to Default") },
                            leadingIcon = { Icon(Icons.Rounded.Undo, contentDescription = null) },
                            onClick = {
                                showPromptLibraryMenu = false
                                showResetPromptsConfirm = true
                            }
                        )
                    }
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    state.promptPresets.forEach { preset ->
                        val isActive = preset.id == state.activePromptPresetId
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.selectActivePromptPreset(preset.id) }
                                .padding(horizontal = 8.dp, vertical = 10.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = preset.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 1
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    if (isActive) {
                                        AssistChip(
                                            onClick = {},
                                            label = { Text("Active", style = MaterialTheme.typography.labelSmall) },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Rounded.CheckCircle,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(14.dp),
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                            },
                                            colors = AssistChipDefaults.assistChipColors(
                                                containerColor = MaterialTheme.colorScheme.primaryContainer
                                            )
                                        )
                                    } else if (preset.isBuiltIn) {
                                        AssistChip(
                                            onClick = {},
                                            label = { Text("Built-in", style = MaterialTheme.typography.labelSmall) },
                                            colors = AssistChipDefaults.assistChipColors(
                                                containerColor = MaterialTheme.colorScheme.surface
                                            )
                                        )
                                    }
                                }
                                Text(
                                    text = preset.instructions,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.outline,
                                    maxLines = 2,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = { editingPrompt = preset }) {
                                Icon(
                                    imageVector = Icons.Rounded.Edit,
                                    contentDescription = "Edit ${preset.name}",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        HorizontalDivider()
                    }
                    if (state.promptPresets.isEmpty()) {
                        Text(
                            text = "No personas configured. Tap \"New Prompt\" to create one, " +
                                    "or use the menu to reset the built-in set.",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }
            }

            // Phase 5.6: App Diagnostics & System (iOS GeneralSettingsView rows).
            // The iCloud sync panel is replaced by local-storage status (plan D1).
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(text = "App Diagnostics & System", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    val appVersion = remember(diagnosticsContext) {
                        runCatching {
                            diagnosticsContext.packageManager
                                .getPackageInfo(diagnosticsContext.packageName, 0).versionName
                        }.getOrNull() ?: "unknown"
                    }
                    DiagnosticRow("Device", android.os.Build.MODEL)
                    DiagnosticRow("Android Version", android.os.Build.VERSION.RELEASE)
                    DiagnosticRow("App Version", appVersion)
                    DiagnosticRow("Engine Mode", "Local-First & Private")
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(
                            imageVector = Icons.Rounded.PhonelinkLock,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "All chats, presets and prompts are stored locally on this device. " +
                                    "API keys are encrypted with a hardware-backed Keystore key. " +
                                    "No cloud sync — use Export/Import to move data.",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    // Model Action Progress Modal
    if (state.isModelActionLoading) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { }, // Prevent dismissal during critical model actions
            properties = androidx.compose.ui.window.DialogProperties(
                dismissOnBackPress = false,
                dismissOnClickOutside = false
            )
        ) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 8.dp
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    CircularProgressIndicator()
                    Text(
                        text = state.modelActionMessage ?: "Processing...",
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
            }
        }
    }
    // Second chance model deletion confirmation modal
    if (modelToDelete != null) {
        AlertDialog(
            onDismissRequest = { modelToDelete = null },
            title = { Text("Delete Model") },
            text = { Text("Are you sure you want to delete this model from the local server? This action is permanent and cannot be undone.") },
            confirmButton = {
                Button(
                    onClick = {
                        modelToDelete?.let { viewModel.deleteModel(it) }
                        modelToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { modelToDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // ---------- Phase 5.1: host preset dialogs ----------

    if (showAddPresetDialog) {
        var presetNewName by remember { mutableStateOf("") }
        var presetNewHost by remember { mutableStateOf("") }
        var presetNewPort by remember { mutableStateOf("8000") }
        var presetNewKey by remember { mutableStateOf("") }
        var presetNewKeyVisible by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showAddPresetDialog = false },
            title = { Text("New Host Preset") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = presetNewName,
                        onValueChange = { presetNewName = it },
                        label = { Text("Preset Name") },
                        placeholder = { Text("e.g. Home Server") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = presetNewHost,
                        onValueChange = { presetNewHost = it },
                        label = { Text("Hostname or Tailscale IP") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = presetNewPort,
                        onValueChange = { presetNewPort = it },
                        label = { Text("Port") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = presetNewKey,
                        onValueChange = { presetNewKey = it },
                        label = { Text("API Key (Optional)") },
                        singleLine = true,
                        visualTransformation = if (presetNewKeyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            IconButton(onClick = { presetNewKeyVisible = !presetNewKeyVisible }) {
                                Icon(
                                    imageVector = if (presetNewKeyVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = if (presetNewKeyVisible) "Hide API key" else "Show API key"
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.addHostPreset(presetNewName, presetNewHost, presetNewPort, presetNewKey)
                        showAddPresetDialog = false
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddPresetDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // iOS "New Connection Preset" alert: names the CURRENT connection fields.
    if (showSavePresetAlert) {
        AlertDialog(
            onDismissRequest = {
                showSavePresetAlert = false
                presetNameInput = ""
            },
            title = { Text("New Connection Preset") },
            text = {
                Column {
                    Text("Enter a friendly name for this connection preset.")
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = presetNameInput,
                        onValueChange = { presetNameInput = it },
                        label = { Text("Preset Name (e.g. Home Server)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.saveCurrentAsPreset(presetNameInput)
                        presetNameInput = ""
                        showSavePresetAlert = false
                    },
                    enabled = presetNameInput.isNotBlank()
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    presetNameInput = ""
                    showSavePresetAlert = false
                }) {
                    Text("Cancel")
                }
            }
        )
    }

    presetToDelete?.let { preset ->
        AlertDialog(
            onDismissRequest = { presetToDelete = null },
            title = { Text("Delete Preset") },
            text = { Text("Delete the connection preset \"${preset.name}\"? Its stored API key will be removed from secure storage.") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteHostPreset(preset)
                        presetToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { presetToDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // ---------- Phase 5.4: prompt library dialogs ----------

    val promptDialogOpen = editingPrompt != null || showNewPromptDialog
    if (promptDialogOpen) {
        val target = editingPrompt
        var dialogName by remember(target) { mutableStateOf(target?.name ?: "") }
        var dialogInstructions by remember(target) { mutableStateOf(target?.instructions ?: "") }
        val canSave = dialogName.isNotBlank() && dialogInstructions.isNotBlank()
        AlertDialog(
            onDismissRequest = {
                editingPrompt = null
                showNewPromptDialog = false
            },
            title = { Text(if (target == null) "New Prompt" else "Edit Prompt") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = dialogName,
                        onValueChange = { dialogName = it },
                        label = { Text("Prompt Name (e.g. Code Reviewer)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = dialogInstructions,
                        onValueChange = { dialogInstructions = it },
                        label = { Text("Instructions") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "${dialogInstructions.length} characters",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                        Text(
                            text = "${dialogInstructions.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.size} words",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.savePromptPreset(target?.id, dialogName, dialogInstructions)
                        editingPrompt = null
                        showNewPromptDialog = false
                    },
                    enabled = canSave
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                Row {
                    // iOS parity: delete only exists for custom (non-built-in) prompts.
                    if (target != null && !target.isBuiltIn) {
                        TextButton(
                            onClick = {
                                promptToDelete = target
                                editingPrompt = null
                                showNewPromptDialog = false
                            }
                        ) {
                            Text("Delete", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    TextButton(onClick = {
                        editingPrompt = null
                        showNewPromptDialog = false
                    }) {
                        Text("Cancel")
                    }
                }
            }
        )
    }

    promptToDelete?.let { preset ->
        AlertDialog(
            onDismissRequest = { promptToDelete = null },
            title = { Text("Delete Prompt") },
            text = { Text("Delete the persona \"${preset.name}\"? Chats using it fall back to their legacy prompt.") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deletePromptPreset(preset)
                        promptToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { promptToDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showResetPromptsConfirm) {
        AlertDialog(
            onDismissRequest = { showResetPromptsConfirm = false },
            title = { Text("Reset All Prompts to Default") },
            text = { Text("This removes every persona — including custom ones — and restores the five built-in presets. Chats referencing a deleted persona keep working via their legacy prompt.") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.resetPromptPresets()
                        showResetPromptsConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Reset")
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetPromptsConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Phase 6.2: per-model settings sheet (Profiles / Basic / Advanced tabs).
    if (state.configuringModel != null) {
        ModelSettingsSheet(viewModel = viewModel)
    }
}

/** Phase 5.6: label/value row inside the diagnostics card. */
@Composable
private fun DiagnosticRow(label: String, value: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge
        )
    }
}
