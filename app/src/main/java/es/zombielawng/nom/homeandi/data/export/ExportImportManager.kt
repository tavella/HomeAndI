package es.zombielawng.nom.homeandi.data.export

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import es.zombielawng.nom.homeandi.data.local.ChatMessageDao
import es.zombielawng.nom.homeandi.data.local.ChatMessageEntity
import es.zombielawng.nom.homeandi.data.local.ChatSessionDao
import es.zombielawng.nom.homeandi.data.local.ChatSessionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Phase 4.5 (plan D1): interim JSON bridge for moving conversations between
 * iOS and Android. iOS has no export feature, so this format is defined here
 * and kept deliberately simple + stable.
 *
 * Design decisions:
 *  - ALL sessions are exported, including trashed ones (flags preserved);
 *  - attachments are exported as path strings — file bytes are NOT embedded,
 *    so a same-device round trip keeps attachment paths valid;
 *  - import remaps session + message UUIDs on id collision, and skips exact
 *    re-imports of sessions that already exist with identical content.
 */
object ExportFormat {
    const val APP_NAME = "HomeAndI"
    const val VERSION = 1
    const val MIME_TYPE = "application/json"
    const val FILE_NAME_PREFIX = "homeandi-export"
}

data class ExportedMessage(
    val id: String,
    val role: String,
    val content: String,
    val attachmentPathsJson: String = "[]",
    val timestamp: Long,
    val status: String = "SENT",
    val groundingMetadataJson: String? = null,
    val toolCallId: String? = null,
    val toolCallsJson: String? = null,
    val name: String? = null
)

data class ExportedSession(
    val id: String,
    val title: String,
    val modelName: String,
    val createdAt: Long,
    val updatedAt: Long,
    val screenshotPath: String? = null,
    val isTrashed: Boolean = false,
    val trashedAt: Long? = null,
    /** Phase 5.4: persona reference; absent in pre-Phase-5 exports (Gson → null → legacy path). */
    val systemPromptPresetId: String? = null,
    val messages: List<ExportedMessage> = emptyList()
)

data class ExportPayload(
    val app: String = ExportFormat.APP_NAME,
    val version: Int = ExportFormat.VERSION,
    val exportedAt: Long = System.currentTimeMillis(),
    val sessions: List<ExportedSession> = emptyList()
)

data class ImportReport(
    val importedSessions: Int,
    val remappedSessions: Int,
    val skippedDuplicates: Int,
    val importedMessages: Int
)

class ExportImportManager(
    private val chatSessionDao: ChatSessionDao,
    private val chatMessageDao: ChatMessageDao,
    private val gson: Gson = GsonBuilder().create()
) {

    /** Serializes every session (incl. trashed) + its messages to JSON. */
    suspend fun exportToJson(): String = withContext(Dispatchers.IO) {
        val sessions = chatSessionDao.getAllSessionsOnce().map { session ->
            val messages = chatMessageDao.getMessagesForSessionSync(session.id).map { msg ->
                ExportedMessage(
                    id = msg.id,
                    role = msg.role,
                    content = msg.content,
                    attachmentPathsJson = msg.attachmentPathsJson,
                    timestamp = msg.timestamp,
                    status = msg.status,
                    groundingMetadataJson = msg.groundingMetadataJson,
                    toolCallId = msg.toolCallId,
                    toolCallsJson = msg.toolCallsJson,
                    name = msg.name
                )
            }
            ExportedSession(
                id = session.id,
                title = session.title,
                modelName = session.modelName,
                createdAt = session.createdAt,
                updatedAt = session.updatedAt,
                screenshotPath = session.screenshotPath,
                isTrashed = session.isTrashed,
                trashedAt = session.trashedAt,
                systemPromptPresetId = session.systemPromptPresetId,
                messages = messages
            )
        }
        gson.toJson(ExportPayload(sessions = sessions))
    }

    /**
     * Imports sessions from an export file.
     *  - id not in DB → inserted as-is (attachment paths stay valid on the
     *    exporting device);
     *  - id present with identical content → skipped (duplicate re-import);
     *  - id present with different content → session + message UUIDs remapped.
     */
    suspend fun importFromJson(json: String): ImportReport = withContext(Dispatchers.IO) {
        val payload = gson.fromJson(json, ExportPayload::class.java)
            ?: throw IllegalArgumentException("Invalid export file: empty payload")
        require(payload.version <= ExportFormat.VERSION) {
            "Export version ${payload.version} is newer than supported (${ExportFormat.VERSION})"
        }

        var imported = 0
        var remapped = 0
        var skipped = 0
        var messageCount = 0

        for (session in payload.sessions) {
            val existing = chatSessionDao.getSessionById(session.id)
            when {
                existing == null -> {
                    chatSessionDao.insertSession(session.toEntity())
                    session.messages.forEach { msg ->
                        chatMessageDao.insertMessage(msg.toEntity(session.id))
                    }
                    imported++
                    messageCount += session.messages.size
                }

                isExactDuplicate(existing, session) -> skipped++

                else -> {
                    val newSessionId = UUID.randomUUID().toString()
                    chatSessionDao.insertSession(session.toEntity(id = newSessionId))
                    session.messages.forEach { msg ->
                        chatMessageDao.insertMessage(
                            msg.toEntity(sessionId = newSessionId, newId = UUID.randomUUID().toString())
                        )
                    }
                    remapped++
                    messageCount += session.messages.size
                }
            }
        }
        ImportReport(imported, remapped, skipped, messageCount)
    }

    /** Exact content match against an existing row (same-file re-import guard). */
    private suspend fun isExactDuplicate(existing: ChatSessionEntity, imported: ExportedSession): Boolean {
        if (existing.title != imported.title ||
            existing.modelName != imported.modelName ||
            existing.isTrashed != imported.isTrashed ||
            existing.trashedAt != imported.trashedAt
        ) return false
        val existingMessages = chatMessageDao.getMessagesForSessionSync(existing.id)
        if (existingMessages.size != imported.messages.size) return false
        val existingById = existingMessages.associateBy { it.id }
        return imported.messages.all { msg ->
            val ex = existingById[msg.id] ?: return false
            ex.role == msg.role &&
                    ex.content == msg.content &&
                    ex.timestamp == msg.timestamp &&
                    ex.attachmentPathsJson == msg.attachmentPathsJson
        }
    }

    private fun ExportedSession.toEntity(id: String = this.id) = ChatSessionEntity(
        id = id,
        title = title,
        modelName = modelName,
        createdAt = createdAt,
        updatedAt = updatedAt,
        screenshotPath = screenshotPath,
        isTrashed = isTrashed,
        trashedAt = trashedAt,
        systemPromptPresetId = systemPromptPresetId
    )

    private fun ExportedMessage.toEntity(
        sessionId: String,
        newId: String = id
    ) = ChatMessageEntity(
        id = newId,
        sessionId = sessionId,
        role = role,
        content = content,
        attachmentPathsJson = attachmentPathsJson,
        timestamp = timestamp,
        status = status,
        groundingMetadataJson = groundingMetadataJson,
        toolCallId = toolCallId,
        toolCallsJson = toolCallsJson,
        name = name
    )
}