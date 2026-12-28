package es.zombielawng.nom.homeandi.ui.chat

import androidx.compose.ui.graphics.toArgb

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import es.zombielawng.nom.homeandi.ui.components.ChatBubble
import es.zombielawng.nom.homeandi.ui.components.SessionInspectorSheet
import es.zombielawng.nom.homeandi.ui.components.ToolCallStatusPill
import es.zombielawng.nom.homeandi.ui.components.toToolCallPillState
import es.zombielawng.nom.homeandi.ui.components.TypingIndicator
import es.zombielawng.nom.homeandi.ui.components.SessionDrawerContent
import es.zombielawng.nom.homeandi.data.local.ChatMessageEntity
import es.zombielawng.nom.homeandi.util.splitThinking
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.layout.ContentScale
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.core.content.FileProvider
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import android.Manifest
import android.os.Build
import android.net.Uri
import androidx.compose.ui.draw.clip
import java.io.File
import java.util.UUID
import coil.compose.AsyncImage
import es.zombielawng.nom.homeandi.ui.components.AttachmentViewer
import es.zombielawng.nom.homeandi.data.AttachmentRecord
import es.zombielawng.nom.homeandi.data.remote.ModelData
import es.zombielawng.nom.homeandi.util.DiagnosticDataProcessor
import es.zombielawng.nom.homeandi.util.DocumentTextExtractor
import es.zombielawng.nom.homeandi.util.ImageUtils
import android.widget.Toast
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    onOpenSettings: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    var inputTextFieldValue by remember { mutableStateOf(TextFieldValue("")) }
    var showAttachmentDialog by remember { mutableStateOf(false) }
    var showNewSessionModelDialog by remember { mutableStateOf(false) }
    var showSwitchModelDialog by remember { mutableStateOf(false) }
    // Phase 5.4: per-chat persona switcher (iOS SystemPromptSwitcherSheetView parity).
    var showPersonaDialog by remember { mutableStateOf(false) }
    // Session inspector (iOS ChatInspectorView parity).
    var showInspector by remember { mutableStateOf(false) }
    val promptPresets by viewModel.promptPresets.collectAsState()

    // Scroll direction tracking
    var previousIndex by remember { mutableStateOf(listState.firstVisibleItemIndex) }
    var previousScrollOffset by remember { mutableStateOf(listState.firstVisibleItemScrollOffset) }

    // Phase 4.3: jump-to-message from a search result — scroll to the matched
    // bubble, flash it for 2 s, then clear the target.
    val jumpTargetId = state.jumpToMessageId
    LaunchedEffect(jumpTargetId) {
        if (jumpTargetId != null) {
            val index = state.messages.indexOfFirst { it.id == jumpTargetId }
            if (index >= 0) {
                listState.animateScrollToItem(index)
            }
            kotlinx.coroutines.delay(2000)
            viewModel.clearJumpToMessage()
        }
    }

    // Launchers for attachments
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
        onResult = { uri ->
            uri?.let { picked ->
                scope.launch {
                    // Phase 3 fix: copy the photo into app-private storage off the
                    // main thread. Picker URIs only carry a temporary read grant;
                    // once it is lost (reinstall, restore) neither thumbnails nor
                    // the wire pipeline can read them any more.
                    val record = withContext(Dispatchers.IO) {
                        ImageUtils.persistPickedImage(context, picked)
                    }
                    if (record != null) {
                        viewModel.addAttachment(record)
                    } else {
                        viewModel.reportAttachmentError("Could not read the selected photo.")
                    }
                }
            }
        }
    )

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
        onResult = { uri ->
            uri?.let { picked ->
                scope.launch {
                    // Phase 3.3: 50 MB cap + text/PDF extraction off the main thread.
                    val result = withContext(Dispatchers.IO) {
                        DocumentTextExtractor.attachFromUri(context, picked)
                    }
                    result.onSuccess { record -> viewModel.addAttachment(record) }
                        .onFailure { e -> viewModel.reportAttachmentError(e.message ?: "Could not attach file.") }
                }
            }
        }
    )

    var cameraImageUri by remember { mutableStateOf<Uri?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
        onResult = { success ->
            if (success) {
                cameraImageUri?.let { uri ->
                    val file = File(uri.path ?: "")
                    viewModel.addAttachment(
                        AttachmentRecord(
                            path = uri.toString(),
                            type = AttachmentRecord.TYPE_IMAGE,
                            fileName = if (file.exists()) file.name else "camera_${UUID.randomUUID()}.jpg",
                            sizeBytes = if (file.exists()) file.length() else 0
                        )
                    )
                }
            }
        }
    )

    fun launchCamera() {
        val file = File(context.getExternalFilesDir(null), "Images")
        if (!file.exists()) file.mkdirs()
        val imageFile = File(file, "camera_${UUID.randomUUID()}.jpg")
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            imageFile
        )
        cameraImageUri = uri
        cameraLauncher.launch(uri)
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { isGranted ->
            if (isGranted) {
                launchCamera()
            }
        }
    )

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { /* No-op */ }
    )

    fun checkAndLaunchCamera() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // Notification permission request for Android 13+
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val view = androidx.compose.ui.platform.LocalView.current
    val currentThemeBackground = MaterialTheme.colorScheme.background
    LaunchedEffect(state.messages.size, state.isGenerating) {
        if (state.isScreenshotsEnabled && state.messages.isNotEmpty() && !state.isGenerating) {
            kotlinx.coroutines.delay(800)
            if (view.width > 0 && view.height > 0) {
                try {
                    val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
                    val canvas = android.graphics.Canvas(bitmap)
                    canvas.drawColor(currentThemeBackground.toArgb())
                    view.draw(canvas)
                    val thumbnail = android.graphics.Bitmap.createScaledBitmap(bitmap, 90, 120, true)
                    val file = java.io.File(context.filesDir, "screenshot_${state.activeSession?.id}.png")
                    java.io.FileOutputStream(file).use { out ->
                        thumbnail.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, out)
                    }
                    state.activeSession?.id?.let { sessionId ->
                        viewModel.updateSessionScreenshot(sessionId, file.absolutePath)
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    // Scroll to bottom when messages update or generation starts. The
    // generation row renders exactly one extra item while ANY session is
    // generating (streaming bubble, typing dots or the other-session note).
    // Index-aligned scrolling stops at the TOP of the last item, so when the
    // new message is taller than the viewport (e.g. the Done swap replacing a
    // long live bubble) keep scrolling until its realized bottom is visible.
    LaunchedEffect(state.messages.size, state.isAnySessionGenerating) {
        val totalItems = state.messages.size + (if (state.isAnySessionGenerating) 1 else 0)
        if (totalItems > 0) {
            listState.scrollToItem(totalItems - 1)
            // Let the last item measure before draining the scroll range.
            kotlinx.coroutines.delay(50)
            var scrolled = 1f
            while (scrolled > 0f) {
                scrolled = listState.scrollBy(20_000f)
            }
        }
    }

    // Follow the live bubble while tokens stream in. The streaming item grows
    // taller than the viewport, so index-aligned scrolling only reaches its
    // top edge — keep scrolling until the realized bottom (the newest token)
    // is visible. Only pins while already near the bottom, so scrolling up to
    // read history is never fought.
    LaunchedEffect(state.streamingContent.length, state.streamingReasoning.length) {
        if (state.streamingSessionId == null || !state.isAnySessionGenerating) return@LaunchedEffect
        val info = listState.layoutInfo
        val lastIndex = info.totalItemsCount - 1
        val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: return@LaunchedEffect
        if (lastIndex < 0 || lastVisible < lastIndex) return@LaunchedEffect
        listState.scrollToItem(lastIndex)
        var scrolled = 1f
        while (scrolled > 0f) {
            scrolled = listState.scrollBy(20_000f)
        }
    }

    // Dismiss keyboard only on upward scroll (dragging finger down)
    LaunchedEffect(listState) {
        snapshotFlow { Pair(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset) }
            .collect { (currentIndex, currentOffset) ->
                val isScrollingUpwards = if (currentIndex < previousIndex) {
                    true
                } else if (currentIndex == previousIndex) {
                    currentOffset < previousScrollOffset
                } else {
                    false
                }

                if (isScrollingUpwards && listState.isScrollInProgress) {
                    keyboardController?.hide()
                    focusManager.clearFocus()
                }

                previousIndex = currentIndex
                previousScrollOffset = currentOffset
            }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            SessionDrawerContent(
                sessions = state.sessions,
                activeSessionId = state.activeSession?.id,
                isScreenshotsEnabled = state.isScreenshotsEnabled,
                searchQuery = state.searchQuery,
                searchResults = state.searchResults,
                isSearching = state.isSearching,
                onSearchQueryChange = viewModel::updateSearchQuery,
                onSelectSession = { id ->
                    viewModel.selectSession(id)
                    scope.launch { drawerState.close() }
                },
                onSelectSearchResult = { result ->
                    // Phase 4.3: open the session and jump to the matched message.
                    viewModel.selectSession(result.sessionId)
                    viewModel.jumpToMessage(result.matchedMessageId)
                    scope.launch { drawerState.close() }
                },
                onNewSession = {
                    viewModel.createNewSession()
                    scope.launch { drawerState.close() }
                },
                onDeleteSession = { id ->
                    viewModel.deleteSession(id)
                },
                onRenameSession = { id, title ->
                    viewModel.renameSession(id, title)
                },
                onOpenSettings = {
                    scope.launch { drawerState.close() }
                    onOpenSettings()
                }
            )
        }
    ) {
        Scaffold(
            topBar = {
                var isEditingName by remember { mutableStateOf(false) }
                var editedName by remember(state.activeSession?.title) {
                    mutableStateOf(state.activeSession?.title ?: "")
                }

                TopAppBar(
                    title = {
                        Column {
                            if (isEditingName) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth().padding(end = 8.dp)
                                ) {
                                    androidx.compose.foundation.text.BasicTextField(
                                        value = editedName,
                                        onValueChange = { editedName = it },
                                        textStyle = MaterialTheme.typography.titleLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                                        singleLine = true,
                                        modifier = Modifier
                                            .weight(1f)
                                            .background(
                                                MaterialTheme.colorScheme.surfaceVariant,
                                                RoundedCornerShape(4.dp)
                                            )
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                        cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    IconButton(
                                        onClick = { 
                                            state.activeSession?.id?.let { sessionId ->
                                                if (editedName.isNotBlank()) {
                                                    viewModel.renameSession(sessionId, editedName)
                                                }
                                            }
                                            isEditingName = false
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = "Save Title",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = { 
                                            editedName = state.activeSession?.title ?: ""
                                            isEditingName = false 
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Cancel Editing",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            } else {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth().padding(end = 8.dp)
                                ) {
                                    Text(
                                        text = state.activeSession?.title ?: "HomeAndI",
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.titleLarge,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    IconButton(
                                        onClick = { isEditingName = true },
                                        modifier = Modifier.size(24.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Edit,
                                            contentDescription = "Rename Chat",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.clickable {
                                    viewModel.fetchLoadedModels()
                                    showSwitchModelDialog = true
                                },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Model: ${state.activeSession?.modelName ?: "Default"}",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    Icons.Rounded.SwapHoriz,
                                    contentDescription = "Switch Model",
                                    modifier = Modifier.size(12.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            // Phase 5.4: persona chip — opens the per-chat switcher.
                            Row(
                                modifier = Modifier
                                    .padding(start = 12.dp)
                                    .clickable { showPersonaDialog = true },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val personaName = state.activeSession?.systemPromptPresetId
                                    ?.let { id -> promptPresets.find { it.id == id }?.name }
                                    ?: "Default"
                                Text(
                                    text = "Persona: $personaName",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    Icons.Rounded.Psychology,
                                    contentDescription = "Switch Persona",
                                    modifier = Modifier.size(12.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(imageVector = Icons.Rounded.Menu, contentDescription = "Menu")
                        }
                    },
                    actions = {
                        IconButton(onClick = { 
                            viewModel.fetchLoadedModels()
                            showNewSessionModelDialog = true 
                        }) {
                            Icon(imageVector = Icons.Rounded.Add, contentDescription = "New Session")
                        }
                        IconButton(onClick = {
                            viewModel.fetchLoadedModels()
                            showInspector = true
                        }) {
                            Icon(imageVector = Icons.Rounded.Info, contentDescription = "Session Inspector")
                        }
                        IconButton(onClick = onOpenSettings) {
                            Icon(imageVector = Icons.Rounded.Settings, contentDescription = "Settings")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
            }
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .consumeWindowInsets(paddingValues)
                    .imePadding()
            ) {
                // Error Alert Banner
                state.errorMessage?.let { errorText ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = errorText,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { viewModel.clearError() }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Dismiss Error",
                                    tint = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }

                // Chat Messages List
                Box(modifier = Modifier.weight(1f)) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        // Starter prompts on a fresh chat (iOS ChatDetailView parity).
                        if (state.messages.isEmpty()) {
                            item(key = "starter_prompts") {
                                StarterPrompts(
                                    onPrompt = { prompt -> viewModel.sendMessage(prompt) }
                                )
                            }
                        }

                        items(state.messages, key = { it.id }) { message ->
                            // Phase 8.7: render role=tool messages as pills (iOS parity).
                            if (message.role.lowercase() == "tool") {
                                ToolCallStatusPill(
                                    state = message.toToolCallPillState(),
                                    modifier = Modifier.padding(vertical = 2.dp)
                                )
                            } else {
                                ChatBubble(
                                    message = message,
                                    highlight = message.id == state.jumpToMessageId,
                                    onAttachmentClick = { viewModel.openAttachment(it) },
                                    onRegenerate = { viewModel.regenerate(message.id) }
                                )
                            }
                        }

                        if (state.isAnySessionGenerating) {
                            item(key = "generation_indicator") {
                                val isStreamingThisSession = state.streamingSessionId != null &&
                                    state.streamingSessionId == state.activeSession?.id
                                val hasStreamedText = state.streamingContent.isNotEmpty() ||
                                    state.streamingReasoning.isNotEmpty()

                                // Phase 8.7: active tool call pill (iOS parity).
                                state.activeToolCallStatus?.let { activeTool ->
                                    ToolCallStatusPill(
                                        state = activeTool.toToolCallPillState(),
                                        modifier = Modifier.padding(vertical = 2.dp)
                                    )
                                }

                                when {
                                    isStreamingThisSession && hasStreamedText -> {
                                        // Live bubble: split inline <think>/<thought>
                                        // blocks out of the body so they render in the
                                        // Thinking section too (phase 2.6).
                                        val split = remember(state.streamingContent) {
                                            splitThinking(state.streamingContent)
                                        }
                                        val combinedReasoning = listOfNotNull(
                                            state.streamingReasoning.takeIf { it.isNotBlank() },
                                            split.thinking?.takeIf { it.isNotBlank() }
                                        ).joinToString("\n")
                                        val streamingTimestamp = remember { System.currentTimeMillis() }
                                        ChatBubble(
                                            message = ChatMessageEntity(
                                                id = "streaming_${state.streamingSessionId}",
                                                sessionId = state.activeSession?.id ?: "",
                                                role = "assistant",
                                                content = split.body,
                                                timestamp = streamingTimestamp
                                            ),
                                            reasoning = combinedReasoning,
                                            isStreaming = true
                                        )
                                        // Phase 7.3: live web-search status under the
                                        // streaming bubble (iOS parity).
                                        if (state.isSearchingWeb) {
                                            Row(
                                                modifier = Modifier.padding(
                                                    start = 52.dp,
                                                    top = 2.dp
                                                ),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Language,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(13.dp)
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    text = state.webSearchStatus
                                                        ?: "Searching web...",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                    }

                                    state.activeSession?.id == state.generatingSessionId -> {
                                        // Active session, waiting for the first token:
                                        // assistant avatar + typing dots (+ context line).
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 4.dp, horizontal = 12.dp),
                                            verticalAlignment = Alignment.Top
                                        ) {
                                            Surface(
                                                modifier = Modifier
                                                    .size(32.dp)
                                                    .clip(RoundedCornerShape(16.dp)),
                                                color = MaterialTheme.colorScheme.secondaryContainer
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Android,
                                                    contentDescription = "Assistant Icon",
                                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                                    modifier = Modifier.padding(6.dp)
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Column {
                                                TypingIndicator()
                                                if (state.isSearchingWeb) {
                                                    // Phase 7.3: live web-search status
                                                    // (iOS ChatDetailView parity).
                                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                                        Icon(
                                                            imageVector = Icons.Rounded.Language,
                                                            contentDescription = null,
                                                            tint = MaterialTheme.colorScheme.primary,
                                                            modifier = Modifier.size(13.dp)
                                                        )
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                        Text(
                                                            text = state.webSearchStatus
                                                                ?: "Searching web...",
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.primary
                                                        )
                                                    }
                                                } else {
                                                    val modelName = getCleanModelName(state.activeSession?.modelName)
                                                    val modelLine = if (state.isWebSearchActive && state.isWebSearchEnabled) {
                                                        "$modelName + online search"
                                                    } else {
                                                        modelName
                                                    }
                                                    Text(
                                                        text = "$modelLine is thinking...",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.padding(top = 4.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    else -> {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(16.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.Start
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(20.dp),
                                                strokeWidth = 2.dp
                                            )
                                            Spacer(modifier = Modifier.width(12.dp))
                                            Text(
                                                text = "Another conversation is processing. Please wait until it has finished or manually stop it.",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Top linear progress indicator for better visibility
                    if (state.isAnySessionGenerating) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.dp)
                                .align(Alignment.TopCenter),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = Color.Transparent
                        )
                    }
                }

                // Pending Attachment Thumbnails (images) / chips (documents)
                if (state.pendingAttachments.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(state.pendingAttachments) { record ->
                            Box {
                                if (record.isImage) {
                                    AsyncImage(
                                        model = record.path,
                                        contentDescription = "Pending Image Attachment",
                                        modifier = Modifier
                                            .size(60.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { viewModel.openAttachment(record) },
                                        contentScale = ContentScale.Crop
                                    )
                                } else {
                                    Surface(
                                        modifier = Modifier
                                            .height(60.dp)
                                            .widthIn(max = 160.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { viewModel.openAttachment(record) },
                                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                        border = androidx.compose.foundation.BorderStroke(
                                            1.dp, MaterialTheme.colorScheme.outlineVariant
                                        )
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 10.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Description,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = record.fileName,
                                                fontSize = 12.sp,
                                                maxLines = 2,
                                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                                IconButton(
                                    onClick = { viewModel.removeAttachment(record) },
                                    modifier = Modifier
                                        .size(20.dp)
                                        .align(Alignment.TopEnd)
                                        .background(MaterialTheme.colorScheme.error, RoundedCornerShape(10.dp))
                                ) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = "Remove",
                                        tint = MaterialTheme.colorScheme.onError,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Input Bar Area
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shadowElevation = 8.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 8.dp)
                            .fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Attachment Button (Phase 3.2: "N/5" image counter, iOS parity)
                        IconButton(onClick = { showAttachmentDialog = true }) {
                            val pendingImageCount = state.pendingAttachments.count { it.isImage }
                            BadgedBox(
                                badge = {
                                    if (pendingImageCount > 0) {
                                        Badge { Text("$pendingImageCount/${ChatViewModel.MAX_IMAGE_ATTACHMENTS}") }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AttachFile,
                                    contentDescription = "Add Multimodal Attachment",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }

                        // Web Search Toggle
                        if (state.isWebSearchEnabled) {
                            IconButton(onClick = { viewModel.toggleWebSearch() }) {
                                Icon(
                                    imageVector = Icons.Rounded.Language,
                                    contentDescription = "Web Search Tool",
                                    tint = if (state.isWebSearchActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                )
                            }
                        }

                        // Text Prompt Input
                        OutlinedTextField(
                            value = inputTextFieldValue,
                            onValueChange = { newValue ->
                                // Phase 3.4: the Android IME exposes no paste event, so
                                // approximate the iOS explicit paste action: when the field
                                // grows at its end, run the attachment heuristic on just
                                // the appended delta (typed keystrokes are single-char
                                // deltas and never trip it).
                                val previous = inputTextFieldValue.text
                                var attachedAsDocument = false
                                if (newValue.text.length > previous.length && newValue.text.startsWith(previous)) {
                                    val appended = newValue.text.substring(previous.length)
                                    if (DiagnosticDataProcessor.shouldAttachAsDocument(text = appended)) {
                                        viewModel.addPastedTextAttachment(appended)
                                        inputTextFieldValue = TextFieldValue("")
                                        Toast.makeText(context, "Large content attached as a document", Toast.LENGTH_SHORT).show()
                                        attachedAsDocument = true
                                    }
                                }
                                if (!attachedAsDocument) inputTextFieldValue = newValue
                            },
                            placeholder = { Text("How can HomeAndI help?") },
                            singleLine = false,
                            modifier = Modifier
                                .weight(1f)
                                .onPreviewKeyEvent { keyEvent ->
                                    val native = keyEvent.nativeKeyEvent
                                    val keyCode = native.keyCode
                                    // 66 = Enter, 160 = NumPad Enter, 10 = LineFeed
                                    val isEnter = (keyCode == 66 || keyCode == 160 || keyCode == 10)
                                    
                                    if (isEnter) {
                                        // Simulator-friendly modifier check (metaState bits + high level helpers)
                                        val hasModifier = native.isShiftPressed || native.isCtrlPressed || 
                                                         native.isAltPressed || native.isMetaPressed ||
                                                         (native.metaState and 0x1 != 0) || // Shift
                                                         (native.metaState and 0x1000 != 0)    // Ctrl
                                        
                                        if (keyEvent.type == KeyEventType.KeyDown) {
                                            if (hasModifier) {
                                                // Manual newline insertion at cursor
                                                val text = inputTextFieldValue.text
                                                val selection = inputTextFieldValue.selection
                                                val before = text.substring(0, selection.start)
                                                val after = text.substring(selection.end)
                                                inputTextFieldValue = inputTextFieldValue.copy(
                                                    text = "$before\n$after",
                                                    selection = TextRange(selection.start + 1)
                                                )
                                            } else {
                                                // Plain Enter -> Send
                                                if (!state.isAnySessionGenerating && (inputTextFieldValue.text.isNotBlank() || state.pendingAttachments.isNotEmpty())) {
                                                    viewModel.sendMessage(inputTextFieldValue.text)
                                                    inputTextFieldValue = TextFieldValue("")
                                                }
                                            }
                                        }
                                        // Consume both Down and Up events for Enter to prevent default behavior
                                        return@onPreviewKeyEvent true
                                    }
                                    false
                                },
                            keyboardOptions = KeyboardOptions(
                                imeAction = ImeAction.None,
                                keyboardType = KeyboardType.Text
                            ),
                            maxLines = 4,
                            shape = MaterialTheme.shapes.medium
                        )

                        Spacer(modifier = Modifier.width(8.dp))

                        // Send or Stop Button
                        if (state.isAnySessionGenerating) {
                            IconButton(
                                onClick = {
                                    state.activeSession?.id?.let { viewModel.stopGeneration(it) }
                                },
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                )
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Stop,
                                    contentDescription = "Stop Generating"
                                )
                            }
                        } else {
                            IconButton(
                                onClick = {
                                    viewModel.sendMessage(inputTextFieldValue.text)
                                    inputTextFieldValue = TextFieldValue("")
                                },
                                enabled = (inputTextFieldValue.text.isNotBlank() || state.pendingAttachments.isNotEmpty()),
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                    disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant
                                )
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Send,
                                    contentDescription = "Send Message"
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Attachment Options Dialog
    if (showAttachmentDialog) {
        AlertDialog(
            onDismissRequest = { showAttachmentDialog = false },
            title = { Text("Add Attachment") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Choose how you want to add an attachment:")
                    
                    Button(
                        onClick = {
                            checkAndLaunchCamera()
                            showAttachmentDialog = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
                    ) {
                        Icon(Icons.Rounded.PhotoCamera, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Take Photo")
                    }

                    Button(
                        onClick = {
                            photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            showAttachmentDialog = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
                    ) {
                        Icon(Icons.Rounded.Collections, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Select from Gallery")
                    }

                    Button(
                        onClick = {
                            // Phase 3.3: text-like formats, JSON and PDF (plan: .txt/.md/.json/source/.pdf).
                            filePickerLauncher.launch(arrayOf("text/*", "application/json", "application/pdf"))
                            showAttachmentDialog = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
                    ) {
                        Icon(Icons.Rounded.FilePresent, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Pick a File")
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showAttachmentDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Attachment Viewer Overlay
    val viewingRecord = state.viewingAttachment
    // The viewer is its own Dialog window; without this the chat composer's
    // IME stays visible on top and covers the viewer's zoom HUD.
    LaunchedEffect(viewingRecord) {
        if (viewingRecord != null) {
            keyboardController?.hide()
            focusManager.clearFocus()
        }
    }
    viewingRecord?.let { record ->
        AttachmentViewer(
            record = record,
            onDismiss = { viewModel.closeAttachment() }
        )
    }

    // Session inspector (iOS ChatInspectorView parity).
    if (showInspector) {
        state.activeSession?.let { session ->
            SessionInspectorSheet(
                session = session,
                messages = state.messages,
                loadedModels = state.loadedModels,
                availableModels = state.availableModels,
                onRename = { sessionId, newTitle -> viewModel.renameSession(sessionId, newTitle) },
                onDismiss = { showInspector = false }
            )
        }
    }

    // New Session Model Selection Dialog
    if (showNewSessionModelDialog) {
        ModelSelectionDialog(
            title = "Start New Chat",
            availableModels = state.availableModels,
            onModelSelected = { modelId ->
                viewModel.createNewSession(modelId = modelId)
                showNewSessionModelDialog = false
            },
            onLoadModel = { viewModel.loadModel(it) },
            onUnloadModel = { viewModel.unloadModel(it) },
            isModelActionLoading = state.isModelActionLoading,
            onDismiss = { showNewSessionModelDialog = false }
        )
    }

    // Mid-Conversation Model Switch Dialog
    if (showSwitchModelDialog) {
        ModelSelectionDialog(
            title = "Switch Model for this Chat",
            availableModels = state.availableModels,
            onModelSelected = { modelId ->
                state.activeSession?.id?.let { sessionId ->
                    viewModel.updateSessionModel(sessionId, modelId)
                }
                showSwitchModelDialog = false
            },
            onLoadModel = { viewModel.loadModel(it) },
            onUnloadModel = { viewModel.unloadModel(it) },
            isModelActionLoading = state.isModelActionLoading,
            onDismiss = { showSwitchModelDialog = false }
        )
    }

    // Phase 5.4: per-chat persona switcher (iOS SystemPromptSwitcherSheetView).
    if (showPersonaDialog) {
        PersonaSwitcherDialog(
            presets = promptPresets,
            selectedPresetId = state.activeSession?.systemPromptPresetId,
            onSelect = { presetId ->
                state.activeSession?.id?.let { sessionId ->
                    viewModel.setSessionPersona(sessionId, presetId)
                }
                showPersonaDialog = false
            },
            onDismiss = { showPersonaDialog = false }
        )
    }
}

/**
 * Phase 5.4: modal counterpart of iOS `SystemPromptSwitcherSheetView` —
 * pick the persona for THIS conversation. Selecting by preset id (not a
 * text snapshot as on iOS) keeps the chat in sync with later preset edits;
 * legacy sessions (null id) show no selection until one is chosen.
 * Deviation: no inline "New" prompt creation here — personas are created in
 * Settings → System Prompts.
 */
@Composable
fun PersonaSwitcherDialog(
    presets: List<es.zombielawng.nom.homeandi.data.local.PromptPresetEntity>,
    selectedPresetId: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var expandedPromptId by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("System Prompt") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Select the persona and behavior guidelines for this conversation.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.outline
                )
                Spacer(Modifier.height(8.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 400.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(presets, key = { it.id }) { preset ->
                        val isSelected = preset.id == selectedPresetId
                        val isExpanded = expandedPromptId == preset.id
                        Card(
                            onClick = { onSelect(preset.id) },
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                }
                            )
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = preset.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (preset.isBuiltIn) {
                                        Spacer(Modifier.width(6.dp))
                                        AssistChip(
                                            onClick = {},
                                            label = {
                                                Text("Built-in", style = MaterialTheme.typography.labelSmall)
                                            }
                                        )
                                    }
                                    if (isSelected) {
                                        Spacer(Modifier.width(6.dp))
                                        Icon(
                                            Icons.Rounded.CheckCircle,
                                            contentDescription = "Selected",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = preset.instructions,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.outline,
                                    maxLines = if (isExpanded) Int.MAX_VALUE else 2,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                                TextButton(
                                    onClick = {
                                        expandedPromptId = if (isExpanded) null else preset.id
                                    },
                                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)
                                ) {
                                    Text(
                                        text = if (isExpanded) "Show Less" else "View Full Prompt",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        }
    )
}

@Composable
fun ModelSelectionDialog(
    title: String,
    availableModels: List<ModelData>,
    onModelSelected: (String) -> Unit,
    onLoadModel: (String) -> Unit,
    onUnloadModel: (String) -> Unit,
    isModelActionLoading: Boolean,
    onDismiss: () -> Unit
) {
    val loaded = availableModels.filter { it.isLoaded }
    val unloaded = availableModels.filter { !it.isLoaded }

    // Phase 6.4: iOS ModelPickerSheet parity — discovered/in-memory header +
    // search field when more than three models are present.
    var searchQuery by remember { mutableStateOf("") }
    val query = searchQuery.trim().lowercase()
    val visibleLoaded = if (query.isEmpty()) loaded else loaded.filter {
        (it.displayName ?: it.id).lowercase().contains(query) || it.id.lowercase().contains(query)
    }
    val visibleUnloaded = if (query.isEmpty()) unloaded else unloaded.filter {
        (it.displayName ?: it.id).lowercase().contains(query) || it.id.lowercase().contains(query)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "${availableModels.size} discovered • ${loaded.size} in memory",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                if (availableModels.size > 3) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search models...", style = MaterialTheme.typography.labelMedium) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                    )
                }

                if (isModelActionLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(8.dp))
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 400.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (visibleLoaded.isNotEmpty()) {
                        item {
                            Text(
                                text = "Loaded Models (Active)",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                        items(visibleLoaded, key = { "loaded_${it.id}" }) { model ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Card(
                                    onClick = { onModelSelected(model.id) },
                                    modifier = Modifier.weight(1f),
                                    enabled = !isModelActionLoading,
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.primaryContainer
                                    )
                                ) {
                                    Column(Modifier.padding(12.dp)) {
                                        Text(
                                            model.displayName ?: model.id,
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                                        )
                                        Text(
                                            model.id,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                val instanceId = model.loadedInstances?.firstOrNull()?.id ?: model.id
                                IconButton(
                                    onClick = { onUnloadModel(instanceId) },
                                    enabled = !isModelActionLoading,
                                    colors = IconButtonDefaults.iconButtonColors(
                                        contentColor = MaterialTheme.colorScheme.error
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Eject,
                                        contentDescription = "Unload Model"
                                    )
                                }
                            }
                        }
                    }

                    if (visibleUnloaded.isNotEmpty()) {
                        item {
                            Text(
                                text = "Unloaded Models (Available)",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                        items(visibleUnloaded, key = { "unloaded_${it.id}" }) { model ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Card(
                                    onClick = { /* Unloaded models cannot be selected directly until loaded */ },
                                    modifier = Modifier.weight(1f),
                                    enabled = false,
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                                    )
                                ) {
                                    Column(Modifier.padding(12.dp)) {
                                        Text(
                                            model.displayName ?: model.id,
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                        )
                                        Text(
                                            model.id,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                IconButton(
                                    onClick = { onLoadModel(model.id) },
                                    enabled = !isModelActionLoading,
                                    colors = IconButtonDefaults.iconButtonColors(
                                        contentColor = MaterialTheme.colorScheme.primary
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = "Load Model"
                                    )
                                }
                            }
                        }
                    }

                    if (visibleLoaded.isEmpty() && visibleUnloaded.isEmpty()) {
                        item {
                            Text(
                                text = if (query.isEmpty()) "No local models found on the server."
                                else "No models match \"$searchQuery\".",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

private fun getCleanModelName(modelId: String?): String {
    if (modelId.isNullOrBlank()) return "AI"
    val name = modelId.substringAfterLast('/')
    val cleaned = name.replace("-4bit", "", ignoreCase = true)
                      .replace("-instruct", "", ignoreCase = true)
                      .replace("-it", "", ignoreCase = true)
                      .replace("-preview", "", ignoreCase = true)
                      .replace("-chat", "", ignoreCase = true)
    
    val parts = cleaned.split('-').filter { it.isNotBlank() }
    if (parts.isEmpty()) return "AI"
    
    if (parts.size >= 2 && parts[0].equals("meta", ignoreCase = true) && parts[1].equals("llama", ignoreCase = true)) {
        return "Llama"
    }
    
    return parts[0].replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
}

