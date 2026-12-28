package es.zombielawng.nom.homeandi.data

import com.google.gson.Gson
import com.google.gson.JsonParser
import es.zombielawng.nom.homeandi.data.local.ChatMessageDao
import es.zombielawng.nom.homeandi.data.local.ChatMessageEntity
import es.zombielawng.nom.homeandi.data.local.ChatSessionDao
import es.zombielawng.nom.homeandi.data.local.ChatSessionEntity
import es.zombielawng.nom.homeandi.data.local.PromptPresetEntity
import es.zombielawng.nom.homeandi.data.preferences.ServerPreferencesManager
import es.zombielawng.nom.homeandi.data.remote.*
import es.zombielawng.nom.homeandi.data.repository.ChatRepository
import es.zombielawng.nom.homeandi.data.repository.PresetsRepository
import es.zombielawng.nom.homeandi.util.NetworkResult
import io.mockk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Response

/**
 * Streaming chat pipeline tests (Phase 2.3/2.4): the repository now drives
 * responses through [SseChatService] against a MockWebServer serving SSE
 * fixtures, mirroring the old non-streaming assertions.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatRepositoryTest {

    private val chatSessionDao: ChatSessionDao = mockk(relaxed = true)
    private val chatMessageDao: ChatMessageDao = mockk(relaxed = true)
    private val apiService: HomeAndIApiService = mockk()
    private val preferencesManager: ServerPreferencesManager = mockk(relaxed = true)
    private val presetsRepository: PresetsRepository = mockk(relaxed = true)
    private val context: android.content.Context = mockk(relaxed = true)

    private lateinit var server: MockWebServer
    private lateinit var repository: ChatRepository

    private val gson = Gson()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()

        every { preferencesManager.getModelSync() } returns "meta-llama-3-8b"
        every { preferencesManager.getSystemPromptSync(any()) } returns "You are a helpful assistant."
        // Phase 5.4: preset resolution is opt-in per session; null keeps the
        // legacy per-model prompt path for all existing tests.
        coEvery { presetsRepository.getPromptPreset(any()) } returns null

        // Phase 7.3: route the grounding service's external lookups (wttr.in,
        // DuckDuckGo, Open-Meteo) through the MockWebServer so tool-loop tests
        // never hit the real network.
        val groundingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val original = chain.request()
                val rewritten = original.newBuilder()
                    .url(server.url(original.url.encodedPath + "?" + original.url.encodedQuery))
                    .build()
                chain.proceed(rewritten)
            }
            .build()

        repository = spyk(ChatRepository(
            chatSessionDao = chatSessionDao,
            chatMessageDao = chatMessageDao,
            apiService = apiService,
            preferencesManager = preferencesManager,
            presetsRepository = presetsRepository,
            sseChatService = SseChatService(OkHttpClient(), baseUrl = server.url("/").toString()),
            context = context,
            webGroundingService = WebGroundingService(groundingClient)
        ))
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    // ---------- Helpers ----------

    private fun stubSession(sessionId: String, modelName: String = "meta-llama-3-8b", title: String = "New Chat") {
        val existingSession = ChatSessionEntity(id = sessionId, title = title, modelName = modelName)
        coEvery { chatSessionDao.getSessionById(sessionId) } returns existingSession
    }

    private fun sseResponse(body: String) = MockResponse()
        .setHeader("Content-Type", "text/event-stream")
        .setBody(body)

    private fun sseBody(vararg chunks: String): String =
        chunks.joinToString("\n\n") { "data: $it" } + "\n\ndata: [DONE]\n\n"

    private fun contentChunk(text: String) =
        """{"choices": [{"delta": {"content": ${gson.toJson(text)}}}]}"""

    private fun reasoningChunk(text: String) =
        """{"choices": [{"delta": {"reasoning_content": ${gson.toJson(text)}}}]}"""

    private fun toolCallChunk(id: String, name: String, arguments: String, index: Int = 0) =
        """{"choices": [{"delta": {"tool_calls": [{"index": $index, "id": ${gson.toJson(id)}, """ +
            """"function": {"name": ${gson.toJson(name)}, "arguments": ${gson.toJson(arguments)}}}]}}]}"""

    private fun requestBodyOf(recorded: okhttp3.mockwebserver.RecordedRequest) =
        JsonParser.parseString(recorded.body.readUtf8()).asJsonObject

    private suspend fun insertedMessages(): MutableList<ChatMessageEntity> {
        val inserted = mutableListOf<ChatMessageEntity>()
        coVerify(atLeast = 1) { chatMessageDao.insertMessage(capture(inserted)) }
        return inserted
    }

    // ---------- streamSendMessage: happy path ----------

    @Test
    fun `streamSendMessage persists user message and streams assistant reply`() = runTest {
        val sessionId = "session-123"
        stubSession(sessionId)
        val oldUserMsg = ChatMessageEntity(id = "msg-1", sessionId = sessionId, role = "user", content = "Hello")
        val oldAssistantMsg = ChatMessageEntity(id = "msg-2", sessionId = sessionId, role = "assistant", content = "Hi there!")
        // Simulates the DAO state after the new user message has been inserted
        val newUserMsg = ChatMessageEntity(id = "msg-3", sessionId = sessionId, role = "user", content = "How are you?")
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns listOf(oldUserMsg, oldAssistantMsg, newUserMsg)

        server.enqueue(sseResponse(
            sseBody(contentChunk("I am doing great,"), contentChunk(" how can I help?"))
        ))

        val events = mutableListOf<GenerationEvent>()
        repository.streamSendMessage(sessionId = sessionId, userPrompt = "How are you?", isWebSearchActive = false)
            .collect { events.add(it) }

        // Tokens streamed live as incremental deltas
        val deltas = events.filterIsInstance<GenerationEvent.Delta>()
        assertEquals(listOf("I am doing great,", " how can I help?"), deltas.map { it.content })

        // Full reply persisted with SENT status
        val assistantMsg = insertedMessages().first { it.role == "assistant" && it.status == "SENT" && it.toolCallsJson == null }
        assertEquals("I am doing great, how can I help?", assistantMsg.content)

        val recorded = server.takeRequest()
        val body = requestBodyOf(recorded)
        assertEquals("meta-llama-3-8b", body.get("model").asString)
        assertTrue(body.get("stream").asBoolean) // streaming request
        assertTrue(body.getAsJsonObject("stream_options").get("include_usage").asBoolean)
        assertFalse(body.has("tools"))

        // History included system prompt + prior turns + the new user message
        val messages = body.getAsJsonArray("messages")
        assertEquals(4, messages.size())
        assertEquals("system", messages[0].asJsonObject.get("role").asString)
        assertEquals("user", messages.last().asJsonObject.get("role").asString)

        // User message was persisted before the request was sent
        coVerify { chatMessageDao.insertMessage(match { it.role == "user" && it.content == "How are you?" }) }
    }

    @Test
    fun `streamSendMessage persists server-reported token usage on the assistant message`() = runTest {
        val sessionId = "session-usage"
        stubSession(sessionId)
        val newUserMsg = ChatMessageEntity(id = "msg-u1", sessionId = sessionId, role = "user", content = "Hi")
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns listOf(newUserMsg)

        server.enqueue(sseResponse(
            sseBody(
                contentChunk("Hello!"),
                """{"choices": [], "usage": {"prompt_tokens": 12, "completion_tokens": 34, "total_tokens": 46}}"""
            )
        ))

        repository.streamSendMessage(sessionId = sessionId, userPrompt = "Hi", isWebSearchActive = false)
            .collect { }

        val assistantMsg = insertedMessages().first { it.role == "assistant" && it.status == "SENT" }
        assertEquals(12, assistantMsg.promptTokens)
        assertEquals(34, assistantMsg.completionTokens)
    }

    // ---------- streamSendMessage: document attachments (Phase 3.3) ----------

    /** Extracts the text of a request `content` field (string or parts array). */
    private fun userTextOf(message: com.google.gson.JsonObject): String {
        val content = message.get("content")
        return if (content.isJsonArray) {
            content.asJsonArray[0].asJsonObject.get("text").asString
        } else {
            content.asString
        }
    }

    @Test
    fun `streamSendMessage injects current-turn document text into the request body`() = runTest {
        val sessionId = "session-doc"
        stubSession(sessionId)
        val docRecord = AttachmentRecord(
            path = "",
            type = AttachmentRecord.TYPE_DOCUMENT,
            fileName = "report.txt",
            sizeBytes = 42,
            extractedText = "Quarterly results were up 12 percent."
        )
        // Simulates the DAO state after the new user message has been inserted.
        val newUserMsg = ChatMessageEntity(
            id = "msg-doc-1",
            sessionId = sessionId,
            role = "user",
            content = "Summarize the report",
            attachmentPathsJson = AttachmentCodec.encode(listOf(docRecord))
        )
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns listOf(newUserMsg)

        server.enqueue(sseResponse(sseBody(contentChunk("Up 12%."))))

        repository.streamSendMessage(
            sessionId = sessionId,
            userPrompt = "Summarize the report",
            attachments = listOf(docRecord),
            isWebSearchActive = false
        ).collect { }

        val recorded = server.takeRequest()
        val body = requestBodyOf(recorded)
        val messages = body.getAsJsonArray("messages")
        val lastMessage = messages.last().asJsonObject
        assertEquals("user", lastMessage.get("role").asString)

        val userText = userTextOf(lastMessage)
        // iOS parity: "[Attachment: fileName]" block appended to the prompt.
        assertTrue(userText.contains("[Attachment: report.txt]"))
        assertTrue(userText.contains("Quarterly results were up 12 percent."))

        // The persisted user message keeps the structured attachment JSON.
        coVerify {
            chatMessageDao.insertMessage(match {
                it.role == "user" && AttachmentCodec.decode(it.attachmentPathsJson).size == 1
            })
        }
    }

    @Test
    fun `streamSendMessage omits tabular document text from historical turns`() = runTest {
        val sessionId = "session-doc-history"
        stubSession(sessionId)
        val tabularDoc = buildString {
            appendLine("time,temp,humidity")
            repeat(60) { i -> appendLine("2024-01-01T00:${"%02d".format(i)},${20 + i % 5},45") }
        }
        val oldDoc = AttachmentRecord(
            path = "",
            type = AttachmentRecord.TYPE_DOCUMENT,
            fileName = "old_readings.csv",
            extractedText = tabularDoc
        )
        val oldUserMsg = ChatMessageEntity(
            id = "old-user",
            sessionId = sessionId,
            role = "user",
            content = "Analyze these readings",
            attachmentPathsJson = AttachmentCodec.encode(listOf(oldDoc))
        )
        val oldAssistantMsg = ChatMessageEntity(
            id = "old-assistant",
            sessionId = sessionId,
            role = "assistant",
            content = "Temps hover around 20-24."
        )
        val newUserMsg = ChatMessageEntity(
            id = "new-user",
            sessionId = sessionId,
            role = "user",
            content = "Thanks!"
        )
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns
            listOf(oldUserMsg, oldAssistantMsg, newUserMsg)

        server.enqueue(sseResponse(sseBody(contentChunk("You're welcome!"))))

        repository.streamSendMessage(
            sessionId = sessionId,
            userPrompt = "Thanks!",
            isWebSearchActive = false
        ).collect { }

        val recorded = server.takeRequest()
        val body = requestBodyOf(recorded)
        val messages = body.getAsJsonArray("messages")
        // [system, old user turn, old assistant, new user turn]
        assertEquals(4, messages.size())

        val oldTurnText = userTextOf(messages[1].asJsonObject)
        assertTrue(
            oldTurnText.contains("[Attachment: old_readings.csv (tabular data omitted from prior turn to conserve context window)]")
        )
        assertFalse(oldTurnText.contains("time,temp,humidity"))

        // The newest turn had no attachments, so its text is untouched.
        assertEquals("Thanks!", userTextOf(messages.last().asJsonObject))
    }

    @Test
    fun `streamSendMessage degrades an unreadable image to a note instead of sending a raw path`() = runTest {
        val sessionId = "session-img-broken"
        stubSession(sessionId)
        // A bare file path that does not exist simulates a revoked/lost grant:
        // ImageUtils.pathToBase64DataUrl cannot read it and must return null.
        val brokenImage = AttachmentRecord(
            path = "/data/data/es.zombielawng.nom.homeandi/files/attachments/does_not_exist.jpg",
            type = AttachmentRecord.TYPE_IMAGE,
            fileName = "does_not_exist.jpg",
            sizeBytes = 0
        )
        val newUserMsg = ChatMessageEntity(
            id = "msg-img-1",
            sessionId = sessionId,
            role = "user",
            content = "What is this photo?",
            attachmentPathsJson = AttachmentCodec.encode(listOf(brokenImage))
        )
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns listOf(newUserMsg)

        server.enqueue(sseResponse(sseBody(contentChunk("Sure."))))

        repository.streamSendMessage(
            sessionId = sessionId,
            userPrompt = "What is this photo?",
            attachments = listOf(brokenImage),
            isWebSearchActive = false
        ).collect { }

        val recorded = server.takeRequest()
        val bodyString = recorded.body.readUtf8()
        val body = JsonParser.parseString(bodyString).asJsonObject
        val messages = body.getAsJsonArray("messages")
        val lastMessage = messages.last().asJsonObject
        assertEquals("user", lastMessage.get("role").asString)

        // The unreadable image must NOT be emitted as an image_url part.
        val content = lastMessage.get("content")
        assertTrue(content.isJsonArray)
        val parts = content.asJsonArray
        assertFalse(parts.any { it.asJsonObject.get("type").asString == "image_url" })

        // A human-readable note replaces it, matching the document-omission style.
        val allText = parts.joinToString(" ") { it.asJsonObject.get("text").asString }
        assertTrue(allText.contains("[Attachment: does_not_exist.jpg (image data no longer available)]"))

        // The raw path must never leak onto the wire (that is what triggered HTTP 400).
        assertFalse(bodyString.contains("does_not_exist.jpg\","))
        assertFalse(bodyString.contains("\"url\":\"/data/"))
    }

    @Test
    fun `streamSendMessage uses session-specific model and system prompt`() = runTest {
        val sessionId = "session-456"
        val sessionModel = "custom-llm-model"
        val sessionPrompt = "You are a specialized math helper agent."

        stubSession(sessionId, modelName = sessionModel, title = "Math Chat")
        val userMsg = ChatMessageEntity(id = "msg-456", sessionId = sessionId, role = "user", content = "2+2")
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns listOf(userMsg)
        every { preferencesManager.getSystemPromptSync(sessionModel) } returns sessionPrompt

        server.enqueue(sseResponse(sseBody(contentChunk("4"))))

        repository.streamSendMessage(sessionId = sessionId, userPrompt = "2+2", isWebSearchActive = false).collect { }

        val body = requestBodyOf(server.takeRequest())
        assertEquals(sessionModel, body.get("model").asString)

        val messages = body.getAsJsonArray("messages")
        assertEquals(2, messages.size()) // system prompt + user prompt
        assertEquals("system", messages[0].asJsonObject.get("role").asString)
        assertEquals(sessionPrompt, messages[0].asJsonObject.get("content").asString)

        verify { preferencesManager.getSystemPromptSync(sessionModel) }
    }

    @Test
    fun `streamSendMessage uses persona preset instructions when the session has a preset id`() = runTest {
        val sessionId = "session-persona"
        val personaSession = ChatSessionEntity(
            id = sessionId,
            title = "Persona chat",
            modelName = "meta-llama-3-8b",
            systemPromptPresetId = "persona-1"
        )
        coEvery { chatSessionDao.getSessionById(sessionId) } returns personaSession
        coEvery { presetsRepository.getPromptPreset("persona-1") } returns PromptPresetEntity(
            id = "persona-1",
            name = "Pirate",
            instructions = "ARR, ye respond like a pirate.",
            isBuiltIn = false
        )
        val userMsg = ChatMessageEntity(id = "msg-p1", sessionId = sessionId, role = "user", content = "Ahoy")
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns listOf(userMsg)

        server.enqueue(sseResponse(sseBody(contentChunk("ARR"))))

        repository.streamSendMessage(sessionId = sessionId, userPrompt = "Ahoy", isWebSearchActive = false).collect { }

        val body = requestBodyOf(server.takeRequest())
        val messages = body.getAsJsonArray("messages")
        assertEquals("ARR, ye respond like a pirate.", messages[0].asJsonObject.get("content").asString)
        // The legacy per-model pref must not be consulted when a preset resolves.
        verify(exactly = 0) { preferencesManager.getSystemPromptSync(any()) }
    }

    @Test
    fun `streamSendMessage falls back to the legacy prompt when the preset id dangles`() = runTest {
        val sessionId = "session-dangling"
        val danglingSession = ChatSessionEntity(
            id = sessionId,
            title = "Dangling persona",
            modelName = "meta-llama-3-8b",
            systemPromptPresetId = "deleted-preset"
        )
        coEvery { chatSessionDao.getSessionById(sessionId) } returns danglingSession
        // setUp stubs getPromptPreset(any()) → null: the preset was deleted.
        val userMsg = ChatMessageEntity(id = "msg-d1", sessionId = sessionId, role = "user", content = "Hello")
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns listOf(userMsg)

        server.enqueue(sseResponse(sseBody(contentChunk("Hi"))))

        repository.streamSendMessage(sessionId = sessionId, userPrompt = "Hello", isWebSearchActive = false).collect { }

        val body = requestBodyOf(server.takeRequest())
        val messages = body.getAsJsonArray("messages")
        assertEquals("You are a helpful assistant.", messages[0].asJsonObject.get("content").asString)
    }

    @Test
    fun `streamSendMessage streams reasoning deltas for thinking models`() = runTest {
        val sessionId = "session-reasoning"
        stubSession(sessionId)
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns emptyList()

        server.enqueue(sseResponse(
            sseBody(reasoningChunk("Let me think..."), contentChunk("42"))
        ))

        val events = mutableListOf<GenerationEvent>()
        repository.streamSendMessage(sessionId = sessionId, userPrompt = "answer?", isWebSearchActive = false)
            .collect { events.add(it) }

        val deltas = events.filterIsInstance<GenerationEvent.Delta>()
        assertEquals("Let me think...", deltas[0].reasoning)
        assertEquals("42", deltas[1].content)

        // Reasoning is not persisted into the transcript content
        val assistantMsg = insertedMessages().first { it.role == "assistant" && it.status == "SENT" }
        assertEquals("42", assistantMsg.content)
    }

    // ---------- streamSendMessage: web_search tool loop (Phase 7.3) ----------

    @Test
    fun `streamSendMessage executes web_search tool loop persists tool result and grounding on final answer`() = runTest {
        val sessionId = "session-tool"
        stubSession(sessionId, modelName = "tool-model", title = "Tool Chat")
        every { preferencesManager.getWebSearchEnabledSync() } returns true
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns listOf(
            ChatMessageEntity(id = "msg-1", sessionId = sessionId, role = "user", content = "What is the weather in Austin?")
        )

        // Request order: SSE turn 1 (tool call) → grounding search → SSE turn 2 (final answer)
        server.enqueue(sseResponse(
            sseBody(toolCallChunk("call-1", "web_search", """{"query": "weather in Austin, TX"}"""))
        ))
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"nearest_area":[{"areaName":[{"value":"Austin"}],"region":[{"value":"Texas"}],"country":[{"value":"United States of America"}]}],""" +
                """"current_condition":[{"temp_F":"78","temp_C":"26","FeelsLikeF":"80","FeelsLikeC":"27","humidity":"55","windspeedMiles":"8","winddir16Point":"SSE","precipInches":"0.0","weatherDesc":[{"value":"Partly cloudy"}]}],""" +
                """"weather":[{"date":"2026-12-05","maxtempF":"82","mintempF":"61","hourly":[{"weatherDesc":[{"value":"Sunny"}]}]}]}"""
        ))
        server.enqueue(sseResponse(sseBody(contentChunk("It is 78°F and partly cloudy in Austin."))))

        val events = mutableListOf<GenerationEvent>()
        repository.streamSendMessage(sessionId = sessionId, userPrompt = "What is the weather in Austin?", isWebSearchActive = true)
            .collect { events.add(it) }

        // Tool lifecycle events surfaced for the UI
        assertTrue(events.any { it is GenerationEvent.ToolCallStarted && it.toolName == "web_search" })
        assertTrue(events.any { it is GenerationEvent.ToolCallEnded && it.toolName == "web_search" && it.success })
        assertTrue(events.any { it is GenerationEvent.WebSearchStarted })
        assertTrue(events.any { it is GenerationEvent.WebSearchFinished })

        val inserted = insertedMessages()

        val toolMsg = inserted.first { it.role == "tool" }
        assertEquals("web_search", toolMsg.name)
        assertEquals("call-1", toolMsg.toolCallId)
        assertTrue(toolMsg.content.contains("Austin"))
        assertTrue(toolMsg.content.contains("78"))
        assertTrue(toolMsg.content.startsWith("[Verified Real-Time Live Weather Information"))

        val assistantToolMsg = inserted.first { it.role == "assistant" && it.toolCallsJson != null }
        assertNotNull(assistantToolMsg.toolCallsJson)

        val finalMsg = inserted.first { it.role == "assistant" && it.status == "SENT" && it.toolCallsJson == null }
        assertEquals("It is 78°F and partly cloudy in Austin.", finalMsg.content)

        // Phase 7.3: grounding JSON attached to the final assistant message only.
        assertNotNull(finalMsg.groundingMetadataJson)
        val grounding = JsonParser.parseString(finalMsg.groundingMetadataJson).asJsonObject
        assertTrue(grounding.get("title").asString.contains("Austin"))
        assertTrue(grounding.get("isWeather").asBoolean)
        assertTrue(grounding.getAsJsonArray("urls").size() > 0)
        assertTrue(inserted.filter { it.role == "assistant" }.all { m ->
            m.toolCallsJson != null || m.groundingMetadataJson == null || m.id == finalMsg.id
        })

        // Tool definition advertised on both streamed turns (request 0 and 2; request 1 is the grounding fetch)
        val turn1 = requestBodyOf(server.takeRequest())
        val groundingFetch = server.takeRequest()
        val turn2 = requestBodyOf(server.takeRequest())
        assertEquals("GET", groundingFetch.method)
        assertTrue(turn1.getAsJsonArray("tools")[0].asJsonObject
            .getAsJsonObject("function").get("name").asString == "web_search")
        assertTrue(turn2.getAsJsonArray("tools")[0].asJsonObject
            .getAsJsonObject("function").get("name").asString == "web_search")
    }

    @Test
    fun `streamSendMessage errors when tool loop reaches max iterations without final response`() = runTest {
        val sessionId = "session-loop"
        stubSession(sessionId)
        every { preferencesManager.getWebSearchEnabledSync() } returns true
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns emptyList()

        // Tool call WITHOUT a query argument → tool result is an error string, no network needed
        repeat(5) {
            server.enqueue(sseResponse(sseBody(toolCallChunk("call-x", "web_search", "{}"))))
        }

        try {
            repository.streamSendMessage(sessionId = sessionId, userPrompt = "loop forever", isWebSearchActive = true).collect { }
            throw AssertionError("Expected max-iterations failure")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("max iterations"))
        }
        coVerify { chatMessageDao.updateMessageStatus(any(), eq("ERROR")) }
    }

    @Test
    fun `streamSendMessage ignores tool calls for unknown tool names without executing anything`() = runTest {
        val sessionId = "session-unknown-tool"
        stubSession(sessionId)
        every { preferencesManager.getWebSearchEnabledSync() } returns true
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns emptyList()

        // First turn: unknown tool call. Second turn: final answer.
        server.enqueue(sseResponse(sseBody(toolCallChunk("call-unknown", "some_other_tool", "{}"))))
        server.enqueue(sseResponse(sseBody(contentChunk("Done"))))

        repository.streamSendMessage(sessionId = sessionId, userPrompt = "test", isWebSearchActive = true).collect { }

        val inserted = insertedMessages()
        assertTrue(inserted.none { it.role == "tool" }) // Unknown tool must not produce a tool result
        assertTrue(inserted.any { it.role == "assistant" && it.content == "Done" })
    }

    @Test
    fun `streamSendMessage matches search-named tool variants as web search`() = runTest {
        val sessionId = "session-variant"
        stubSession(sessionId)
        every { preferencesManager.getWebSearchEnabledSync() } returns true
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns emptyList()

        // iOS parity: any tool whose name contains search/web/weather is treated
        // as web_search when no MCP servers are configured (Android has none).
        // Query "Madrid" is not weather/zip → DDG HTML (no snippets) → DDG
        // Instant Answer (no facts) → weather fallback → wttr.in JSON.
        server.enqueue(sseResponse(sseBody(toolCallChunk("call-2", "get_weather", """{"location": "Madrid"}"""))))
        server.enqueue(MockResponse().setResponseCode(200).setBody("<html><body>no results</body></html>"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"AbstractText":"","Answer":"","RelatedTopics":[]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"nearest_area":[{"areaName":[{"value":"Madrid"}],"region":[{"value":"Community of Madrid"}],"country":[{"value":"Spain"}]}],""" +
                """"current_condition":[{"temp_F":"50","temp_C":"10","FeelsLikeF":"48","FeelsLikeC":"9","humidity":"70","windspeedMiles":"5","winddir16Point":"N","precipInches":"0.0","weatherDesc":[{"value":"Clear"}]}],""" +
                """"weather":[]}"""
        ))
        server.enqueue(sseResponse(sseBody(contentChunk("It is 50°F and clear in Madrid."))))

        repository.streamSendMessage(sessionId = sessionId, userPrompt = "weather in Madrid?", isWebSearchActive = true).collect { }

        val inserted = insertedMessages()
        val toolMsg = inserted.first { it.role == "tool" }
        assertEquals("get_weather", toolMsg.name) // original name preserved
        assertTrue(toolMsg.content.contains("Madrid"))

        val finalMsg = inserted.first { it.role == "assistant" && it.status == "SENT" && it.toolCallsJson == null }
        assertNotNull(finalMsg.groundingMetadataJson)
    }

    // ---------- streamSendMessage: error paths ----------

    @Test
    fun `streamSendMessage surfaces HTTP errors and marks user message ERROR`() = runTest {
        val sessionId = "session-http"
        stubSession(sessionId)
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns emptyList()

        server.enqueue(MockResponse()
            .setResponseCode(500)
            .setHeader("Content-Type", "application/json")
            .setBody("""{"error": {"message": "context length exceeded"}}"""))

        try {
            repository.streamSendMessage(sessionId = sessionId, userPrompt = "fail", isWebSearchActive = false).collect { }
            throw AssertionError("Expected SseStreamException")
        } catch (e: SseStreamException) {
            assertEquals(500, e.statusCode)
            assertTrue(e.message!!.contains("HTTP 500"))
            assertTrue(e.message!!.contains("context length exceeded"))
        }
        coVerify { chatMessageDao.updateMessageStatus(any(), eq("ERROR")) }
    }

    @Test
    fun `streamSendMessage retries a failed connection once when nothing was streamed`() = runTest {
        val sessionId = "session-retry"
        stubSession(sessionId)
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns emptyList()

        // First connection drops after the request was sent (OkHttp won't retry a
        // sent request internally); the repository must reconnect once.
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(sseResponse(sseBody(contentChunk("recovered"))))

        val events = mutableListOf<GenerationEvent>()
        repository.streamSendMessage(sessionId = sessionId, userPrompt = "retry me", isWebSearchActive = false)
            .collect { events.add(it) }

        val deltas = events.filterIsInstance<GenerationEvent.Delta>()
        assertEquals(listOf("recovered"), deltas.map { it.content })
        assertEquals(2, server.requestCount) // failed attempt + one reconnect
    }

    @Test
    fun `streamSendMessage persists partial assistant text when cancelled mid-stream`() = runTest {
        val sessionId = "session-cancel"
        stubSession(sessionId)
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns emptyList()

        server.enqueue(sseResponse(
            sseBody(contentChunk("First chunk "), contentChunk("second chunk "), contentChunk("third chunk"))
        ))

        // Simulates pressing Stop: the collector aborts after the first delta.
        val collected = mutableListOf<GenerationEvent>()
        try {
            repository.streamSendMessage(sessionId = sessionId, userPrompt = "stop me", isWebSearchActive = false)
                .collect { event ->
                    collected.add(event)
                    if (collected.size == 1) throw CancellationException("stop requested")
                }
        } catch (e: CancellationException) {
            // expected
        }

        val assistant = insertedMessages().first { it.role == "assistant" && it.status == "SENT" }
        assertTrue(assistant.content.isNotEmpty())
        assertTrue(
            "partial '${assistant.content}' must be a prefix of the streamed text",
            "First chunk second chunk third chunk".startsWith(assistant.content)
        )
    }

    // ---------- regenerateResponse (Phase 2.8) ----------

    @Test
    fun `regenerateResponse deletes target and later messages then re-streams without re-inserting the user message`() = runTest {
        val sessionId = "session-regen"
        stubSession(sessionId)

        val userMsg = ChatMessageEntity(id = "u1", sessionId = sessionId, role = "user", content = "What is 2+2?", timestamp = 1000)
        val target = ChatMessageEntity(id = "a1", sessionId = sessionId, role = "assistant", content = "old answer", timestamp = 2000)
        val toolTurn = ChatMessageEntity(id = "a2", sessionId = sessionId, role = "assistant", content = "", timestamp = 3000, toolCallsJson = """[{"id":"c1","function":{"name":"web_search","arguments":"{}"}}]""")
        val toolResult = ChatMessageEntity(id = "t1", sessionId = sessionId, role = "tool", content = "stuff", timestamp = 4000)
        val fullHistory = listOf(userMsg, target, toolTurn, toolResult)

        // First read: full history to compute the deletion; second read (inside
        // the generation loop): post-deletion state.
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returnsMany
            listOf(fullHistory, listOf(userMsg))

        server.enqueue(sseResponse(sseBody(contentChunk("4, definitely"))))

        repository.regenerateResponse(sessionId, assistantMessageId = "a1").collect { }

        // Target + everything after it deleted; the user message survives
        coVerify {
            chatMessageDao.deleteMessages(match { msgs -> msgs.map { it.id } == listOf("a1", "a2", "t1") })
        }

        // The new answer is the only insertion — the user row was NOT re-inserted
        val inserted = insertedMessages()
        assertEquals(1, inserted.size)
        assertEquals("assistant", inserted[0].role)
        assertEquals("4, definitely", inserted[0].content)

        // Request history = system prompt + the original user turn
        val body = requestBodyOf(server.takeRequest())
        val messages = body.getAsJsonArray("messages")
        assertEquals(2, messages.size())
        assertEquals("user", messages[1].asJsonObject.get("role").asString)
        assertEquals("What is 2+2?", messages[1].asJsonObject.get("content").asString)
    }

    @Test
    fun `regenerateResponse throws and deletes nothing when no assistant message exists`() = runTest {
        val sessionId = "session-regen-empty"
        stubSession(sessionId)
        val userMsg = ChatMessageEntity(id = "u9", sessionId = sessionId, role = "user", content = "hi", timestamp = 1000)
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns listOf(userMsg)

        try {
            repository.regenerateResponse(sessionId, assistantMessageId = "missing").collect { }
            throw AssertionError("Expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("No assistant response"))
        }
        coVerify(exactly = 0) { chatMessageDao.deleteMessages(any()) }
    }

    // ---------- Model management ----------

    @Test
    fun `loadModel calls LM Studio endpoint when backend is not oMLX`() = runTest {
        coEvery { apiService.loadModelLmStudio(any()) } returns Response.success(Unit)

        val result = repository.loadModel("test-model")

        assertTrue(result is NetworkResult.Success)
        coVerify { apiService.loadModelLmStudio(ModelLoadRequest("test-model")) }
    }

    @Test
    fun `loadModel maps VRAM exhaustion JSON error to friendly message`() = runTest {
        val errorJson = """{"error": {"message": "failed to allocate 8.5 GB of VRAM. Only 2.1 GB free.", "code": "out_of_memory"}}"""
        coEvery { apiService.loadModelLmStudio(any()) } returns Response.error(500, ResponseBody.create(null, errorJson))

        val result = repository.loadModel("test-huge-model")

        assertTrue(result is NetworkResult.Error)
        val errMsg = (result as NetworkResult.Error).message
        assertTrue(errMsg.contains("Not enough resources to load the model"))
        assertTrue(errMsg.contains("VRAM or RAM"))
    }

    @Test
    fun `loadModel maps plain text resource error to friendly message`() = runTest {
        coEvery { apiService.loadModelLmStudio(any()) } returns Response.error(
            500,
            ResponseBody.create(null, "OOM allocation failed on GPU")
        )

        val result = repository.loadModel("test-huge-model")

        assertTrue(result is NetworkResult.Error)
        val errMsg = (result as NetworkResult.Error).message
        assertTrue(errMsg.contains("Not enough resources to load the model"))
    }

    @Test
    fun `unloadModel calls LM Studio endpoint with instance id`() = runTest {
        coEvery { apiService.unloadModelLmStudio(any()) } returns Response.success(Unit)

        val result = repository.unloadModel("test-instance")

        assertTrue(result is NetworkResult.Success)
        coVerify { apiService.unloadModelLmStudio(ModelUnloadRequest("test-instance")) }
    }

    @Test
    fun `testConnection detects oMLX backend merges loaded status and skips ladder for loaded models`() = runTest {
        // oMLX shape: "data" present, "models" absent
        coEvery { apiService.getModels() } returns Response.success(
            ModelListResponse(models = null, data = listOf(ModelData(id = "mlx-community/Llama-3-8B")))
        )
        val statusJson = """{"models":[{"id":"mlx-community/Llama-3-8B","loaded":true}]}"""
        coEvery { apiService.getModelsStatus() } returns Response.success(JsonParser.parseString(statusJson))

        val result = repository.testConnection()

        assertTrue(result is NetworkResult.Success)
        val models = (result as NetworkResult.Success<List<ModelData>>).data
        assertEquals(1, models.size)
        assertTrue(models[0].isLoaded)

        // Phase 6.1: the status pre-check sees the model already loaded, so the
        // load is a no-op success that never hits any load endpoint (iOS parity).
        val loadResult = repository.loadModel("mlx-community/Llama-3-8B")
        assertTrue(loadResult is NetworkResult.Success)
        coVerify(exactly = 0) { apiService.loadModelV1Path(any(), any()) }
        coVerify(exactly = 0) { apiService.loadModelOmlx(any()) }
        coVerify(exactly = 0) { apiService.loadModelLmStudio(any()) }
    }

    @Test
    fun `loadModel on oMLX routes an unloaded model through the v1 ladder`() = runTest {
        // oMLX shape: "data" present, "models" absent; status reports nothing loaded.
        coEvery { apiService.getModels() } returns Response.success(
            ModelListResponse(models = null, data = listOf(ModelData(id = "mlx-community/Llama-3-8B")))
        )
        val statusJson = """{"models":[{"id":"mlx-community/Llama-3-8B","loaded":false}]}"""
        coEvery { apiService.getModelsStatus() } returns Response.success(JsonParser.parseString(statusJson))
        repository.testConnection()

        // Primary ladder endpoint succeeds; the admin fallback must not be reached.
        coEvery { apiService.loadModelV1Path(any(), any()) } returns Response.success(Unit)

        val loadResult = repository.loadModel("mlx-community/Llama-3-8B")

        assertTrue(loadResult is NetworkResult.Success)
        // Path segment keeps "/" unencoded but is percent-encoded per segment.
        coVerify { apiService.loadModelV1Path("mlx-community/Llama-3-8B", any()) }
        coVerify(exactly = 0) { apiService.loadModelOmlx(any()) }
        coVerify(exactly = 0) { apiService.loadModelLmStudio(any()) }
    }
}