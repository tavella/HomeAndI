package es.zombielawng.nom.homeandi.data.export

import com.google.gson.Gson
import es.zombielawng.nom.homeandi.data.local.ChatMessageDao
import es.zombielawng.nom.homeandi.data.local.ChatMessageEntity
import es.zombielawng.nom.homeandi.data.local.ChatSessionDao
import es.zombielawng.nom.homeandi.data.local.ChatSessionEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 4.5: export/import bridge tests against in-memory fake DAOs —
 * full round trip, duplicate re-import skipping, and id-collision remapping.
 */
class ExportImportManagerTest {

    private lateinit var sessionDao: FakeSessionDao
    private lateinit var messageDao: FakeMessageDao
    private lateinit var manager: ExportImportManager

    @Before
    fun setUp() {
        sessionDao = FakeSessionDao()
        messageDao = FakeMessageDao(sessionDao)
        manager = ExportImportManager(sessionDao, messageDao)
    }

    private fun seedSession(
        id: String = "s1",
        title: String = "Trip planning",
        trashed: Boolean = false
    ) {
        sessionDao.sessions[id] = ChatSessionEntity(
            id = id,
            title = title,
            modelName = "test-model",
            createdAt = 1_000L,
            updatedAt = 2_000L,
            isTrashed = trashed,
            trashedAt = if (trashed) 3_000L else null
        )
        messageDao.messages["m1"] = ChatMessageEntity(
            id = "m1",
            sessionId = id,
            role = "user",
            content = "Plan a café trip to Zürich",
            attachmentPathsJson = """["/data/user/0/files/photo.jpg"]""",
            timestamp = 1_500L,
            status = "SENT"
        )
        messageDao.messages["m2"] = ChatMessageEntity(
            id = "m2",
            sessionId = id,
            role = "assistant",
            content = "Sure! Here are some cafés near Zürich Hauptbahnhof.",
            timestamp = 1_800L,
            status = "SENT"
        )
    }

    @Test
    fun `export serializes all sessions including trashed flags`() = runTest {
        seedSession("s1")
        seedSession("s2", title = "Old chat", trashed = true)

        val json = manager.exportToJson()
        val payload = Gson().fromJson(json, ExportPayload::class.java)

        assertEquals(2, payload.sessions.size)
        val trashed = payload.sessions.first { it.id == "s2" }
        assertTrue(trashed.isTrashed)
        assertEquals(3_000L, trashed.trashedAt)
    }

    @Test
    fun `round trip preserves content attachments and order`() = runTest {
        seedSession()
        val json = manager.exportToJson()

        // Fresh "device": empty DAOs, import the export.
        val freshSessions = FakeSessionDao()
        val freshMessages = FakeMessageDao(freshSessions)
        val report = ExportImportManager(freshSessions, freshMessages).importFromJson(json)

        assertEquals(1, report.importedSessions)
        assertEquals(0, report.skippedDuplicates)
        assertEquals(2, report.importedMessages)

        val session = freshSessions.sessions["s1"]
        assertNotNull(session)
        assertEquals("Trip planning", session!!.title)
        assertEquals("test-model", session.modelName)

        val messages = freshMessages.messagesFor("s1")
        assertEquals(listOf("m1", "m2"), messages.map { it.id })
        // Attachment refs survive as path strings (not embedded base64).
        assertEquals("""["/data/user/0/files/photo.jpg"]""", messages[0].attachmentPathsJson)
        assertEquals("Plan a café trip to Zürich", messages[0].content)
    }

    @Test
    fun `re-importing the same file skips exact duplicates`() = runTest {
        seedSession()
        val json = manager.exportToJson()

        val report = manager.importFromJson(json)
        assertEquals(0, report.importedSessions)
        assertEquals(1, report.skippedDuplicates)
        assertEquals(0, report.remappedSessions)
        // Nothing duplicated in storage.
        assertEquals(1, sessionDao.sessions.size)
        assertEquals(2, messageDao.messages.size)
    }

    @Test
    fun `id collision with different content remaps uuids`() = runTest {
        seedSession()
        val json = manager.exportToJson()

        // Tamper with the export so content differs from the stored session.
        val payload = Gson().fromJson(json, ExportPayload::class.java)
        val tamperedPayload = payload.copy(
            sessions = payload.sessions.map { session ->
                session.copy(
                    title = "Edited elsewhere",
                    messages = session.messages.map { msg ->
                        msg.copy(content = "Different question")
                    }
                )
            }
        )
        val tamperedJson = Gson().toJson(tamperedPayload)

        val report = manager.importFromJson(tamperedJson)
        assertEquals(0, report.importedSessions)
        assertEquals(1, report.remappedSessions)

        // Original untouched, remapped copy added under fresh UUIDs.
        assertEquals(2, sessionDao.sessions.size)
        val remapped = sessionDao.sessions.values.first { it.id != "s1" }
        assertEquals("Edited elsewhere", remapped.title)
        val remappedMessages = messageDao.messagesFor(remapped.id)
        assertEquals(2, remappedMessages.size)
        assertTrue(remappedMessages.all { it.id != "m1" && it.id != "m2" })
    }

