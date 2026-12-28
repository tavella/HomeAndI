package es.zombielawng.nom.homeandi.data

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Live generation events flowing from [es.zombielawng.nom.homeandi.data.worker.ChatWorker]
 * (via ChatRepository.streamSendMessage) to the UI.
 *
 * Process-wide singleton (Phase 2.2): the Worker and the ViewModel live in the
 * same process, so a plain object is sufficient. Deltas are incremental
 * (per SSE chunk); consumers accumulate.
 */
sealed class GenerationEvent {
    /** Incremental text delta. [content] and [reasoning] are never both non-empty in one event. */
    data class Delta(val sessionId: String, val content: String = "", val reasoning: String = "") : GenerationEvent()
    data class ToolCallStarted(val sessionId: String, val toolName: String) : GenerationEvent()
    data class ToolCallEnded(val sessionId: String, val toolName: String, val success: Boolean) : GenerationEvent()
    /** Phase 7.3: a web_search tool call started; carries the live status text. */
    data class WebSearchStarted(val sessionId: String, val status: String) : GenerationEvent()
    /** Phase 7.3: the web_search tool call finished (success or graceful failure). */
    data class WebSearchFinished(val sessionId: String) : GenerationEvent()
    data class Done(val sessionId: String) : GenerationEvent()
    data class Error(val sessionId: String, val message: String) : GenerationEvent()
    data class Cancelled(val sessionId: String) : GenerationEvent()
}

object GenerationBus {

    /**
     * Buffer generously: token deltas can outrun a momentarily stalled UI
     * collector; dropping tokens would corrupt the visible transcript.
     */
    private val _events = MutableSharedFlow<GenerationEvent>(
        replay = 0,
        extraBufferCapacity = 512
    )

    val events: SharedFlow<GenerationEvent> = _events.asSharedFlow()

    fun emit(event: GenerationEvent) {
        _events.tryEmit(event)
    }
}