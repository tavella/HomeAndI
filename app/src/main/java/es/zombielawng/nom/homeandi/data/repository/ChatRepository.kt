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
    private val context: Context? = null
) {
    private val gson = Gson()
    private var isOmlxBackend: Boolean = false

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
     * any `fetch_web_data` tool calls, re-stream, until a text-only response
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

        while (loopCount < maxLoops) {
            loopCount++
            val historyEntities = chatMessageDao.getMessagesForSessionSync(sessionId)
            val apiMessages = buildBudgetedApiMessages(
                historyEntities, model, isSearchAllowed, session?.systemPromptPresetId
            )

            val request = ChatCompletionRequest(
                model = model,
                messages = apiMessages,
                temperature = 0.7,
                tools = if (isSearchAllowed) listOf(fetchWebDataTool) else null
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
                        toolCallsJson = gson.toJson(outcome.toolCalls)
                    )
                )

                // Process each tool call
                for (toolCall in outcome.toolCalls) {
                    if (toolCall.function.name == "fetch_web_data") {
                        send(GenerationEvent.ToolCallStarted(sessionId, "fetch_web_data"))
                        val url = parseUrlFromArgs(toolCall.function.arguments)
                        val toolResultText = if (!url.isNullOrBlank()) {
                            executeFetchWebData(url)
                        } else {
                            "Error: URL not found or invalid format in tool arguments."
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
                                name = "fetch_web_data"
                            )
                        )
                        send(
                            GenerationEvent.ToolCallEnded(
                                sessionId,
                                "fetch_web_data",
                                success = !toolResultText.startsWith("Error")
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
                        status = "SENT"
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
        val toolCalls: List<ChatToolCall>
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
                    status = status
                )
            )
        }

        var lastError: IOException? = null
        for (attempt in 1..2) {
            content.setLength(0)
            reasoning.setLength(0)
            toolCalls.clear()
            emittedAnything = false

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
                        is SseEvent.UsageEvent, is SseEvent.Done -> Unit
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
                    }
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

    private val fetchWebDataTool = ChatToolDefinition(
        type = "function",
        function = ChatFunctionDefinition(
            name = "fetch_web_data",
            description = "Fetches the raw text content or HTML from a given URL to retrieve up-to-date information.",
            parameters = ChatFunctionParameters(
                type = "object",
                properties = mapOf(
                    "url" to ChatFunctionProperty(
                        type = "string",
                        description = "The absolute URL to fetch (e.g., https://example.com/api/data or https://news.ycombinator.com)."
                    )
                ),
                required = listOf("url")
            )
        )
    )

    private val nativeHttpClient = okhttp3.OkHttpClient.Builder()
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    private suspend fun executeFetchWebData(urlStr: String): String = withContext(Dispatchers.IO) {
        try {
            val request = okhttp3.Request.Builder()
                .url(urlStr)
                .header("User-Agent", "Mozilla/5.0 (Android; Mobile; rv:100.0) Gecko/100.0 Firefox/100.0")
                .build()
            nativeHttpClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: ""
                    val cleanText = cleanHtml(body)
                    if (cleanText.length > 8000) {
                        cleanText.take(8000) + "\n... [Content Truncated] ..."
                    } else {
                        cleanText
                    }
                } else {
                    "Error: HTTP ${response.code} trying to fetch $urlStr"
                }
            }
        } catch (e: Exception) {
            "Error fetching URL: ${e.localizedMessage ?: e.message ?: "Unknown error"}"
        }
    }

    private fun cleanHtml(html: String): String {
        var text = html.replace(Regex("<script[\\s\\S]*?>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), "")
        text = text.replace(Regex("<style[\\s\\S]*?>[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), "")
        text = text.replace(Regex("<[\\s\\S]*?>"), " ")
        text = text.replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
        
        val lines = text.split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return lines.joinToString("\n")
    }

    private fun parseUrlFromArgs(argsString: String): String? {
        try {
            val jsonObject = gson.fromJson(argsString, com.google.gson.JsonObject::class.java)
            if (jsonObject.has("url")) {
                return jsonObject.get("url").asString
            }
        } catch (e: Exception) {
            val pattern = java.util.regex.Pattern.compile("https?://\\S+")
            val matcher = pattern.matcher(argsString)
            if (matcher.find()) {
                var url = matcher.group()
                url = url.trim { it == '"' || it == '}' || it == ']' || it == ' ' || it == '\'' || it == ',' }
                return url
            }
        }
        return null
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
        systemPromptPresetId: String? = null
    ): List<ApiMessage> {
        val systemPrompt = buildSystemPrompt(model, isSearchAllowed, systemPromptPresetId)
        val historyMessages = buildHistoryMessages(historyEntities)
        val maxContext = ContextBudgeter.resolveMaxContext(
            lastKnownModels.find { it.id == model }?.maxContextLength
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
        ContextBudgeter.estimateTokenCount(gson.toJson(listOf(fetchWebDataTool)))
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
                You have access to a tool named `fetch_web_data`.
                You MUST use it when the user asks for up-to-date information, search queries, real-time facts, news, or the contents of a specific web URL.
                To retrieve web data, call the `fetch_web_data` tool with the absolute target URL.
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
     * Executes ping/connectivity test against HomeAndI server (/v1/models).
     */
    private fun parseOmlxLoadedModelIds(jsonElement: com.google.gson.JsonElement?): Set<String> {
        val loadedIds = mutableSetOf<String>()
        if (jsonElement == null) return loadedIds
        try {
            if (jsonElement.isJsonObject) {
                val rootObj = jsonElement.asJsonObject
                val modelsArray = when {
                    rootObj.has("models") && rootObj.get("models").isJsonArray -> rootObj.getAsJsonArray("models")
                    rootObj.has("data") && rootObj.get("data").isJsonArray -> rootObj.getAsJsonArray("data")
                    else -> null
                }
                if (modelsArray != null) {
                    for (element in modelsArray) {
                        if (element.isJsonObject) {
                            val obj = element.asJsonObject
                            val id = obj.get("id")?.asString
                            val loaded = obj.get("loaded")?.asBoolean ?: false
                            if (id != null && loaded) {
                                loadedIds.add(id)
                            }
                        }
                    }
                } else {
                    val id = rootObj.get("id")?.asString
                    val loaded = rootObj.get("loaded")?.asBoolean ?: false
                    if (id != null && loaded) {
                        loadedIds.add(id)
                    }
                }
            } else if (jsonElement.isJsonArray) {
                val array = jsonElement.asJsonArray
                for (element in array) {
                    if (element.isJsonObject) {
                        val obj = element.asJsonObject
                        val id = obj.get("id")?.asString
                        val loaded = obj.get("loaded")?.asBoolean ?: false
                        if (id != null && loaded) {
                            loadedIds.add(id)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            // Ignore parse errors
        }
        return loadedIds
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
                    val loadedIds = try {
                        val statusResponse = apiService.getModelsStatus()
                        if (statusResponse.isSuccessful) {
                            parseOmlxLoadedModelIds(statusResponse.body())
                        } else emptySet()
                    } catch (e: Exception) {
                        emptySet()
                    }

                    rawModels.map { model ->
                        model.copy(_isOmlxLoaded = loadedIds.contains(model.id))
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

    suspend fun loadModel(modelId: String): NetworkResult<Unit> = withContext(Dispatchers.IO) {
        try {
            val response = if (isOmlxBackend) {
                apiService.loadModelOmlx(modelId)
            } else {
                apiService.loadModelLmStudio(ModelLoadRequest(modelId))
            }
            if (response.isSuccessful) {
                NetworkResult.Success(Unit)
            } else {
                val errorBodyStr = response.errorBody()?.string()
                val parsedErrorMsg = parseErrorMessage(errorBodyStr, response.code())
                NetworkResult.Error(parsedErrorMsg)
            }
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

    suspend fun unloadModel(instanceId: String): NetworkResult<Unit> = withContext(Dispatchers.IO) {
        try {
            val response = if (isOmlxBackend) {
                apiService.unloadModelOmlx(instanceId)
            } else {
                apiService.unloadModelLmStudio(ModelUnloadRequest(instanceId))
            }
            if (response.isSuccessful) {
                NetworkResult.Success(Unit)
            } else {
                NetworkResult.Error("Failed to unload model: ${response.code()}")
            }
        } catch (e: Exception) {
            NetworkResult.Error("Error unloading model: ${e.localizedMessage}")
        }
    }

    suspend fun deleteModel(modelId: String): NetworkResult<Unit> = withContext(Dispatchers.IO) {
        try {
            val response = if (isOmlxBackend) {
                apiService.deleteModelOmlx(modelId)
            } else {
                apiService.deleteModel(modelId)
            }
            if (response.isSuccessful) {
                NetworkResult.Success(Unit)
            } else {
                NetworkResult.Error("Failed to delete model: ${response.code()}")
            }
        } catch (e: Exception) {
            NetworkResult.Error("Error deleting model: ${e.localizedMessage}")
        }
    }


    companion object {
        /** How often the in-flight partial assistant text is persisted to Room (Phase 2.2). */
        const val PARTIAL_PERSIST_INTERVAL_MS = 500L

        /** Phase 4.4: iOS parity — trash retention before auto-purge. */
        const val PURGE_AFTER_MS = 30L * 24 * 60 * 60 * 1000

        /** Phase 4.2: cap merged search results (titles + message hits). */
        const val MAX_SEARCH_RESULTS = 50
    }


}