    @Test
    fun `import rejects payloads from newer versions`() = runTest {
        val payload = Gson().fromJson(manager.exportToJson(), ExportPayload::class.java)
        val newer = payload.copy(version = ExportFormat.VERSION + 1)
        try {
            manager.importFromJson(Gson().toJson(newer))
            throw AssertionError("Expected import to fail for a newer export version")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("newer than supported"))
        }
    }

    @Test
    fun `imported trashed sessions keep their trash state`() = runTest {
        seedSession("s1", trashed = true)
        val json = manager.exportToJson()

        val freshSessions = FakeSessionDao()
        ExportImportManager(freshSessions, FakeMessageDao(freshSessions)).importFromJson(json)

        val imported = freshSessions.sessions["s1"]!!
        assertTrue(imported.isTrashed)
        assertEquals(3_000L, imported.trashedAt)
    }

    @Test
    fun `persona preset id survives an export round trip`() = runTest {
        seedSession()
        sessionDao.sessions["s1"] =
            sessionDao.sessions["s1"]!!.copy(systemPromptPresetId = "persona-abc")

        val json = manager.exportToJson()
        assertTrue(json.contains("\"systemPromptPresetId\":\"persona-abc\""))

        val freshSessions = FakeSessionDao()
        ExportImportManager(freshSessions, FakeMessageDao(freshSessions)).importFromJson(json)

        assertEquals("persona-abc", freshSessions.sessions["s1"]!!.systemPromptPresetId)
    }

    @Test
    fun `pre-Phase-5 exports without the persona field import as null`() = runTest {
        seedSession() // no preset id → Gson omits the null field entirely
        val json = manager.exportToJson()
        assertTrue(!json.contains("systemPromptPresetId"))

        val freshSessions = FakeSessionDao()
        ExportImportManager(freshSessions, FakeMessageDao(freshSessions)).importFromJson(json)

        assertNull(freshSessions.sessions["s1"]!!.systemPromptPresetId)
    }

    // ---------- fakes ----------

    private class FakeSessionDao : ChatSessionDao {
        val sessions = mutableMapOf<String, ChatSessionEntity>()

        override fun getActiveSessions(): Flow<List<ChatSessionEntity>> =
            flowOf(sessions.values.filter { !it.isTrashed })

        override suspend fun getActiveSessionsOnce(): List<ChatSessionEntity> =
            sessions.values.filter { !it.isTrashed }

        override suspend fun getAllSessionsOnce(): List<ChatSessionEntity> =
            sessions.values.toList()

        override fun getTrashedSessions(): Flow<List<ChatSessionEntity>> =
            flowOf(sessions.values.filter { it.isTrashed })

        override suspend fun getTrashedSessionsOnce(): List<ChatSessionEntity> =
            sessions.values.filter { it.isTrashed }

        override suspend fun deletePurgedSessions(cutoff: Long, fallbackCutoff: Long): Int {
            val doomed = sessions.values.filter {
                it.isTrashed && (
                    (it.trashedAt != null && it.trashedAt < cutoff) ||
                            (it.trashedAt == null && it.updatedAt < fallbackCutoff)
                    )
            }
            doomed.forEach { sessions.remove(it.id) }
            return doomed.size
        }

        override suspend fun getSessionById(sessionId: String): ChatSessionEntity? =
            sessions[sessionId]

        override suspend fun insertSession(session: ChatSessionEntity) {
            sessions[session.id] = session
        }

        override suspend fun updateSession(session: ChatSessionEntity) {
            sessions[session.id] = session
        }

        override suspend fun deleteSession(session: ChatSessionEntity) {
            sessions.remove(session.id)
        }

        override suspend fun clearAllSessions() {
            sessions.clear()
        }
    }

    private class FakeMessageDao(
        private val sessionDao: FakeSessionDao
    ) : ChatMessageDao {
        val messages = mutableMapOf<String, ChatMessageEntity>()

        fun messagesFor(sessionId: String): List<ChatMessageEntity> =
            messages.values.filter { it.sessionId == sessionId }.sortedBy { it.timestamp }

        override fun getMessagesForSession(sessionId: String): Flow<List<ChatMessageEntity>> =
            flowOf(messagesFor(sessionId))

        override suspend fun getMessagesForSessionSync(sessionId: String): List<ChatMessageEntity> =
            messagesFor(sessionId)

        override suspend fun getLatestMessageContent(sessionId: String): String? =
            messagesFor(sessionId).lastOrNull()?.content

        override suspend fun getAllActiveMessagesOnce(): List<ChatMessageEntity> =
            messages.values.filter { message ->
                val session = sessionDao.sessions[message.sessionId]
                session != null && !session.isTrashed
            }.sortedByDescending { it.timestamp }

        override suspend fun insertMessage(message: ChatMessageEntity) {
            messages[message.id] = message
        }

        override suspend fun updateMessageStatus(messageId: String, status: String, content: String?) {
            messages[messageId]?.let {
                messages[messageId] = it.copy(status = status, content = content ?: it.content)
            }
        }

        override suspend fun deleteMessagesForSession(sessionId: String) {
            messages.values.removeAll { it.sessionId == sessionId }
        }

        override suspend fun deleteMessages(messages: List<ChatMessageEntity>) {
            messages.forEach { this.messages.remove(it.id) }
        }
    }
}