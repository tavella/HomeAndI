package es.zombielawng.nom.homeandi.data.repository

import android.content.Context
import es.zombielawng.nom.homeandi.data.AttachmentCodec
import es.zombielawng.nom.homeandi.data.AttachmentRecord
import es.zombielawng.nom.homeandi.data.ContextBudgeter
import es.zombielawng.nom.homeandi.data.GenerationEvent
import es.zombielawng.nom.homeandi.data.local.ChatMessageDao
import es.zombielawng.nom.homeandi.data.local.ChatMessageEntity
import es.zombielawng.nom.homeandi.data.local.ChatSessionDao
import es.zombielawng.nom.homeandi.data.local.ChatSessionEntity
import es.zombielawng.nom.homeandi.data.export.ExportImportManager
import es.zombielawng.nom.homeandi.data.preferences.ServerPreferencesManager
import es.zombielawng.nom.homeandi.data.remote.*
import es.zombielawng.nom.homeandi.data.search.ConversationSearchResult
import es.zombielawng.nom.homeandi.util.DiagnosticDataProcessor
import es.zombielawng.nom.homeandi.util.ImageUtils
import es.zombielawng.nom.homeandi.util.NetworkResult
import es.zombielawng.nom.homeandi.util.SearchTextUtils
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import android.util.Base64
import java.io.IOException
import java.util.UUID

