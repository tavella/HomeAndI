package es.zombielawng.nom.homeandi.ui.chat

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import es.zombielawng.nom.homeandi.data.AttachmentCodec
import es.zombielawng.nom.homeandi.data.AttachmentRecord
import es.zombielawng.nom.homeandi.data.GenerationBus
import es.zombielawng.nom.homeandi.data.GenerationEvent
import es.zombielawng.nom.homeandi.data.local.ChatSessionEntity
import es.zombielawng.nom.homeandi.data.local.PromptPresetEntity
import es.zombielawng.nom.homeandi.data.preferences.ServerPreferencesManager
import es.zombielawng.nom.homeandi.data.remote.ModelData
import es.zombielawng.nom.homeandi.data.repository.ChatRepository
import es.zombielawng.nom.homeandi.data.repository.PresetsRepository
import es.zombielawng.nom.homeandi.data.worker.ChatWorker
import es.zombielawng.nom.homeandi.util.DiagnosticDataProcessor
import es.zombielawng.nom.homeandi.util.NetworkResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class ChatViewModel(
    private val application: Application,
    private val repository: ChatRepository,
    private val preferencesManager: ServerPreferencesManager,
    private val presetsRepository: PresetsRepository,
    private val workManager: WorkManager = WorkManager.getInstance(application)
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(ChatScreenState())
    val uiState: StateFlow<ChatScreenState> = _uiState.asStateFlow()

    /** Phase 5.4: persona library for the chat-header switcher. */
    val promptPresets: StateFlow<List<PromptPresetEntity>> =
        presetsRepository.observePromptPresets()
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private var messageSubscriptionJob: Job? = null
    private var workStatusJob: Job? = null
    private var globalWorkStatusJob: Job? = null
    private var generationBusJob: Job? = null
    private var pendingActiveSessionId: String? = null
    private var currentWorkRequestId: java.util.UUID? = null

    // Phase 2.5: live streaming state. Deltas are buffered and flushed to the
    // UI on a ~32 ms cadence so token-rate updates don't thrash recomposition.
    private val pendingContent = StringBuilder()
    private val pendingReasoning = StringBuilder()
    private var streamingFlushJob: Job? = null
    private var fallbackClearJob: Job? = null
    private var awaitingPersistedMessage = false

    init {
        observeSessions()
        // Phase 5.3: silent, bounded launch check — never clears the
        // last-successful honour flag on failure.
        fetchLoadedModels(isLaunchCheck = true)
        observeGlobalWorkStatus()
        observeScreenshotsEnabledSetting()
        observeGenerationBus()
    }

    private fun observeGenerationBus() {
        generationBusJob = viewModelScope.launch {
            GenerationBus.events.collect { event ->
                when (event) {
                    is GenerationEvent.Delta -> {
                        if (_uiState.value.streamingSessionId == null) {
                            _uiState.update {
                                it.copy(
                                    streamingSessionId = event.sessionId,
                                    streamingContent = "",
                                    streamingReasoning = ""
                                )
                            }
                        }
                        pendingContent.append(event.content)
                        pendingReasoning.append(event.reasoning)
                        scheduleStreamingFlush()
                    }
                    is GenerationEvent.Done -> {
                        flushPendingStreaming()
                        // If the finalized message already landed in the Room
                        // flow, swap over immediately; otherwise keep the live
                        // bubble until it shows up (fallback timer as safety net).
                        if (_uiState.value.messages.lastOrNull()?.role == "assistant") {
                            clearStreamingState()
                        } else {
                            awaitingPersistedMessage = true
                            fallbackClearJob?.cancel()
                            fallbackClearJob = viewModelScope.launch {
                                delay(FALLBACK_CLEAR_DELAY_MS)
                                if (awaitingPersistedMessage) clearStreamingState()
                            }
                        }
                    }
                    is GenerationEvent.Error -> {
                        flushPendingStreaming()
                        clearStreamingState()
                        _uiState.update { it.copy(errorMessage = event.message) }
                    }
                    is GenerationEvent.Cancelled -> {
                        // The partial text is already persisted as a normal
                        // message; drop the live bubble to avoid a duplicate.
                        pendingContent.setLength(0)
                        pendingReasoning.setLength(0)
                        clearStreamingState()
                    }
                    is GenerationEvent.WebSearchStarted -> {
                        // Phase 7.3: live "searching the web" status (iOS parity).
                        _uiState.update {
                            it.copy(isSearchingWeb = true, webSearchStatus = event.status)
                        }
                    }
                    is GenerationEvent.WebSearchFinished -> {
                        _uiState.update {
                            it.copy(isSearchingWeb = false, webSearchStatus = null)
                        }
                    }
                    is GenerationEvent.ToolCallStarted -> {
                        // Phase 8.7: show active tool call pill (iOS parity).
                        _uiState.update {
                            it.copy(
                                activeToolCallStatus = ActiveToolCallStatus(
                                    sessionId = event.sessionId,
                                    toolName = event.toolName,
                                    isActive = true
                                )
                            )
                        }
                    }
                    is GenerationEvent.ToolCallEnded -> {
                        // Phase 8.7: clear the active tool call pill.
                        _uiState.update {
                            it.copy(activeToolCallStatus = null)
                        }
                    }
                }
            }
        }
    }

    private fun scheduleStreamingFlush() {
        if (streamingFlushJob?.isActive == true) return
        streamingFlushJob = viewModelScope.launch {
            delay(STREAM_FLUSH_INTERVAL_MS)
            flushPendingStreaming()
        }
    }

    private fun flushPendingStreaming() {
        streamingFlushJob?.cancel()
        val content = pendingContent.toString()
        val reasoning = pendingReasoning.toString()
        pendingContent.setLength(0)
        pendingReasoning.setLength(0)
        if (content.isEmpty() && reasoning.isEmpty()) return
        _uiState.update {
            it.copy(
                streamingContent = it.streamingContent + content,
                streamingReasoning = it.streamingReasoning + reasoning
            )
        }
    }

    private fun clearStreamingState() {
        awaitingPersistedMessage = false
        fallbackClearJob?.cancel()
        streamingFlushJob?.cancel()
        _uiState.update {
            it.copy(
                streamingSessionId = null,
                streamingContent = "",
                streamingReasoning = "",
                isSearchingWeb = false,
                webSearchStatus = null
            )
        }
    }

    private fun observeScreenshotsEnabledSetting() {
        viewModelScope.launch {
            preferencesManager.screenshotsEnabledFlow.collect { enabled ->
                _uiState.update { it.copy(isScreenshotsEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            preferencesManager.webSearchEnabledFlow.collect { enabled ->
                _uiState.update { 
                    it.copy(
                        isWebSearchEnabled = enabled,
                        isWebSearchActive = if (enabled) true else false
                    ) 
                }
            }
        }
    }

    private fun observeSessions() {
        viewModelScope.launch {
            // Phase 4.4: only active (non-trashed) sessions show in the drawer;
            // trashed ones live on the Deleted Chats screen.
            repository.getActiveSessions().collect { sessionList ->
                _uiState.update { currentState ->
                    val lastSessionId = preferencesManager.getLastSessionIdSync()
                    val targetId = pendingActiveSessionId ?: currentState.activeSession?.id ?: lastSessionId
                    
                    val updatedActiveSession = if (targetId != null) {
                        sessionList.find { it.id == targetId } ?: sessionList.firstOrNull()
                    } else {
                        sessionList.firstOrNull()
                    }
                    
                    // If we found our pending session, clear the flag
                    if (updatedActiveSession?.id == pendingActiveSessionId) {
                        pendingActiveSessionId = null
                    }
                    
                    currentState.copy(
                        sessions = sessionList,
                        activeSession = updatedActiveSession
                    )
                }

                val currentActive = _uiState.value.activeSession
                if (currentActive != null) {
                    observeMessagesForSession(currentActive.id)
                } else if (sessionList.isEmpty()) {
                    createNewSession()
                }
            }
        }
    }

    fun selectSession(sessionId: String) {
        pendingActiveSessionId = sessionId
        preferencesManager.updateLastSessionId(sessionId)
        val targetSession = _uiState.value.sessions.find { it.id == sessionId }
        if (targetSession != null) {
            _uiState.update { it.copy(activeSession = targetSession, errorMessage = null) }
            observeMessagesForSession(sessionId)
        }
    }

    private fun observeMessagesForSession(sessionId: String) {
        messageSubscriptionJob?.cancel()
        messageSubscriptionJob = viewModelScope.launch {
            repository.getMessagesForSession(sessionId).collect { messageList ->
                val filteredList = messageList.filter { msg ->
                    // Phase 8.7: keep role=tool rows for the pill UI; hide
                    // toolCallsJson rows (iOS renders empty assistant w/ toolCallsJson
                    // as EmptyView). Hide in-flight partial rows (status STREAMING)
                    // while the live streaming bubble renders them instead.
                    msg.toolCallsJson.isNullOrBlank() &&
                        msg.status != "STREAMING"
                }
                _uiState.update { it.copy(messages = filteredList) }

                // Phase 2.5: after Done, keep the live bubble until the
                // finalized assistant row lands in this session's flow, then
                // clear it — the transcript swaps over without a visible gap.
                if (awaitingPersistedMessage &&
                    _uiState.value.streamingSessionId == sessionId &&
                    filteredList.lastOrNull()?.role == "assistant"
                ) {
                    clearStreamingState()
                }
            }
        }
        observeWorkStatus(sessionId)
    }

    private fun observeWorkStatus(sessionId: String) {
        workStatusJob?.cancel()
        workStatusJob = viewModelScope.launch {
            workManager.getWorkInfosForUniqueWorkFlow("send_message_$sessionId")
                .collect { workInfos ->
                    val lastWork = workInfos.lastOrNull()
                    if (lastWork != null) {
                        _uiState.update { state ->
                            val isWorking = (lastWork.state == WorkInfo.State.RUNNING || 
                                          lastWork.state == WorkInfo.State.ENQUEUED)
                            
                            // If we have a specific request we're waiting for, only stop generating
                            // if THAT request is finished.
                            val shouldUpdateGenerating = if (currentWorkRequestId != null) {
                                lastWork.id == currentWorkRequestId || !isWorking
                            } else {
                                true
                            }

                            state.copy(
                                isGenerating = if (shouldUpdateGenerating) isWorking else state.isGenerating,
                                errorMessage = if (lastWork.state == WorkInfo.State.FAILED) {
                                    lastWork.outputData.getString(ChatWorker.KEY_ERROR_MESSAGE) ?: "Failed to send message"
                                } else {
                                    state.errorMessage
                                }
                            )
                        }
                    } else {
                        // If no work found for this session, it's not generating
                        _uiState.update { it.copy(isGenerating = false) }
                    }
                }
        }
    }

    private fun observeGlobalWorkStatus() {
        globalWorkStatusJob?.cancel()
        globalWorkStatusJob = viewModelScope.launch {
            workManager.getWorkInfosByTagFlow(TAG_CHAT_WORK)
                .collect { workInfos ->
                    val activeWork = workInfos.find { 
                        it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED 
                    }
                    
                    val generatingId = activeWork?.tags?.find { it.startsWith(TAG_PREFIX_SESSION) }
                        ?.removePrefix(TAG_PREFIX_SESSION)

                    _uiState.update { state ->
                        state.copy(
                            isAnySessionGenerating = activeWork != null,
                            generatingSessionId = generatingId
                        )
                    }
                }
        }
    }

    fun fetchLoadedModels(isLaunchCheck: Boolean = false) {
        viewModelScope.launch {
            // Phase 5.3: the silent launch check is bounded (iOS parity: 6 s
            // test timeout) and never clears the last-successful honour flag;
            // explicit refreshes (model load/unload, Settings) count as manual.
            val result = withTimeoutOrNull(LAUNCH_CHECK_TIMEOUT_MS) {
                repository.testConnection(isLaunchCheck = isLaunchCheck)
            } ?: NetworkResult.Error("Connection timed out")
            if (result is NetworkResult.Success) {
                val allModels = result.data
                val loaded = allModels.filter { m -> m.isLoaded }
                _uiState.update { 
                    it.copy(
                        loadedModels = loaded,
                        availableModels = allModels
                    ) 
                }

                // If the current saved model is the default "local-model" placeholder,
                // automatically update it to the first loaded model to prevent 404 errors.
                val currentSavedModel = preferencesManager.getModelSync()
                if (currentSavedModel == ServerPreferencesManager.DEFAULT_MODEL && loaded.isNotEmpty()) {
                    val firstLoadedId = loaded.first().id
                    preferencesManager.updateServerConfig(
                        host = preferencesManager.getHostSync(),
                        port = preferencesManager.getPortSync(),
                        model = firstLoadedId,
                        systemPrompt = preferencesManager.getSystemPromptSync(firstLoadedId),
                        apiKey = preferencesManager.getApiKeySync()
                    )

                    // Also, if the active session is currently using "local-model", update it too.
                    val activeSession = _uiState.value.activeSession
                    if (activeSession != null && activeSession.modelName == ServerPreferencesManager.DEFAULT_MODEL) {
                        updateSessionModel(activeSession.id, firstLoadedId)
                    }
                }
            }
        }
    }

    fun loadModel(modelId: String) {
        _uiState.update { it.copy(isModelActionLoading = true) }
        viewModelScope.launch {
            repository.loadModel(modelId)
            _uiState.update { it.copy(isModelActionLoading = false) }
            fetchLoadedModels()
        }
    }

    fun unloadModel(modelId: String) {
        _uiState.update { it.copy(isModelActionLoading = true) }
        viewModelScope.launch {
            repository.unloadModel(modelId)
            _uiState.update { it.copy(isModelActionLoading = false) }
            fetchLoadedModels()
        }
    }

    fun createNewSession(title: String = "New Chat", modelId: String? = null) {
        viewModelScope.launch {
            val defaultModel = preferencesManager.getModelSync()
            val model = modelId 
                ?: _uiState.value.loadedModels.firstOrNull { it.id == defaultModel }?.id
                ?: _uiState.value.loadedModels.firstOrNull()?.id
                ?: defaultModel
            val newSession = repository.createNewSession(title = title, modelName = model)
            pendingActiveSessionId = newSession.id
            // Client-side search tool is supported for local endpoints when globe state is active,
            // so we don't force web-search toggle off for local models anymore.
            _uiState.update { state ->
                state.copy(
                    activeSession = newSession,
                    errorMessage = null
                )
            }
            observeMessagesForSession(newSession.id)
        }
    }

    fun updateSessionModel(sessionId: String, modelId: String) {
        viewModelScope.launch {
            val session = _uiState.value.sessions.find { it.id == sessionId } ?: return@launch
            val updatedSession = session.copy(modelName = modelId)
            repository.updateSession(updatedSession)
            
            // Client-side search tool is supported for local endpoints when globe state is active,
            // so we don't force web-search toggle off when switching to local models.
            _uiState.update { state ->
                val updatedList = state.sessions.map { if (it.id == sessionId) updatedSession else it }
                state.copy(
                    sessions = updatedList,
                    activeSession = if (state.activeSession?.id == sessionId) updatedSession else state.activeSession
                )
            }
        }
    }

    /** Phase 4.4: soft delete — the session moves to the Deleted Chats screen. */
    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            repository.trashSession(sessionId)
        }
    }

    /**
     * Phase 5.4: assign (or clear → legacy per-model prompt) the persona of a
     * session from the chat-header switcher. NULL = legacy path.
     */
    fun setSessionPersona(sessionId: String, presetId: String?) {
        viewModelScope.launch {
            val session = _uiState.value.sessions.find { it.id == sessionId } ?: return@launch
            val updatedSession = session.copy(systemPromptPresetId = presetId)
            repository.updateSession(updatedSession)
            _uiState.update { state ->
                val updatedList = state.sessions.map { if (it.id == sessionId) updatedSession else it }
                state.copy(
                    sessions = updatedList,
                    activeSession = if (state.activeSession?.id == sessionId) updatedSession else state.activeSession
                )
            }
        }
    }

    // ---------- Phase 4.1/4.2: conversation search (300 ms debounce) ----------

    private var searchJob: Job? = null

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        searchJob?.cancel()
        if (query.isBlank()) {
            _uiState.update { it.copy(searchResults = emptyList(), isSearching = false) }
            return
        }
        searchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            _uiState.update { it.copy(isSearching = true) }
            val results = repository.searchConversations(query)
            // Only apply if the query hasn't changed while we waited.
            if (_uiState.value.searchQuery == query) {
                _uiState.update { it.copy(searchResults = results, isSearching = false) }
            }
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        _uiState.update { it.copy(searchQuery = "", searchResults = emptyList(), isSearching = false) }
    }

    // ---------- Phase 4.3: jump-to-message from a search result ----------

    /** Sets the jump target; ChatScreen scrolls to it and flashes the bubble. */
    fun jumpToMessage(messageId: String?) {
        _uiState.update { it.copy(jumpToMessageId = messageId) }
    }

    fun clearJumpToMessage() {
        _uiState.update { it.copy(jumpToMessageId = null) }
    }

    fun updateSessionScreenshot(sessionId: String, path: String?) {
        viewModelScope.launch {
            val session = _uiState.value.sessions.find { it.id == sessionId } ?: return@launch
            val updated = session.copy(screenshotPath = path)
            repository.updateSession(updated)
        }
    }

    fun renameSession(sessionId: String, newTitle: String) {
        if (newTitle.isBlank()) return
        viewModelScope.launch {
            val session = _uiState.value.sessions.find { it.id == sessionId } ?: return@launch
            val updated = session.copy(title = newTitle)
            repository.updateSession(updated)
        }
    }

    fun stopGeneration(sessionId: String) {
        workManager.cancelUniqueWork("send_message_$sessionId")
        _uiState.update { it.copy(isGenerating = false, isAnySessionGenerating = false, generatingSessionId = null) }
    }

    fun toggleWebSearch() {
        _uiState.update { it.copy(isWebSearchActive = !it.isWebSearchActive) }
    }

    fun addAttachment(record: AttachmentRecord) {
        if (record.path.isBlank() && record.extractedText.isNullOrBlank()) return
        // Phase 3.2: iOS parity — max 5 photos per message, error banner past the cap.
        if (record.isImage) {
            val imageCount = _uiState.value.pendingAttachments.count { it.isImage }
            if (imageCount >= MAX_IMAGE_ATTACHMENTS) {
                _uiState.update {
                    it.copy(errorMessage = "You can attach up to $MAX_IMAGE_ATTACHMENTS photos per message.")
                }
                return
            }
        }
        _uiState.update { state ->
            state.copy(pendingAttachments = state.pendingAttachments + record)
        }
    }

    /**
     * Phase 3.4: paste heuristic fired — clean the pasted text and attach it
     * as a document attachment with a suggested filename (iOS parity).
     */
    fun addPastedTextAttachment(text: String) {
        val cleaned = DiagnosticDataProcessor.cleanCSV(text = text)
        if (cleaned.isBlank()) return
        addAttachment(
            AttachmentRecord(
                path = "",
                type = AttachmentRecord.TYPE_DOCUMENT,
                fileName = DiagnosticDataProcessor.suggestedFileName(text),
                sizeBytes = cleaned.toByteArray(Charsets.UTF_8).size.toLong(),
                extractedText = cleaned
            )
        )
    }

    fun reportAttachmentError(message: String) {
        _uiState.update { it.copy(errorMessage = message) }
    }

    fun removeAttachment(record: AttachmentRecord) {
        _uiState.update { state ->
            val updated = state.pendingAttachments.toMutableList().apply { remove(record) }
            state.copy(pendingAttachments = updated)
        }
    }

    fun openAttachment(record: AttachmentRecord) {
        _uiState.update { it.copy(viewingAttachment = record) }
    }

    fun closeAttachment() {
        _uiState.update { it.copy(viewingAttachment = null) }
    }

    fun sendMessage(userText: String) {
        val currentSession = _uiState.value.activeSession ?: return
        if (userText.isBlank() && _uiState.value.pendingAttachments.isEmpty()) return
        if (_uiState.value.isAnySessionGenerating) return

        val attachments = _uiState.value.pendingAttachments.toList()
        _uiState.update { it.copy(isGenerating = true, errorMessage = null, pendingAttachments = emptyList()) }

        val data = androidx.work.workDataOf(
            ChatWorker.KEY_SESSION_ID to currentSession.id,
            ChatWorker.KEY_USER_PROMPT to userText,
            ChatWorker.KEY_ATTACHMENTS_JSON to AttachmentCodec.encode(attachments),
            ChatWorker.KEY_WEB_SEARCH_ACTIVE to _uiState.value.isWebSearchActive
        )

        enqueueGeneration(currentSession.id, data)
    }

    /**
     * Phase 2.8: delete the given assistant response (and anything after it)
     * and re-run the preceding user turn through the streaming pipeline.
     */
    fun regenerate(assistantMessageId: String) {
        val currentSession = _uiState.value.activeSession ?: return
        if (_uiState.value.isAnySessionGenerating) return

        _uiState.update { it.copy(isGenerating = true, errorMessage = null) }

        val data = androidx.work.workDataOf(
            ChatWorker.KEY_SESSION_ID to currentSession.id,
            ChatWorker.KEY_REGENERATE_MESSAGE_ID to assistantMessageId,
            ChatWorker.KEY_WEB_SEARCH_ACTIVE to _uiState.value.isWebSearchActive
        )

        enqueueGeneration(currentSession.id, data)
    }

    private fun enqueueGeneration(sessionId: String, data: androidx.work.Data) {
        val request = androidx.work.OneTimeWorkRequestBuilder<ChatWorker>()
            .setInputData(data)
            .setExpedited(androidx.work.OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag(TAG_CHAT_WORK)
            .addTag("$TAG_PREFIX_SESSION$sessionId")
            .build()

        currentWorkRequestId = request.id

        workManager.enqueueUniqueWork(
            "send_message_$sessionId",
            androidx.work.ExistingWorkPolicy.REPLACE,
            request
        )
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    companion object {
        const val TAG_CHAT_WORK = "chat_work"
        const val TAG_PREFIX_SESSION = "session_id_"

        /** Phase 3.2: iOS parity — maximum photos per message. */
        const val MAX_IMAGE_ATTACHMENTS = 5

        /** UI refresh cadence for streamed tokens (~30 fps). */
        private const val STREAM_FLUSH_INTERVAL_MS = 32L

        /** Safety net: clear the live bubble this long after Done if the
         * finalized message never shows up in the Room flow. */
        private const val FALLBACK_CLEAR_DELAY_MS = 2500L

        /** Phase 4.2: iOS parity — search debounce window. */
        private const val SEARCH_DEBOUNCE_MS = 300L

        /** Phase 5.3: iOS `ConnectionManager` test timeout parity (6 s). */
        const val LAUNCH_CHECK_TIMEOUT_MS = 6_000L
    }

    class Factory(
        private val application: Application,
        private val repository: ChatRepository,
        private val preferencesManager: ServerPreferencesManager,
        private val presetsRepository: PresetsRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ChatViewModel(application, repository, preferencesManager, presetsRepository) as T
        }
    }
}
