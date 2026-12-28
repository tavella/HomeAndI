package es.zombielawng.nom.homeandi.ui.trash

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import es.zombielawng.nom.homeandi.HomeAndIApplication
import es.zombielawng.nom.homeandi.data.local.ChatSessionEntity
import es.zombielawng.nom.homeandi.data.repository.ChatRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Phase 4.4: Deleted Chats screen state (iOS `DeletedChatsView` parity) —
 * trashed sessions with restore / delete-now / delete-all actions.
 */
class TrashViewModel(
    private val repository: ChatRepository
) : ViewModel() {

    val trashedSessions: StateFlow<List<ChatSessionEntity>> =
        repository.getTrashedSessions()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun restoreSession(sessionId: String) {
        viewModelScope.launch { repository.restoreSession(sessionId) }
    }

    fun deleteSessionPermanently(sessionId: String) {
        viewModelScope.launch { repository.deleteSession(sessionId) }
    }

    fun deleteAll() {
        viewModelScope.launch { repository.deleteAllTrashedSessions() }
    }

    class Factory(private val application: Application) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            val app = application as HomeAndIApplication
            return TrashViewModel(app.repository) as T
        }
    }
}