open class ChatRepository(
    private val chatSessionDao: ChatSessionDao,
    private val chatMessageDao: ChatMessageDao,
    private val apiService: HomeAndIApiService,
    private val preferencesManager: ServerPreferencesManager,
    private val sseChatService: SseChatService,
    private val presetsRepository: PresetsRepository,
    private val context: Context? = null,
    /** Phase 7.1: live web grounding (DuckDuckGo + weather ladders). */
    private val webGroundingService: WebGroundingService = WebGroundingService(),
    /** Phase 8.6: MCP tool server manager (null when no servers configured). */
    private val mcpClientManager: es.zombielawng.nom.homeandi.data.mcp.McpClientManager? = null,
    /** Phase 8.6: MCP server DAO for fetching enabled snapshots. */
    private val mcpServerDao: es.zombielawng.nom.homeandi.data.local.McpServerDao? = null
) {
    private val gson = Gson()
    private var isOmlxBackend: Boolean = false

    /**
     * Phase 6.1: bidirectional alias map discovered from the oMLX status
     * endpoint (iOS `HomeAIClient.aliasMap` parity). Populated by
     * [testConnection]; consumed by the load/unload ladder alias-retry and
     * the per-model settings/profile endpoints.
     */
    private val modelAliasMap: MutableMap<String, String> = mutableMapOf()

    /** Last model list seen from the server; used to resolve real max context lengths. */
    @Volatile
    private var lastKnownModels: List<ModelData> = emptyList()

    fun getActiveSessions(): Flow<List<ChatSessionEntity>> = chatSessionDao.getActiveSessions()

    /** Phase 4.4: trashed sessions, newest-trash first (Deleted Chats screen). */
    fun getTrashedSessions(): Flow<List<ChatSessionEntity>> = chatSessionDao.getTrashedSessions()

    /** Phase 4.5: JSON export/import bridge (plan D1). */
    val exportImportManager = ExportImportManager(chatSessionDao, chatMessageDao)

    fun getMessagesForSession(sessionId: String): Flow<List<ChatMessageEntity>> =
        chatMessageDao.getMessagesForSession(sessionId)

    suspend fun createNewSession(
        title: String = "New Chat",
        modelName: String = preferencesManager.getModelSync()
    ): ChatSessionEntity = withContext(Dispatchers.IO) {
        val newSession = ChatSessionEntity(
            id = UUID.randomUUID().toString(),
            title = title,
            modelName = modelName,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
            // Phase 5.4: new chats inherit the globally active persona
            // (iOS MainView.createAndSelectNewSession parity).
            systemPromptPresetId = preferencesManager.getActivePromptPresetIdSync()
        )
        chatSessionDao.insertSession(newSession)
        newSession
    }

    suspend fun updateSession(session: ChatSessionEntity) = withContext(Dispatchers.IO) {
        chatSessionDao.updateSession(session)
    }

    // ---------- Phase 4.4: trash / restore / purge (iOS DeletedChats parity) ----------

    /**
     * Soft delete (iOS `ConversationListView.deleteSession` parity): flags the
     * session trashed, stamps [ChatSessionEntity.trashedAt], and drops the
     * cached screenshot (path + file). Messages are kept — restore brings the
     * whole conversation back; [PurgeWorker] hard-deletes after 30 days.
     */
    suspend fun trashSession(sessionId: String) = withContext(Dispatchers.IO) {
        val session = chatSessionDao.getSessionById(sessionId) ?: return@withContext
        chatSessionDao.updateSession(
            session.copy(
                isTrashed = true,
                trashedAt = System.currentTimeMillis(),
                screenshotPath = null
            )
        )
        context?.let { ctx ->
            runCatching {
                java.io.File(ctx.filesDir, "screenshot_$sessionId.png").delete()
            }
        }
    }

    /** Restore from trash (iOS leading-swipe parity): also bumps updatedAt. */
    suspend fun restoreSession(sessionId: String) = withContext(Dispatchers.IO) {
        val session = chatSessionDao.getSessionById(sessionId) ?: return@withContext
        chatSessionDao.updateSession(
            session.copy(
                isTrashed = false,
                trashedAt = null,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    /** Hard delete — the "Delete Now" action on the Deleted Chats screen. */
    suspend fun deleteSession(sessionId: String) = withContext(Dispatchers.IO) {
        val session = chatSessionDao.getSessionById(sessionId)
        if (session != null) {
            chatSessionDao.deleteSession(session)
        }
    }

    /** Hard-deletes every trashed session ("Delete All" action). */
    suspend fun deleteAllTrashedSessions() = withContext(Dispatchers.IO) {
        chatSessionDao.getTrashedSessionsOnce().forEach { chatSessionDao.deleteSession(it) }
    }

    /**
     * iOS `purgeExpiredTrashedChats` parity: hard-delete sessions trashed more
     * than [PURGE_AFTER_MS] ago. Run at launch and by [PurgeWorker].
     * Returns the number of purged sessions.
     */
    suspend fun purgeExpiredTrashedChats(): Int = withContext(Dispatchers.IO) {
        val cutoff = System.currentTimeMillis() - PURGE_AFTER_MS
        chatSessionDao.deletePurgedSessions(cutoff, cutoff)
    }

    // ---------- Phase 4.1/4.2: conversation search (iOS ConversationSearchService parity) ----------

    /**
     * Searches message bodies and session titles with case- and
     * diacritic-insensitive substring matching, merged into
     * timestamp-descending results (iOS OR-token semantics, no role filter).
     *
     * This is a direct port of iOS `ConversationSearchService.search`, which
     * scans in memory with `range(of: token, [.caseInsensitive,
     * .diacriticInsensitive])` — FTS was evaluated and rejected for parity +
     * platform reasons (see the [AppDatabase] companion note). At personal-chat
     * scale the scan is comfortably within the 300 ms interaction budget.
     */
    suspend fun searchConversations(query: String): List<ConversationSearchResult> =
        withContext(Dispatchers.IO) {
            val tokens = SearchTextUtils.tokenize(query)
            if (tokens.isEmpty()) return@withContext emptyList()
            val results = mutableListOf<ConversationSearchResult>()

            val sessions = chatSessionDao.getActiveSessionsOnce()
            val sessionsById = sessions.associateBy { it.id }
            // One pass over every message of every active session (iOS parity:
            // it iterates `session.sortedMessages` the same way).
            val messages = chatMessageDao.getAllActiveMessagesOnce()
            // Normalize each content once per search; tokens are already folded.
            val normalizedContents = HashMap<String, String>(messages.size)

            for (message in messages) {
                val normalized = normalizedContents.getOrPut(message.content) {
                    SearchTextUtils.normalize(message.content)
                }
                if (tokens.any { normalized.contains(it) }) {
                    val session = sessionsById[message.sessionId] ?: continue
                    val snippet = SearchTextUtils.snippetWithHighlights(message.content, tokens)
                    results.add(
                        ConversationSearchResult(
                            id = "msg_${message.id}",
                            sessionId = message.sessionId,
                            sessionTitle = session.title,
                            titleHighlights = SearchTextUtils.findMatchRanges(session.title, tokens),
                            matchedMessageId = message.id,
                            matchedRole = message.role,
                            snippet = snippet.text,
                            snippetHighlights = snippet.highlights,
                            timestamp = message.timestamp,
                            isTitleMatch = false
                        )
                    )
                }
            }

            // Session title hits (iOS: title checked independently of bodies).
            for (session in sessions) {
                val normalizedTitle = SearchTextUtils.normalize(session.title)
                if (tokens.any { normalizedTitle.contains(it) }) {
                    val snippetSource = chatMessageDao.getLatestMessageContent(session.id) ?: ""
                    val snippet = SearchTextUtils.snippetWithHighlights(snippetSource, tokens)
                    results.add(
                        ConversationSearchResult(
                            id = "title_${session.id}",
                            sessionId = session.id,
                            sessionTitle = session.title,
                            titleHighlights = SearchTextUtils.findMatchRanges(session.title, tokens),
                            matchedMessageId = null,
                            matchedRole = null,
                            snippet = snippet.text,
                            snippetHighlights = snippet.highlights,
                            timestamp = session.updatedAt,
                            isTitleMatch = true
                        )
                    )
                }
            }

            results.sortedByDescending { it.timestamp }.take(MAX_SEARCH_RESULTS)
        }

    /**
     * Streaming conversation turn (Phase 2.3, replaces the old non-streaming
     * `sendMessage`):
     * 1. Persists user prompt message into Room.
     * 2. Streams the assistant reply over SSE, emitting incremental
     *    [GenerationEvent.Delta]s (content and reasoning) as tokens arrive.
     * 3. Keeps the 5-iteration tool loop: streamed tool-call deltas are
     *    accumulated, executed, persisted as `role=tool` messages, and the
     *    turn is re-streamed with the tool results in history.
     * 4. Persists partial output continuously (~500 ms) and on
     *    cancel/error, so a stopped generation survives in the transcript.
     *
     * Terminal [GenerationEvent.Done]/[GenerationEvent.Error]/
     * [GenerationEvent.Cancelled] events are emitted by the collector
     * (ChatWorker), not here; this flow either completes normally or throws.
     */
    fun streamSendMessage(
        sessionId: String,
        userPrompt: String,
        attachments: List<AttachmentRecord> = emptyList(),
        isWebSearchActive: Boolean = false
    ): Flow<GenerationEvent> = channelFlow {
        val userMsgId = UUID.randomUUID().toString()
        val attachmentJson = AttachmentCodec.encode(attachments)
        val userMessage = ChatMessageEntity(
            id = userMsgId,
            sessionId = sessionId,
            role = "user",
            content = userPrompt,
            attachmentPathsJson = attachmentJson,
            timestamp = System.currentTimeMillis(),
            status = "SENT"
        )

        // 1. Insert user message into Room DB
        chatMessageDao.insertMessage(userMessage)

        // Update session updatedAt timestamp
        chatSessionDao.getSessionById(sessionId)?.let { session ->
            val updatedTitle = if (session.title == "New Chat" && userPrompt.isNotBlank()) {
                userPrompt.take(30)
            } else session.title
            chatSessionDao.updateSession(
                session.copy(
                    title = updatedTitle,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }

        try {
            runGenerationLoop(sessionId, isWebSearchActive) { send(it) }
        } catch (e: CancellationException) {
            // Partial output was already persisted inside collectStreamedTurn.
            throw e
        } catch (e: Exception) {
            chatMessageDao.updateMessageStatus(userMsgId, status = "ERROR")
            throw e
        }
    }

    /**
     * Phase 2.8: regenerate an assistant response. Deletes the target message
     * and everything after it (later tool results and assistant rows), then
     * re-runs the last remaining user turn through the streaming pipeline.
     * The user message is NOT re-inserted — it is already in the history.
     */
    fun regenerateResponse(
        sessionId: String,
        assistantMessageId: String,
        isWebSearchActive: Boolean = false
    ): Flow<GenerationEvent> = channelFlow {
        val history = chatMessageDao.getMessagesForSessionSync(sessionId)
        val targetIndex = history.indexOfLast { it.id == assistantMessageId }
            .takeIf { it >= 0 }
            ?: history.indexOfLast { it.role == "assistant" && it.toolCallsJson.isNullOrBlank() }

        if (targetIndex < 0) {
            throw IllegalStateException("No assistant response to regenerate.")
        }

        chatMessageDao.deleteMessages(history.drop(targetIndex))

        runGenerationLoop(sessionId, isWebSearchActive) { send(it) }
    }

    /**
     * The streamed tool-loop pipeline shared by [streamSendMessage] and
     * [regenerateResponse]: build budgeted history, stream one turn, execute
     * any `web_search` tool calls, re-stream, until a text-only response
     * (or the iteration cap is hit).
     */
    private suspend fun runGenerationLoop(
        sessionId: String,
        isWebSearchActive: Boolean,
        send: suspend (GenerationEvent) -> Unit
    ) {
        val session = chatSessionDao.getSessionById(sessionId)
        val model = session?.modelName ?: preferencesManager.getModelSync()

        // Strict boundary: Only allow web search when both settings switch and globe are active
        val isSearchAllowed = isWebSearchActive && preferencesManager.getWebSearchEnabledSync()

        var loopCount = 0
        val maxLoops = 5

        // Phase 7.3: grounding metadata ({title, urls, isWeather}) captured from
        // the first successful web_search and attached to the final assistant
        // message (iOS `searchGroundingJson` parity).
        var searchGroundingJson: String? = null

        // Phase 8.6: fetch enabled MCP server snapshots + prepare tool schemas.
        val mcpSnapshots = mcpServerDao?.getAll()?.map {
            es.zombielawng.nom.homeandi.data.mcp.McpServerSnapshot.from(it)
        } ?: emptyList()
        val enabledMcpServers = mcpSnapshots.filter { it.isEnabled }
        val mcpToolSchemas = if (enabledMcpServers.isNotEmpty() && mcpClientManager != null) {
            try {
                mcpClientManager.prepareOpenAITools(enabledMcpServers)
            } catch (e: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }

        while (loopCount < maxLoops) {
            loopCount++
            val historyEntities = chatMessageDao.getMessagesForSessionSync(sessionId)
            // Phase 6.2: per-model settings (settings sheet / applied profiles)
            // drive inference parameters + context budget, iOS
            // `streamChatEvents` "Apply Model-specific Inference Settings" parity.
            val modelSettings = preferencesManager.getModelSettings(model)
                ?: modelAliasMap[model]?.let { preferencesManager.getModelSettings(it) }

            val apiMessages = buildBudgetedApiMessages(
                historyEntities, model, isSearchAllowed, session?.systemPromptPresetId,
                maxContextOverride = modelSettings?.maxContextWindow
            )

            // Phase 8.6: merge web_search + MCP tool schemas into the tools list.
            val toolsList = com.google.gson.JsonArray()
            if (isSearchAllowed) {
                toolsList.add(gson.toJsonTree(webSearchTool))
            }
            mcpToolSchemas.forEach { toolsList.add(it) }

            val request = ChatCompletionRequest(
                model = model,
                messages = apiMessages,
                temperature = modelSettings?.temperature ?: 0.7,
                maxTokens = modelSettings?.maxTokens,
                topP = modelSettings?.topP,
                topK = modelSettings?.topK,
                minP = modelSettings?.minP,
                repetitionPenalty = modelSettings?.repetitionPenalty,
                presencePenalty = modelSettings?.presencePenalty,
                maxToolResultTokens = modelSettings?.maxToolResultTokens,
                tools = if (toolsList.size() > 0) toolsList else null
            )

            val outcome = collectStreamedTurn(sessionId, request) { send(it) }

            if (outcome.toolCalls.isNotEmpty()) {
                // Intermediate turn: persist the assistant message carrying the
                // tool calls (REPLACE overwrites the ~500 ms partial row, same id).
                chatMessageDao.insertMessage(
                    ChatMessageEntity(
                        id = outcome.messageId,
                        sessionId = sessionId,
                        role = "assistant",
                        content = outcome.content,
                        timestamp = System.currentTimeMillis(),
                        status = "SENT",
                        toolCallsJson = gson.toJson(outcome.toolCalls),
                        promptTokens = outcome.usage?.promptTokens,
                        completionTokens = outcome.usage?.completionTokens
                    )
                )

                // Process each tool call
                for (toolCall in outcome.toolCalls) {
                    val lowerName = toolCall.function.name.lowercase()
                    // Phase 8.6: iOS parity — variant web-search name matching
                    // only when no MCP servers are configured.
                    val isLegacyWebSearch = lowerName == "web_search" ||
                        (enabledMcpServers.isEmpty() &&
                            (lowerName.contains("search") || lowerName.contains("web") || lowerName.contains("weather")))

                    if (isLegacyWebSearch) {
                        send(GenerationEvent.ToolCallStarted(sessionId, "web_search"))

                        // Phase 7.3: show the live "searching the web" status.
                        val cleanModelName = getCleanModelName(model)
                        send(GenerationEvent.WebSearchStarted(sessionId, "$cleanModelName is searching the web..."))

                        val query = parseSearchQueryFromArgs(toolCall.function.arguments)
                        val toolResultText: String
                        if (query.isNullOrBlank()) {
                            toolResultText = "Error: query not found or invalid format in tool arguments."
                        } else {
                            val searchResult = webGroundingService.searchOrRetrieve(query)
                            if (searchResult != null) {
                                searchGroundingJson = gson.toJson(
                                    mapOf(
                                        "title" to searchResult.summaryTitle,
                                        "urls" to searchResult.sourceURLs,
                                        "isWeather" to searchResult.isWeather
                                    )
                                )
                            }
                            toolResultText = searchResult?.formattedContext
                                ?: "No web search results found."
                        }

                        // Insert the tool result message
                        chatMessageDao.insertMessage(
                            ChatMessageEntity(
                                id = UUID.randomUUID().toString(),
                                sessionId = sessionId,
                                role = "tool",
                                content = toolResultText,
                                timestamp = System.currentTimeMillis(),
                                status = "SENT",
                                toolCallId = toolCall.id,
                                name = toolCall.function.name
                            )
                        )
                        send(
                            GenerationEvent.ToolCallEnded(
                                sessionId,
                                "web_search",
                                success = !toolResultText.startsWith("Error")
                            )
                        )
                        send(GenerationEvent.WebSearchFinished(sessionId))
                    } else if (mcpClientManager != null && enabledMcpServers.isNotEmpty()) {
                        // Phase 8.6: MCP tool call.
                        send(GenerationEvent.ToolCallStarted(sessionId, toolCall.function.name))

                        val result = mcpClientManager.executeToolCall(
                            exposedName = toolCall.function.name,
                            argumentsJSON = toolCall.function.arguments,
                            enabledServers = enabledMcpServers
                        )

                        // Persist the tool result with MCP metadata.
                        val metadata = es.zombielawng.nom.homeandi.data.mcp.McpToolCallMetadata(
                            mcpTool = true,
                            serverName = result.serverName,
                            rawToolName = result.rawToolName,
                            exposedToolName = result.exposedToolName,
                            arguments = toolCall.function.arguments,
                            isError = result.isError,
                            durationMs = result.durationMs
                        )

                        chatMessageDao.insertMessage(
                            ChatMessageEntity(
                                id = UUID.randomUUID().toString(),
                                sessionId = sessionId,
                                role = "tool",
                                content = result.output,
                                timestamp = System.currentTimeMillis(),
                                status = "SENT",
                                toolCallId = toolCall.id,
                                name = toolCall.function.name,
                                groundingMetadataJson = gson.toJson(metadata)
                            )
                        )

                        send(
                            GenerationEvent.ToolCallEnded(
                                sessionId,
                                toolCall.function.name,
                                success = !result.isError
                            )
                        )
                    }
                }
                // Loop: re-stream with tool results now in history.
            } else {
                // Final text response
                chatMessageDao.insertMessage(
                    ChatMessageEntity(
                        id = outcome.messageId,
                        sessionId = sessionId,
                        role = "assistant",
                        content = outcome.content,
                        timestamp = System.currentTimeMillis(),
                        status = "SENT",
                        groundingMetadataJson = searchGroundingJson,
                        promptTokens = outcome.usage?.promptTokens,
                        completionTokens = outcome.usage?.completionTokens
                    )
                )
                return
            }
        }

        throw IllegalStateException(
            "Local model tool call loop reached max iterations ($maxLoops) without final response."
        )
    }

    /** Result of one streamed turn: accumulated text plus flushed tool calls. */
    private data class StreamedTurn(
        val messageId: String,
        val content: String,
        val reasoning: String,
        val toolCalls: List<ChatToolCall>,
        /** Last `stream_options.include_usage` frame seen, if the server sent one. */
        val usage: SseEvent.UsageEvent? = null
    )

    /**
     * Collects one SSE turn, forwarding incremental deltas through [send].
     *
     * Partial output is persisted to Room every [PARTIAL_PERSIST_INTERVAL_MS]
     * (status STREAMING, invisible to the transcript) and finalized as SENT
     * on completion, cancellation, or error — the same row id is reused so
     * each write REPLACEs the previous one.
     *
     * Connection-level failures (no token emitted yet) are retried once;
     * failures after tokens started are terminal to keep the live transcript
     * consistent.
     */
    private suspend fun collectStreamedTurn(
        sessionId: String,
        request: ChatCompletionRequest,
        send: suspend (GenerationEvent) -> Unit
    ): StreamedTurn = coroutineScope {
        val messageId = UUID.randomUUID().toString()
        val content = StringBuilder()
        val reasoning = StringBuilder()
        val toolCalls = mutableListOf<SseEvent.ToolCallCompleted>()
        var emittedAnything = false
        var usage: SseEvent.UsageEvent? = null

        suspend fun persistPartial(status: String) {
            val text = content.toString()
            if (text.isEmpty()) return
            chatMessageDao.insertMessage(
                ChatMessageEntity(
                    id = messageId,
                    sessionId = sessionId,
                    role = "assistant",
                    content = text,
                    timestamp = System.currentTimeMillis(),
                    status = status,
                    promptTokens = usage?.promptTokens,
                    completionTokens = usage?.completionTokens
                )
            )
        }

        var lastError: IOException? = null
        for (attempt in 1..2) {
            content.setLength(0)
            reasoning.setLength(0)
            toolCalls.clear()
            emittedAnything = false
            usage = null

            val partialJob = launch {
                while (isActive) {
                    delay(PARTIAL_PERSIST_INTERVAL_MS)
                    persistPartial("STREAMING")
                }
            }

            try {
                sseChatService.streamChatCompletion(request).collect { event ->
                    when (event) {
                        is SseEvent.Content -> {
                            content.append(event.text)
                            emittedAnything = true
                            send(GenerationEvent.Delta(sessionId, content = event.text))
                        }
                        is SseEvent.Reasoning -> {
                            reasoning.append(event.text)
                            emittedAnything = true
                            send(GenerationEvent.Delta(sessionId, reasoning = event.text))
                        }
                        is SseEvent.ToolCallCompleted -> {
                            toolCalls.add(event)
                            emittedAnything = true
                        }
                        is SseEvent.UsageEvent -> usage = event
                        is SseEvent.Done -> Unit
                    }
                }
                partialJob.cancel()
                return@coroutineScope StreamedTurn(
                    messageId = messageId,
                    content = content.toString(),
                    reasoning = reasoning.toString(),
                    toolCalls = toolCalls.map {
                        ChatToolCall(
                            id = it.id,
                            function = ChatToolCallFunction(name = it.name, arguments = it.arguments)
                        )
                    },
                    usage = usage
                )
            } catch (e: CancellationException) {
                partialJob.cancel()
                // Persist whatever streamed before the stop, then propagate.
                withContext(NonCancellable) { persistPartial("SENT") }
                throw e
            } catch (e: IOException) {
                partialJob.cancel()
                if (e is SseStreamException) {
                    // HTTP-level error responses are deterministic; retrying
                    // would just hammer the server with the same request.
                    throw e
                }
                lastError = e
                if (emittedAnything) {
                    // Mid-text failure: keep the partial visible instead of
                    // restarting and duplicating tokens in the live bubble.
                    withContext(NonCancellable) { persistPartial("SENT") }
                    throw e
                }
                // attempt 1 with nothing emitted: retry the connection once.
            }
        }
        throw lastError ?: IOException("SSE stream failed")
    }

    private val webSearchTool = ChatToolDefinition(
        type = "function",
        function = ChatFunctionDefinition(
            name = "web_search",
            description = "Searches the live web or retrieves current weather and real-time facts.",
            parameters = ChatFunctionParameters(
                type = "object",
                properties = mapOf(
                    "query" to ChatFunctionProperty(
                        type = "string",
                        description = "The search query or weather location to look up."
                    )
                ),
                required = listOf("query")
            )
        )
    )

    /**
     * Phase 7.3: extract the search query from the tool-call arguments.
     * iOS parity (`ChatViewModel` tool loop): JSON `query`/`location` first,
     * then the raw (non-JSON) arguments as the query.
     */
    private fun parseSearchQueryFromArgs(argsString: String): String? {
        val trimmed = argsString.trim()
        if (trimmed.isNotEmpty() && !trimmed.startsWith("{")) {
            return trimmed
        }
        return try {
            val jsonObject = gson.fromJson(argsString, com.google.gson.JsonObject::class.java)
            jsonObject?.get("query")?.asString
                ?: jsonObject?.get("location")?.asString
        } catch (e: Exception) {
            null
        }
    }

    private fun getCleanModelName(modelId: String?): String {
        if (modelId.isNullOrBlank()) return "Model"
        return modelId.substringAfterLast('/')
    }

    /**
     * Builds the final API message list for one turn: system prompt +
     * history pruned to the model's context budget (Phase 2.7) + tool-call
     * group sanitization (orphan protection).
     */
    private suspend fun buildBudgetedApiMessages(
        historyEntities: List<ChatMessageEntity>,
        model: String,
        isSearchAllowed: Boolean,
        systemPromptPresetId: String? = null,
        /** Phase 6.2: per-model settings `max_context_window` wins when set. */
        maxContextOverride: Int? = null
    ): List<ApiMessage> {
        val systemPrompt = buildSystemPrompt(model, isSearchAllowed, systemPromptPresetId)
        val historyMessages = buildHistoryMessages(historyEntities)
        // iOS: settings.maxContextWindow ?? model.maxContextLength ?? 40960.
        val maxContext = ContextBudgeter.resolveMaxContext(
            maxContextOverride ?: lastKnownModels.find { it.id == model }?.maxContextLength
        )
        val toolsSchemaTokens = if (isSearchAllowed) toolsSchemaTokensEstimate else 0
        return ContextBudgeter.buildBudgetedMessages(
            systemPrompt = systemPrompt,
            messages = historyMessages,
            maxContextTokens = maxContext,
            toolsSchemaTokens = toolsSchemaTokens
        )
    }

    private val toolsSchemaTokensEstimate: Int by lazy {
        ContextBudgeter.estimateTokenCount(gson.toJson(listOf(webSearchTool)))
    }

    /**
     * Phase 5.4 persona resolution (single injection point):
     *  - [systemPromptPresetId] set AND resolvable → the preset's instructions;
     *  - NULL or dangling id (preset deleted) → legacy per-model
     *    `system_prompt_<model>` pref (pre-Phase-5 sessions keep working).
     */
    private suspend fun buildSystemPrompt(
        model: String,
        isSearchAllowed: Boolean,
        systemPromptPresetId: String? = null
    ): String {
        val presetInstructions = systemPromptPresetId
            ?.let { presetsRepository.getPromptPreset(it)?.instructions }
        val baseSystemPrompt = presetInstructions
            ?: preferencesManager.getSystemPromptSync(model)
        return if (isSearchAllowed) {
            val toolInstruction = """
                You have access to a tool named `web_search`.
                You MUST use it when the user asks for up-to-date information, search queries, real-time facts, news, weather, or current events.
                To retrieve live information, call the `web_search` tool with a clear search query or weather location.
                Once you receive the content from the tool, synthesize the information and answer the user's question accurately. Do not cite fake sources.
            """.trimIndent()
            if (baseSystemPrompt.isBlank()) {
                toolInstruction
            } else {
                "$baseSystemPrompt\n\n$toolInstruction"
            }
        } else {
            baseSystemPrompt
        }
    }

    private fun buildHistoryMessages(historyEntities: List<ChatMessageEntity>): List<ApiMessage> {
        val apiMessages = mutableListOf<ApiMessage>()

        // iOS parity: only the newest user turn gets full document text; older
        // turns keep a compressed/omitted attachment note to conserve context.
        val currentTurnUserId = historyEntities.lastOrNull { it.role == "user" }?.id

        for (entity in historyEntities) {
            val toolCalls = if (!entity.toolCallsJson.isNullOrBlank()) {
                try {
                    val type = object : TypeToken<List<ChatToolCall>>() {}.type
                    gson.fromJson<List<ChatToolCall>>(entity.toolCallsJson, type)
                } catch (e: Exception) {
                    null
                }
            } else {
                null
            }

            val records = AttachmentCodec.decode(entity.attachmentPathsJson)

            if (records.isNotEmpty() && entity.role == "user") {
                val images = records.filter { it.isImage }
                val documents = records.filter { !it.isImage }

                var contentToSend = entity.content
                if (documents.isNotEmpty()) {
                    contentToSend = appendDocumentText(contentToSend, documents, isCurrentTurn = entity.id == currentTurnUserId)
                }

                val contentParts = mutableListOf<Any>()
                if (contentToSend.isNotBlank()) {
                    contentParts.add(TextContentPart(text = contentToSend))
                }
                for (record in images) {
                    val dataUrl = ImageUtils.pathToBase64DataUrl(context, record.path)
                    if (dataUrl != null) {
                        contentParts.add(ImageUrlContentPart(imageUrl = ImageUrlDetail(url = dataUrl)))
                    } else {
                        // Phase 3 fix: an unreadable image (e.g. a photo-picker grant
                        // revoked by a reinstall) must never go on the wire as a raw
                        // path — the server rejects it with HTTP 400 and would fail
                        // every future send in the session. Degrade to a text note.
                        contentParts.add(
                            TextContentPart(text = "[Attachment: ${record.fileName} (image data no longer available)]")
                        )
                    }
                }
                apiMessages.add(
                    ApiMessage(
                        role = entity.role,
                        content = contentParts,
                        toolCallId = entity.toolCallId,
                        name = entity.name,
                        toolCalls = toolCalls
                    )
                )
            } else {
                apiMessages.add(
                    ApiMessage(
                        role = entity.role,
                        content = entity.content,
                        toolCallId = entity.toolCallId,
                        name = entity.name,
                        toolCalls = toolCalls
                    )
                )
            }
        }
        return apiMessages
    }

    /**
     * Appends document attachment text to a user prompt (Phase 3.3). The
     * current turn carries the full (budget-compacted) text; historical turns
     * only keep a short note or omission marker (iOS `formatMessage` parity).
     */
    private fun appendDocumentText(
        prompt: String,
        documents: List<AttachmentRecord>,
        isCurrentTurn: Boolean
    ): String {
        var content = prompt
        for (doc in documents) {
            val text = doc.extractedText
            if (text.isNullOrBlank()) continue

            if (isCurrentTurn) {
                // iOS: docBudget = min(4000, max(1000, maxTokenBudget / count));
                // 4000 mirrors the iOS default token budget.
                val docBudget = (4000 / documents.size).coerceIn(1000, 4000)
                val processedDoc = DiagnosticDataProcessor.processContent(text, docBudget)
                content += "\n\n[Attachment: ${doc.fileName}]\n$processedDoc"
            } else {
                if (text.length > 1000 || DiagnosticDataProcessor.isTabularOrCSV(text = text)) {
                    content += "\n\n[Attachment: ${doc.fileName} (tabular data omitted from prior turn to conserve context window)]"
                } else {
                    val processedDoc = DiagnosticDataProcessor.processContent(text, 300)
                    content += "\n\n[Attachment: ${doc.fileName}]\n$processedDoc"
                }
            }
        }
        return content
    }

    /**
     * Phase 6.1: parse an oMLX `/models/status`-style payload into
     * (loaded ids, alias map) — iOS `fetchModelsStatusDetails.parseItem`
     * parity. Returns null when the payload has no usable model array
     * (endpoint missing / unexpected shape), which callers treat as
     * "endpointFound = false" and skip pre-checks.
     *
     * The alias map is bidirectional (id->alias and alias->id) across the
     * three iOS sources: top-level `model_alias`/`alias`, `source_model_id`,
     * and `settings.model_alias`. Loaded-id detection mirrors iOS: `loaded`
     * bool, `_isOmlxLoaded` bool, non-empty `loaded_instances`, or
     * `state`/`status` in {loaded, active, running}.
     */
    private fun parseModelsStatusSnapshot(jsonElement: com.google.gson.JsonElement?): Pair<Set<String>, Map<String, String>>? {
        if (jsonElement == null) return null
        val loadedIds = mutableSetOf<String>()
        val aliases = mutableMapOf<String, String>()
        try {
            val modelsArray: com.google.gson.JsonArray = when {
                jsonElement.isJsonArray -> jsonElement.asJsonArray
                jsonElement.isJsonObject -> {
                    val rootObj = jsonElement.asJsonObject
                    when {
                        rootObj.has("models") && rootObj.get("models").isJsonArray -> rootObj.getAsJsonArray("models")
                        rootObj.has("data") && rootObj.get("data").isJsonArray -> rootObj.getAsJsonArray("data")
                        rootObj.has("loaded_models") && rootObj.get("loaded_models").isJsonArray -> rootObj.getAsJsonArray("loaded_models")
                        rootObj.has("id") -> com.google.gson.JsonArray().apply { add(rootObj) }
                        else -> null
                    }
                }
                else -> null
            } ?: return null

            fun linkAlias(a: String?, id: String) {
                if (!a.isNullOrBlank()) {
                    aliases[a] = id
                    aliases.putIfAbsent(id, a)
                }
            }

            for (element in modelsArray) {
                if (!element.isJsonObject) continue
                val obj = element.asJsonObject
                val id = obj.get("id")?.takeIf { it.isJsonPrimitive }?.asString
                    ?: obj.get("model")?.takeIf { it.isJsonPrimitive }?.asString
                    ?: obj.get("name")?.takeIf { it.isJsonPrimitive }?.asString
                    ?: continue
                linkAlias(obj.get("model_alias")?.takeIf { it.isJsonPrimitive }?.asString, id)
                linkAlias(obj.get("alias")?.takeIf { it.isJsonPrimitive }?.asString, id)
                linkAlias(obj.get("source_model_id")?.takeIf { it.isJsonPrimitive }?.asString, id)
                obj.get("settings")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?.get("model_alias")?.takeIf { it.isJsonPrimitive }?.asString
                    ?.let { linkAlias(it, id) }

                val loadedInstances = obj.get("loaded_instances")
                val hasInstances = loadedInstances != null && loadedInstances.isJsonArray &&
                        loadedInstances.asJsonArray.size() > 0
                val stateLoaded = listOf("loaded", "active", "running").contains(
                    obj.get("state")?.takeIf { it.isJsonPrimitive }?.asString?.lowercase()
                ) || listOf("loaded", "active", "running").contains(
                    obj.get("status")?.takeIf { it.isJsonPrimitive }?.asString?.lowercase()
                )
                // iOS falls through empty loaded_instances to the state/status check.
                val isLoaded = obj.get("loaded")?.takeIf { it.isJsonPrimitive }?.asBoolean
                    ?: obj.get("_isOmlxLoaded")?.takeIf { it.isJsonPrimitive }?.asBoolean
                    ?: (if (hasInstances) true else null)
                    ?: stateLoaded

                if (isLoaded) {
                    loadedIds.add(id)
                    obj.get("model_alias")?.takeIf { it.isJsonPrimitive }?.asString?.let { if (it.isNotBlank()) loadedIds.add(it) }
                    obj.get("source_model_id")?.takeIf { it.isJsonPrimitive }?.asString?.let { if (it.isNotBlank()) loadedIds.add(it) }
                }
            }
        } catch (e: Exception) {
            // Ignore parse errors; treat whatever was collected so far as truth
        }
        return loadedIds to aliases
    }

    /**
     * Phase 5.3: on success the endpoint is recorded as last-successful
     * (iOS `fetchModels` parity) so the next launch honours it. On failure
     * the honour flag is cleared — except for the silent launch check
     * ([isLaunchCheck] = true), mirroring iOS `if !isLaunchCheck`.
     */
    suspend fun testConnection(isLaunchCheck: Boolean = false): NetworkResult<List<ModelData>> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.getModels()
            if (response.isSuccessful && response.body() != null) {
                val body = response.body()
                isOmlxBackend = body?.data != null && body.models == null
                val rawModels = body?.models ?: body?.data ?: emptyList()
                lastKnownModels = rawModels

                val models = if (isOmlxBackend) {
                    val (loadedIds, aliases) = try {
                        val statusResponse = apiService.getModelsStatus()
                        if (statusResponse.isSuccessful) {
                            parseModelsStatusSnapshot(statusResponse.body())
                                ?: (emptySet<String>() to emptyMap<String, String>())
                        } else {
                            emptySet<String>() to emptyMap<String, String>()
                        }
                    } catch (e: Exception) {
                        emptySet<String>() to emptyMap<String, String>()
                    }
                    // Phase 6.1: keep the alias map for ladder retries + settings lookups
                    // (iOS `HomeAIClient.aliasMap` parity).
                    modelAliasMap.clear()
                    modelAliasMap.putAll(aliases)

                    rawModels.map { model ->
                        model.copy(
                            _isOmlxLoaded = loadedIds.contains(model.id) ||
                                    modelAliasMap[model.id]?.let { loadedIds.contains(it) } == true
                        )
                    }
                } else {
                    rawModels
                }

                preferencesManager.recordSuccessfulConnection(
                    preferencesManager.getHostSync(),
                    preferencesManager.getPortSync()
                )
                NetworkResult.Success(models)
            } else {
                if (!isLaunchCheck) preferencesManager.clearLastConnectionSuccess()
                NetworkResult.Error("Server returned code ${response.code()}")
            }
        } catch (e: Exception) {
            if (!isLaunchCheck) preferencesManager.clearLastConnectionSuccess()
            NetworkResult.Error("Failed to reach server: ${e.localizedMessage ?: "Host unreachable"}", e)
        }
    }

    /**
     * Phase 6.1 (iOS `HomeAIClient.loadModel` parity): oMLX loads go through
     * the endpoint ladder with model-alias retry; a status pre-check skips
     * the request when the model is already loaded. The LM Studio backend
     * keeps its original single endpoint (Phase 6.5).
     */
    suspend fun loadModel(modelId: String): NetworkResult<Unit> = withContext(Dispatchers.IO) {
        try {
            if (!isOmlxBackend) {
                val response = apiService.loadModelLmStudio(ModelLoadRequest(modelId))
                return@withContext if (response.isSuccessful) {
                    NetworkResult.Success(Unit)
                } else {
                    NetworkResult.Error(parseErrorMessage(response.errorBody()?.string(), response.code()))
                }
            }

            // iOS pre-check: skip the request when the server reports loaded.
            val status = fetchModelsStatusSnapshotSafe()
            if (status != null &&
                (status.contains(modelId) || modelAliasMap[modelId]?.let { status.contains(it) } == true)
            ) {
                return@withContext NetworkResult.Success(Unit)
            }

            var failure = executeModelActionLadder(modelId, "load", LOAD_ACTION_TIMEOUT_MS)
            if (failure != null && (failure.code == 404 || failure.code == 405)) {
                val mapped = modelAliasMap[modelId]
                if (mapped != null && mapped != modelId) {
                    // iOS: retry once against the alias-mapped target id.
                    failure = executeModelActionLadder(mapped, "load", LOAD_ACTION_TIMEOUT_MS)
                }
            }
            if (failure == null) {
                NetworkResult.Success(Unit)
            } else {
                NetworkResult.Error(parseErrorMessage(failure.errorBody, failure.code))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            NetworkResult.Error("Error loading model: ${e.localizedMessage}")
        }
    }

    private fun parseErrorMessage(errorBody: String?, responseCode: Int): String {
        if (errorBody.isNullOrBlank()) {
            return "Server error (HTTP $responseCode)"
        }
        
        try {
            val jsonObject = gson.fromJson(errorBody, com.google.gson.JsonObject::class.java)
            if (jsonObject != null) {
                if (jsonObject.has("error")) {
                    val errorElem = jsonObject.get("error")
                    if (errorElem.isJsonObject) {
                        val errorObj = errorElem.asJsonObject
                        if (errorObj.has("message")) {
                            val msg = errorObj.get("message").asString
                            if (msg.isNotBlank()) return formatUserFriendlyError(msg, responseCode)
                        }
                    } else if (errorElem.isJsonPrimitive) {
                        val msg = errorElem.asString
                        if (msg.isNotBlank()) return formatUserFriendlyError(msg, responseCode)
                    }
                }
                if (jsonObject.has("message")) {
                    val msg = jsonObject.get("message").asString
                    if (msg.isNotBlank()) return formatUserFriendlyError(msg, responseCode)
                }
            }
        } catch (e: Exception) {
            // Not a JSON object
        }
        
        return formatUserFriendlyError(errorBody, responseCode)
    }

    private fun formatUserFriendlyError(rawMessage: String, responseCode: Int): String {
        val lowerMessage = rawMessage.lowercase()
        val isResourceIssue = lowerMessage.contains("memory") ||
                lowerMessage.contains("allocate") ||
                lowerMessage.contains("allocation") ||
                lowerMessage.contains("resource") ||
                lowerMessage.contains("vram") ||
                lowerMessage.contains("ram") ||
                lowerMessage.contains("gpu") ||
                lowerMessage.contains("oom") ||
                lowerMessage.contains("capacity")

        if (isResourceIssue) {
            return "Not enough resources to load the model. The model exceeds the available VRAM or RAM on the server.\n\n" +
                    "To fix this, try:\n" +
                    "• Choosing a smaller quantization (e.g., Q4_K_M or Q3_K_S)\n" +
                    "• Reducing the context length or GPU offload layers\n" +
                    "• Unloading any currently loaded models first"
        }

        val cleanMsg = if (rawMessage.length > 200) rawMessage.take(200) + "..." else rawMessage
        return "Failed to load model: $cleanMsg"
    }

    /**
     * Phase 6.1 (iOS `HomeAIClient.unloadModel` parity): ladder + alias
     * retry; the status pre-check skips the request when the model is
     * already unloaded, and HTTP 400 is treated as already-unloaded
     * (graceful success). LM Studio keeps its single endpoint (6.5).
     */
    suspend fun unloadModel(instanceId: String): NetworkResult<Unit> = withContext(Dispatchers.IO) {
        try {
            if (!isOmlxBackend) {
                val response = apiService.unloadModelLmStudio(ModelUnloadRequest(instanceId))
                return@withContext if (response.isSuccessful) {
                    NetworkResult.Success(Unit)
                } else {
                    NetworkResult.Error("Failed to unload model: ${response.code()}")
                }
            }

            // iOS pre-check: skip when the server reports already unloaded.
            val status = fetchModelsStatusSnapshotSafe()
            if (status != null) {
                val isLoaded = status.contains(instanceId) ||
                        modelAliasMap[instanceId]?.let { status.contains(it) } == true
                if (!isLoaded) return@withContext NetworkResult.Success(Unit)
            }

            var failure = executeModelActionLadder(instanceId, "unload", UNLOAD_ACTION_TIMEOUT_MS)
            if (failure != null && (failure.code == 404 || failure.code == 405)) {
                val mapped = modelAliasMap[instanceId]
                if (mapped != null && mapped != instanceId) {
                    failure = executeModelActionLadder(mapped, "unload", UNLOAD_ACTION_TIMEOUT_MS)
                }
            }
            when {
                failure == null -> NetworkResult.Success(Unit)
                // iOS: HTTP 400 on unload = already unloaded; handled gracefully.
                failure.code == 400 -> NetworkResult.Success(Unit)
                else -> NetworkResult.Error(parseErrorMessage(failure.errorBody, failure.code))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            NetworkResult.Error("Error unloading model: ${e.localizedMessage}")
        }
    }

    /**
     * Phase 6.1 (iOS `HomeAIClient.deleteModel` parity): DELETE ladder with
     * seven fallback variants (oMLX `admin/api/hf/models` first). LM Studio
     * keeps the plain `v1/models/{id}` delete (6.5).
     */
    suspend fun deleteModel(modelId: String): NetworkResult<Unit> = withContext(Dispatchers.IO) {
        try {
            if (!isOmlxBackend) {
                val response = apiService.deleteModel(modelId)
                return@withContext if (response.isSuccessful) {
                    NetworkResult.Success(Unit)
                } else {
                    NetworkResult.Error("Failed to delete model: ${response.code()}")
                }
            }
            val failure = executeDeleteLadder(modelId)
            if (failure == null) {
                NetworkResult.Success(Unit)
            } else {
                NetworkResult.Error(parseErrorMessage(failure.errorBody, failure.code))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            NetworkResult.Error("Error deleting model: ${e.localizedMessage}")
        }
    }

    // ---------------------------------------------------------------------
    // Phase 6.1: endpoint ladders (iOS HomeAIClient parity)
    // ---------------------------------------------------------------------

    /** A failed ladder run: the primary endpoint's HTTP code + error body. */
    private data class LadderFailure(val code: Int, val errorBody: String?)

    /**
     * iOS `executeModelAction` parity: POST `v1/models/{id}/{action}` with a
     * `{"model": id}` body; on 404/405 walk the four fallback variants in
     * iOS order. Returns null on success, otherwise the primary failure.
     * Primary network/timeout errors propagate; fallback errors are
     * swallowed (iOS `try?` on fallbacks).
     */
    private suspend fun executeModelActionLadder(
        targetId: String,
        action: String,
        timeoutMs: Long
    ): LadderFailure? {
        val encodedId = encodeModelPath(targetId)
        val body = ModelLoadRequest(targetId)

        val primary = withCallTimeout(timeoutMs) {
            if (action == "load") apiService.loadModelV1Path(encodedId, body)
            else apiService.unloadModelV1Path(encodedId, body)
        }
        if (primary.isSuccessful) return null

        if (primary.code() == 404 || primary.code() == 405) {
            val fallbacks: List<suspend () -> retrofit2.Response<Unit>> = if (action == "load") listOf(
                { withCallTimeout(timeoutMs) { apiService.loadModelV1Action(body) } },
                { withCallTimeout(timeoutMs) { apiService.loadModelApiV1Action(body) } },
                { withCallTimeout(timeoutMs) { apiService.loadModelOmlx(encodedId) } },
                { withCallTimeout(timeoutMs) { apiService.loadModelApiPath(encodedId, body) } }
            ) else listOf(
                { withCallTimeout(timeoutMs) { apiService.unloadModelV1Action(body) } },
                { withCallTimeout(timeoutMs) { apiService.unloadModelApiV1Action(body) } },
                { withCallTimeout(timeoutMs) { apiService.unloadModelOmlx(encodedId) } },
                { withCallTimeout(timeoutMs) { apiService.unloadModelApiPath(encodedId, body) } }
            )
            for (fallback in fallbacks) {
                val succeeded = try {
                    fallback().isSuccessful
                } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                    false
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false // iOS ignores fallback failures
                }
                if (succeeded) return null
            }
        }
        return LadderFailure(primary.code(), safeErrorBody(primary))
    }

    /** iOS `deleteModel` parity: primary DELETE + seven fallback variants. */
    private suspend fun executeDeleteLadder(modelId: String): LadderFailure? {
        val encodedId = encodeModelPath(modelId)
        // iOS shortName = path segment after the last "/".
        val shortName = encodeModelPath(modelId.substringAfterLast('/'))

        val primary = withCallTimeout(DELETE_ACTION_TIMEOUT_MS) { apiService.deleteModel(encodedId) }
        if (primary.isSuccessful) return null

        if (primary.code() == 404 || primary.code() == 405) {
            val fallbacks: List<suspend () -> retrofit2.Response<Unit>> = listOf(
                { withCallTimeout(DELETE_ACTION_TIMEOUT_MS) { apiService.deleteModelHf(shortName) } },
                { withCallTimeout(DELETE_ACTION_TIMEOUT_MS) { apiService.deleteModelHf(encodedId) } },
                { withCallTimeout(DELETE_ACTION_TIMEOUT_MS) { apiService.deleteModelOmlx(encodedId) } },
                { withCallTimeout(DELETE_ACTION_TIMEOUT_MS) { apiService.deleteModelOmlx(shortName) } },
                { withCallTimeout(DELETE_ACTION_TIMEOUT_MS) { apiService.deleteModelV1Delete(encodedId) } },
                { withCallTimeout(DELETE_ACTION_TIMEOUT_MS) { apiService.deleteModelV1DeleteAction() } },
                { withCallTimeout(DELETE_ACTION_TIMEOUT_MS) { apiService.deleteModelApiV1(encodedId) } }
            )
            for (fallback in fallbacks) {
                val succeeded = try {
                    fallback().isSuccessful
                } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                    false
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false // iOS ignores fallback failures
                }
                if (succeeded) return null
            }
        }
        return LadderFailure(primary.code(), safeErrorBody(primary))
    }

    /**
     * Percent-encodes each "/"-separated path segment. iOS
     * `addingPercentEncoding(withAllowedCharacters: .urlPathAllowed)` keeps
     * "/" unencoded and leaves the sub-delims/unreserved set literal, so
     * model ids like "org/model-name" survive; spaces and other specials
     * become %XX (with + folded back to %20).
     */
    private fun encodeModelPath(modelId: String): String =
        modelId.split("/").joinToString("/") { segment ->
            java.net.URLEncoder.encode(segment, "UTF-8")
                .replace("+", "%20")
                // Restore iOS urlPathAllowed literal chars URLEncoder escaped.
                .replace("%7E", "~").replace("%21", "!").replace("%24", "$")
                .replace("%26", "&").replace("%27", "'").replace("%28", "(")
                .replace("%29", ")").replace("%2C", ",").replace("%3B", ";")
                .replace("%3D", "=").replace("%3A", ":").replace("%40", "@")
        }

    /** Phase 6.1 pre-check helper: loaded-id set, or null if status unavailable. */
    private suspend fun fetchModelsStatusSnapshotSafe(): Set<String>? = try {
        val response = apiService.getModelsStatus()
        if (response.isSuccessful) parseModelsStatusSnapshot(response.body())?.first else null
    } catch (e: Exception) {
        null
    }

    private fun safeErrorBody(response: retrofit2.Response<*>): String? = try {
        response.errorBody()?.string()
    } catch (e: Exception) {
        null
    }

    /** Per-call timeout wrapper mirroring iOS `timeoutInterval` values. */
    private suspend fun <T> withCallTimeout(timeoutMs: Long, block: suspend () -> T): T =
        try {
            kotlinx.coroutines.withTimeout(timeoutMs) { block() }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw IOException("Server did not respond within ${timeoutMs}ms")
        }

    // ---------------------------------------------------------------------
    // Phase 6.2/6.3: oMLX per-model settings + profiles
    // ---------------------------------------------------------------------

    /**
     * Outcome of a settings save. [serverConfirmed] is false when the server
     * PUT failed but the settings were still cached locally (iOS keeps the
     * local cache authoritative in that case and shows a warning-styled
     * success message).
     */
    data class ModelSettingsSaveResult(val settings: OmlxModelSettings, val serverConfirmed: Boolean)

    /**
     * Phase 6.2 (iOS `updateModelSettings` parity): PUT the settings, retry
     * once with the original id on 404, and cache the decoded settings
     * under BOTH the requested id and the alias target (iOS dual-key
     * cache). Local caching happens even when the server call fails.
     */
    suspend fun updateModelSettings(
        modelId: String,
        settings: OmlxModelSettings
    ): ModelSettingsSaveResult = withContext(Dispatchers.IO) {
        val targetId = modelAliasMap[modelId] ?: modelId
        // `active_profile_name` is client-side badge state; the oMLX settings
        // schema rejects it as an extra input (HTTP 422), so strip it from the
        // wire payload while keeping it in the local cache.
        val wireSettings = settings.copy(activeProfileName = null)
        try {
            val response = withCallTimeout(MODEL_SETTINGS_TIMEOUT_MS) {
                apiService.updateModelSettings(encodeModelPath(targetId), wireSettings)
            }
            if (response.isSuccessful) {
                // The server never echoes active_profile_name back; preserve it.
                val updated = (response.body()?.settings ?: settings)
                    .copy(activeProfileName = settings.activeProfileName)
                cacheModelSettings(modelId, targetId, updated)
                return@withContext ModelSettingsSaveResult(updated, serverConfirmed = true)
            }
            if (response.code() == 404 && targetId != modelId) {
                val altResponse = withCallTimeout(MODEL_SETTINGS_TIMEOUT_MS) {
                    apiService.updateModelSettings(encodeModelPath(modelId), wireSettings)
                }
                if (altResponse.isSuccessful) {
                    val updated = (altResponse.body()?.settings ?: settings)
                        .copy(activeProfileName = settings.activeProfileName)
                    preferencesManager.saveModelSettings(modelId, updated)
                    return@withContext ModelSettingsSaveResult(updated, serverConfirmed = true)
                }
            }
            // iOS: server PUT failed → local cache still wins.
            preferencesManager.saveModelSettings(modelId, settings)
            ModelSettingsSaveResult(settings, serverConfirmed = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Network failure: still cache locally (iOS parity).
            preferencesManager.saveModelSettings(modelId, settings)
            ModelSettingsSaveResult(settings, serverConfirmed = false)
        }
    }

    /**
     * Phase 6.3 (iOS `fetchModelProfiles` parity): GET the profiles list.
     * Non-2xx responses yield an empty list — profiles are best-effort and
     * must never break the settings sheet.
     */
    suspend fun fetchModelProfiles(modelId: String): List<OmlxProfile> = withContext(Dispatchers.IO) {
        val targetId = modelAliasMap[modelId] ?: modelId
        try {
            val response = withCallTimeout(MODEL_PROFILES_TIMEOUT_MS) {
                apiService.fetchModelProfiles(encodeModelPath(targetId))
            }
            if (!response.isSuccessful) return@withContext emptyList()
            response.body()?.profiles ?: emptyList()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Phase 6.3 (iOS `applyModelProfile` parity): POST profile apply. */
    suspend fun applyModelProfile(modelId: String, profileName: String): NetworkResult<OmlxModelSettings> =
        withContext(Dispatchers.IO) {
            val targetId = modelAliasMap[modelId] ?: modelId
            try {
                val response = withCallTimeout(MODEL_SETTINGS_TIMEOUT_MS) {
                    apiService.applyModelProfile(encodeModelPath(targetId), encodeModelPath(profileName))
                }
                if (!response.isSuccessful) {
                    return@withContext NetworkResult.Error("Server returned code ${response.code()}")
                }
                val updated = response.body()?.settings
                if (updated != null) {
                    cacheModelSettings(modelId, targetId, updated)
                    NetworkResult.Success(updated)
                } else {
                    // iOS: no settings in the body → fall back to cached settings.
                    val cached = preferencesManager.getModelSettings(modelId)
                    if (cached != null) {
                        NetworkResult.Success(cached)
                    } else {
                        NetworkResult.Error("Profile applied but the server returned no settings")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NetworkResult.Error("Error applying profile: ${e.localizedMessage}")
            }
        }

    /** Phase 6.2 (iOS `resetModelSettings` parity): POST settings reset. */
    suspend fun resetModelSettings(modelId: String): NetworkResult<OmlxModelSettings> =
        withContext(Dispatchers.IO) {
            val targetId = modelAliasMap[modelId] ?: modelId
            try {
                val response = withCallTimeout(MODEL_SETTINGS_TIMEOUT_MS) {
                    apiService.resetModelSettings(encodeModelPath(targetId))
                }
                if (!response.isSuccessful) {
                    return@withContext NetworkResult.Error("Server returned code ${response.code()}")
                }
                val updated = response.body()?.settings ?: OmlxModelSettings(modelAlias = modelId)
                cacheModelSettings(modelId, targetId, updated)
                NetworkResult.Success(updated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NetworkResult.Error("Error resetting settings: ${e.localizedMessage}")
            }
        }

    /** iOS dual-key cache: save under both the requested id and alias target. */
    private fun cacheModelSettings(modelId: String, targetId: String, settings: OmlxModelSettings) {
        preferencesManager.saveModelSettings(modelId, settings)
        if (targetId != modelId) preferencesManager.saveModelSettings(targetId, settings)
    }


    companion object {
        /** How often the in-flight partial assistant text is persisted to Room (Phase 2.2). */
        const val PARTIAL_PERSIST_INTERVAL_MS = 500L

        /** Phase 6.1/6.2: per-call timeouts mirroring iOS `timeoutInterval`s. */
        const val LOAD_ACTION_TIMEOUT_MS = 60_000L
        const val UNLOAD_ACTION_TIMEOUT_MS = 30_000L
        const val DELETE_ACTION_TIMEOUT_MS = 30_000L
        const val MODEL_SETTINGS_TIMEOUT_MS = 15_000L
        const val MODEL_PROFILES_TIMEOUT_MS = 10_000L

        /** Phase 4.4: iOS parity — trash retention before auto-purge. */
        const val PURGE_AFTER_MS = 30L * 24 * 60 * 60 * 1000

        /** Phase 4.2: cap merged search results (titles + message hits). */
        const val MAX_SEARCH_RESULTS = 50
    }


}
