package es.zombielawng.nom.homeandi.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "chat_sessions")
data class ChatSessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val modelName: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val screenshotPath: String? = null,
    /** Phase 4.4 soft delete (iOS parity: Conversation.isTrashed). */
    val isTrashed: Boolean = false,
    /** When the session moved to the trash; null while not trashed. */
    val trashedAt: Long? = null,
    /**
     * Phase 5.4: per-session persona (iOS `Conversation.systemPromptPresetId`
     * parity). NULL keeps the legacy per-model `system_prompt_<model>` pref
     * path; non-NULL resolves to a row in `prompt_presets` at send time.
     */
    val systemPromptPresetId: String? = null
)

@Entity(
    tableName = "chat_messages",
    foreignKeys = [
        ForeignKey(
            entity = ChatSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["sessionId"])]
)
data class ChatMessageEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val role: String, // "system", "user", "assistant"
    val content: String,
    val attachmentPathsJson: String = "[]", // Serialized JSON array of file paths / URIs
    val timestamp: Long = System.currentTimeMillis(),
    val status: String = "SENT", // "SENT", "PENDING", "ERROR"
    val groundingMetadataJson: String? = null,
    val toolCallId: String? = null,
    val toolCallsJson: String? = null,
    val name: String? = null,
    /** Server-reported usage from `stream_options.include_usage` (iOS `tokenCount` parity). NULL when the server omits usage. */
    val promptTokens: Int? = null,
    val completionTokens: Int? = null
)

@Dao
interface ChatSessionDao {
    @Query("SELECT * FROM chat_sessions WHERE isTrashed = 0 ORDER BY updatedAt DESC")
    fun getActiveSessions(): Flow<List<ChatSessionEntity>>

    /** One-shot snapshot of active sessions (search title matching, export). */
    @Query("SELECT * FROM chat_sessions WHERE isTrashed = 0 ORDER BY updatedAt DESC")
    suspend fun getActiveSessionsOnce(): List<ChatSessionEntity>

    /** One-shot snapshot of ALL sessions including trashed (export). */
    @Query("SELECT * FROM chat_sessions ORDER BY updatedAt DESC")
    suspend fun getAllSessionsOnce(): List<ChatSessionEntity>

    /** Phase 4.4: trashed sessions, newest-trash first. */
    @Query("SELECT * FROM chat_sessions WHERE isTrashed = 1 ORDER BY trashedAt DESC")
    fun getTrashedSessions(): Flow<List<ChatSessionEntity>>

    /** One-shot snapshot of trashed sessions (Delete All, purge). */
    @Query("SELECT * FROM chat_sessions WHERE isTrashed = 1 ORDER BY trashedAt DESC")
    suspend fun getTrashedSessionsOnce(): List<ChatSessionEntity>

    /**
     * Phase 4.4: auto-purge. Trashed before [cutoff] AND (trashedAt set or NULL).
     * NULL trashedAt rows are purged only when older than the cutoff, since the
     * fallback would otherwise wipe every pre-migration trash entry instantly;
     * callers pass [fallbackCutoff] = now − 30 days for that case.
     */
    @Query("DELETE FROM chat_sessions WHERE isTrashed = 1 AND (trashedAt IS NOT NULL AND trashedAt < :cutoff OR trashedAt IS NULL AND updatedAt < :fallbackCutoff)")
    suspend fun deletePurgedSessions(cutoff: Long, fallbackCutoff: Long): Int

    @Query("SELECT * FROM chat_sessions WHERE id = :sessionId LIMIT 1")
    suspend fun getSessionById(sessionId: String): ChatSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSession(session: ChatSessionEntity)

    @Update
    suspend fun updateSession(session: ChatSessionEntity)

    @Delete
    suspend fun deleteSession(session: ChatSessionEntity)

    @Query("DELETE FROM chat_sessions")
    suspend fun clearAllSessions()
}

@Dao
interface ChatMessageDao {
    @Query("SELECT * FROM chat_messages WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    fun getMessagesForSession(sessionId: String): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    suspend fun getMessagesForSessionSync(sessionId: String): List<ChatMessageEntity>

    /**
     * Every message of every non-trashed session, newest first — the source
     * set for the Phase 4.1 Kotlin-side search scan (iOS parity: the iOS
     * service scans all message contents in memory too; see AppDatabase note).
     */
    @Query(
        "SELECT m.* FROM chat_messages m JOIN chat_sessions s ON s.id = m.sessionId " +
                "WHERE s.isTrashed = 0 ORDER BY m.timestamp DESC"
    )
    suspend fun getAllActiveMessagesOnce(): List<ChatMessageEntity>

    /** Newest message content of a session (search-result snippet source, iOS
     *  `lastMessageSnippet` parity). */
    @Query("SELECT content FROM chat_messages WHERE sessionId = :sessionId ORDER BY timestamp DESC LIMIT 1")
    suspend fun getLatestMessageContent(sessionId: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: ChatMessageEntity)

    @Query("UPDATE chat_messages SET status = :status, content = COALESCE(:content, content) WHERE id = :messageId")
    suspend fun updateMessageStatus(messageId: String, status: String, content: String? = null)

    @Query("DELETE FROM chat_messages WHERE sessionId = :sessionId")
    suspend fun deleteMessagesForSession(sessionId: String)

    @Delete
    suspend fun deleteMessages(messages: List<ChatMessageEntity>)
}
