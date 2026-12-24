package es.zombielawng.nom.homeandi.ui.chat

import es.zombielawng.nom.homeandi.data.AttachmentRecord
import es.zombielawng.nom.homeandi.data.local.ChatMessageEntity
import es.zombielawng.nom.homeandi.data.local.ChatSessionEntity
import es.zombielawng.nom.homeandi.data.remote.ModelData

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
    val streamingReasoning: String = ""
)
