package es.zombielawng.nom.homeandi.ui.chat

import es.zombielawng.nom.homeandi.data.AttachmentRecord
import es.zombielawng.nom.homeandi.data.local.ChatMessageEntity
import es.zombielawng.nom.homeandi.data.local.ChatSessionEntity
import es.zombielawng.nom.homeandi.data.remote.ModelData
import es.zombielawng.nom.homeandi.data.search.ConversationSearchResult

data class ChatScreenState(
    val activeSession: ChatSessionEntity? = null,
    val sessions: List<ChatSessionEntity> = emptyList(),
    val messages: List<ChatMessageEntity> = emptyList(),
    val isGenerating: Boolean = false,
    val isAnySessionGenerating: Boolean = false,
    val generatingSessionId: String? = null,
    val errorMessage: String? = null,
    val pendingAttachments: List<AttachmentRecord> = emptyList(),
    val viewingAttachment: AttachmentRecord? = null,
    val loadedModels: List<ModelData> = emptyList(),
    val availableModels: List<ModelData> = emptyList(),
    val isModelActionLoading: Boolean = false,
    val isScreenshotsEnabled: Boolean = true,
    val isWebSearchActive: Boolean = false,
    val isWebSearchEnabled: Boolean = false,
    /** Session currently receiving streamed tokens (from GenerationBus), if any. */
    val streamingSessionId: String? = null,
    /** Accumulated live content of the streaming response. */
    val streamingContent: String = "",
    /** Accumulated live reasoning (reasoning_content) of the streaming response. */
    val streamingReasoning: String = "",
    /** Phase 7.3: true while a web_search tool call is in flight (iOS `isSearchingWeb`). */
    val isSearchingWeb: Boolean = false,
    /** Phase 7.3: live web-search status text (iOS `webSearchStatus`). */
    val webSearchStatus: String? = null,
    /** Phase 4.2: raw search text entered in the drawer's search field. */
    val searchQuery: String = "",
    /** Phase 4.2: merged title + body search results (timestamp DESC). */
    val searchResults: List<ConversationSearchResult> = emptyList(),
    /** Phase 4.2: true while a debounced search is in flight. */
    val isSearching: Boolean = false,
    /** Phase 4.3: message the user jumped to from a search result (flash highlight). */
    val jumpToMessageId: String? = null,
    /** Phase 8.7: active MCP tool call status (iOS `activeToolCallStatus` parity). */
    val activeToolCallStatus: ActiveToolCallStatus? = null
)

/**
 * Phase 8.7: active tool call status for the pill UI (iOS `ActiveToolCallStatus`
 * parity). Emitted by GenerationBus ToolCallStarted/Ended events.
 */
data class ActiveToolCallStatus(
    val sessionId: String,
    val toolName: String,
    val isActive: Boolean,
    val startTimeMs: Long = System.currentTimeMillis()
)
