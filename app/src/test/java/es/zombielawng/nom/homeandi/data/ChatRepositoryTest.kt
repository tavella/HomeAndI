package es.zombielawng.nom.homeandi.data

import com.google.gson.JsonParser
import es.zombielawng.nom.homeandi.data.local.ChatMessageDao
import es.zombielawng.nom.homeandi.data.local.ChatMessageEntity
import es.zombielawng.nom.homeandi.data.local.ChatSessionDao
import es.zombielawng.nom.homeandi.data.local.ChatSessionEntity
import es.zombielawng.nom.homeandi.data.preferences.ServerPreferencesManager
import es.zombielawng.nom.homeandi.data.remote.*
import es.zombielawng.nom.homeandi.data.repository.ChatRepository
import es.zombielawng.nom.homeandi.util.NetworkResult
import io.mockk.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class ChatRepositoryTest {

    private val chatSessionDao: ChatSessionDao = mockk(relaxed = true)
    private val chatMessageDao: ChatMessageDao = mockk(relaxed = true)
    private val apiService: HomeAndIApiService = mockk()
    private val preferencesManager: ServerPreferencesManager = mockk(relaxed = true)
    private val context: android.content.Context = mockk(relaxed = true)

    private lateinit var repository: ChatRepository

    @Before
    fun setUp() {
        every { preferencesManager.getModelSync() } returns "meta-llama-3-8b"
        every { preferencesManager.getSystemPromptSync(any()) } returns "You are a helpful assistant."

        repository = spyk(ChatRepository(
            chatSessionDao = chatSessionDao,
            chatMessageDao = chatMessageDao,
            apiService = apiService,
            preferencesManager = preferencesManager,
            context = context
        ))
    }

    // ---------- Helpers ----------

    private fun stubSession(sessionId: String, modelName: String = "meta-llama-3-8b", title: String = "New Chat") {
        val existingSession = ChatSessionEntity(id = sessionId, title = title, modelName = modelName)
        coEvery { chatSessionDao.getSessionById(sessionId) } returns existingSession
    }

    private fun openAiResponse(
        content: String?,
        toolCalls: List<ChatToolCall>? = null,
        model: String = "meta-llama-3-8b"
    ) = ChatCompletionResponse(
        id = "resp-1",
        created = 1000L,
        model = model,
        choices = listOf(
            Choice(
                index = 0,
                message = ResponseMessage(role = "assistant", content = content, toolCalls = toolCalls),
                finishReason = if (toolCalls != null) "tool_calls" else "stop"
            )
        ),
        usage = Usage(10, 15, 25)
    )

    // ---------- sendMessage: happy path ----------

    @Test
    fun `sendMessage persists user message and returns assistant reply from local completion endpoint`() = runTest {
        val sessionId = "session-123"
        stubSession(sessionId)
        val oldUserMsg = ChatMessageEntity(id = "msg-1", sessionId = sessionId, role = "user", content = "Hello")
        val oldAssistantMsg = ChatMessageEntity(id = "msg-2", sessionId = sessionId, role = "assistant", content = "Hi there!")
        // Simulates the DAO state after the new user message has been inserted
        val newUserMsg = ChatMessageEntity(id = "msg-3", sessionId = sessionId, role = "user", content = "How are you?")
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns listOf(oldUserMsg, oldAssistantMsg, newUserMsg)

        val requestSlot = slot<ChatCompletionRequest>()
        coEvery { apiService.createChatCompletion(capture(requestSlot)) } returns
            Response.success(openAiResponse("I am doing great, how can I help?"))

        val result = repository.sendMessage(sessionId = sessionId, userPrompt = "How are you?", isWebSearchActive = false)

        assertTrue(result is NetworkResult.Success)
        val assistantMsg = (result as NetworkResult.Success<ChatMessageEntity>).data
        assertEquals("I am doing great, how can I help?", assistantMsg.content)
        assertEquals("assistant", assistantMsg.role)
        assertNull(assistantMsg.groundingMetadataJson)

        val capturedRequest = requestSlot.captured
        assertEquals("meta-llama-3-8b", capturedRequest.model)
        assertNull(capturedRequest.tools)
        assertFalse(capturedRequest.stream) // Streaming lands in Phase 2

        // History included system prompt + prior turns + the new user message
        val messages = capturedRequest.messages
        assertEquals(4, messages.size)
        assertEquals("system", messages[0].role)
        assertEquals("user", messages.last().role)

        // User message was persisted before the request was sent
        coVerify { chatMessageDao.insertMessage(match { it.role == "user" && it.content == "How are you?" }) }
    }

    @Test
    fun `sendMessage uses session-specific model to retrieve system prompt and model name`() = runTest {
        val sessionId = "session-456"
        val sessionModel = "custom-llm-model"
        val sessionPrompt = "You are a specialized math helper agent."

        stubSession(sessionId, modelName = sessionModel, title = "Math Chat")
        val userMsg = ChatMessageEntity(id = "msg-456", sessionId = sessionId, role = "user", content = "2+2")
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns listOf(userMsg)
        every { preferencesManager.getSystemPromptSync(sessionModel) } returns sessionPrompt

        val requestSlot = slot<ChatCompletionRequest>()
        coEvery { apiService.createChatCompletion(capture(requestSlot)) } returns
            Response.success(openAiResponse("4", model = sessionModel))

        repository.sendMessage(sessionId = sessionId, userPrompt = "2+2", isWebSearchActive = false)

        val capturedRequest = requestSlot.captured
        assertEquals(sessionModel, capturedRequest.model)

        val messages = capturedRequest.messages
        assertEquals(2, messages.size) // system prompt + user prompt
        assertEquals("system", messages[0].role)
        assertEquals(sessionPrompt, messages[0].content)

        verify { preferencesManager.getSystemPromptSync(sessionModel) }
    }

    // ---------- sendMessage: fetch_web_data tool loop ----------

    @Test
    fun `sendMessage executes fetch_web_data tool loop and persists cleaned tool result before final answer`() = runTest {
        val mockWebServer = MockWebServer()
        mockWebServer.start()
        try {
            mockWebServer.enqueue(MockResponse().setBody(
                "<html><head><style>body{color:red}</style></head>" +
                    "<body><p>Hello from the web</p><script>var x = 1;</script></body></html>"
            ))
            val toolUrl = mockWebServer.url("/page").toString()

            val sessionId = "session-tool"
            stubSession(sessionId, modelName = "tool-model", title = "Tool Chat")
            every { preferencesManager.getWebSearchEnabledSync() } returns true
            coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns listOf(
                ChatMessageEntity(id = "msg-1", sessionId = sessionId, role = "user", content = "What does the page say?")
            )

            val toolCall = ChatToolCall(
                id = "call-1",
                function = ChatToolCallFunction(name = "fetch_web_data", arguments = """{"url": "$toolUrl"}""")
            )
            coEvery { apiService.createChatCompletion(any()) } returnsMany listOf(
                Response.success(openAiResponse(null, toolCalls = listOf(toolCall), model = "tool-model")),
                Response.success(openAiResponse("The page says hello", model = "tool-model"))
            )

            val result = repository.sendMessage(sessionId = sessionId, userPrompt = "What does the page say?", isWebSearchActive = true)

            assertTrue(result is NetworkResult.Success)
            assertEquals("The page says hello", (result as NetworkResult.Success<ChatMessageEntity>).data.content)

            val inserted = mutableListOf<ChatMessageEntity>()
            coVerify(atLeast = 1) { chatMessageDao.insertMessage(capture(inserted)) }

            val toolMsg = inserted.first { it.role == "tool" }
            assertEquals("fetch_web_data", toolMsg.name)
            assertEquals("call-1", toolMsg.toolCallId)
            assertTrue(toolMsg.content.contains("Hello from the web"))
            assertFalse(toolMsg.content.contains("<p>")) // HTML stripped
            assertFalse(toolMsg.content.contains("color:red")) // <style> content stripped
            assertFalse(toolMsg.content.contains("var x")) // <script> content stripped

            val assistantToolMsg = inserted.first { it.role == "assistant" && it.toolCallsJson != null }
            assertNotNull(assistantToolMsg.toolCallsJson)

            // Tool definition advertised on both turns
            coVerify(exactly = 2) {
                apiService.createChatCompletion(match { req -> req.tools?.any { it.function.name == "fetch_web_data" } == true })
            }
        } finally {
            mockWebServer.shutdown()
        }
    }

    @Test
    fun `sendMessage errors when tool loop reaches max iterations without final response`() = runTest {
        val sessionId = "session-loop"
        stubSession(sessionId)
        every { preferencesManager.getWebSearchEnabledSync() } returns true
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns emptyList()

        // Tool call WITHOUT a url argument → tool result is an error string, no network needed
        val toolCall = ChatToolCall(
            id = "call-x",
            function = ChatToolCallFunction(name = "fetch_web_data", arguments = "{}")
        )
        coEvery { apiService.createChatCompletion(any()) } returns
            Response.success(openAiResponse(null, toolCalls = listOf(toolCall)))

        val result = repository.sendMessage(sessionId = sessionId, userPrompt = "loop forever", isWebSearchActive = true)

        assertTrue(result is NetworkResult.Error)
        assertTrue((result as NetworkResult.Error).message.contains("max iterations"))
        coVerify { chatMessageDao.updateMessageStatus(any(), eq("ERROR")) }
    }

    @Test
    fun `sendMessage ignores tool calls for unknown tool names without executing anything`() = runTest {
        val sessionId = "session-unknown-tool"
        stubSession(sessionId)
        every { preferencesManager.getWebSearchEnabledSync() } returns true
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns emptyList()

        val toolCall = ChatToolCall(
            id = "call-unknown",
            function = ChatToolCallFunction(name = "some_other_tool", arguments = "{}")
        )
        // First turn: unknown tool call. Second turn: final answer.
        coEvery { apiService.createChatCompletion(any()) } returnsMany listOf(
            Response.success(openAiResponse(null, toolCalls = listOf(toolCall))),
            Response.success(openAiResponse("Done"))
        )

        val result = repository.sendMessage(sessionId = sessionId, userPrompt = "test", isWebSearchActive = true)

        assertTrue(result is NetworkResult.Success)
        val inserted = mutableListOf<ChatMessageEntity>()
        coVerify(atLeast = 1) { chatMessageDao.insertMessage(capture(inserted)) }
        assertTrue(inserted.none { it.role == "tool" }) // Unknown tool must not produce a tool result
    }

    // ---------- sendMessage: error paths ----------

    @Test
    fun `sendMessage updates message status to ERROR on API exception`() = runTest {
        val sessionId = "session-err"
        stubSession(sessionId)
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns emptyList()

        coEvery { apiService.createChatCompletion(any()) } throws RuntimeException("API Error")

        val result = repository.sendMessage(sessionId = sessionId, userPrompt = "Test error", isWebSearchActive = false)

        assertTrue(result is NetworkResult.Error)
        assertTrue((result as NetworkResult.Error).message.contains("Network error"))
        coVerify { chatMessageDao.updateMessageStatus(any(), eq("ERROR")) }
    }

    @Test
    fun `sendMessage updates message status to ERROR on non-success HTTP response`() = runTest {
        val sessionId = "session-http"
        stubSession(sessionId)
        coEvery { chatMessageDao.getMessagesForSessionSync(sessionId) } returns emptyList()

        coEvery { apiService.createChatCompletion(any()) } returns Response.error(
            500,
            ResponseBody.create(null, "boom")
        )

        val result = repository.sendMessage(sessionId = sessionId, userPrompt = "fail", isWebSearchActive = false)

        assertTrue(result is NetworkResult.Error)
        assertTrue((result as NetworkResult.Error).message.contains("HTTP 500"))
        coVerify { chatMessageDao.updateMessageStatus(any(), eq("ERROR")) }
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
    fun `testConnection detects oMLX backend merges loaded status and routes model actions to admin endpoints`() = runTest {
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

        // With oMLX backend detected, load must route to the admin endpoint
        coEvery { apiService.loadModelOmlx(any()) } returns Response.success(Unit)

        val loadResult = repository.loadModel("mlx-community/Llama-3-8B")

        assertTrue(loadResult is NetworkResult.Success)
        coVerify { apiService.loadModelOmlx("mlx-community/Llama-3-8B") }
        coVerify(exactly = 0) { apiService.loadModelLmStudio(any()) }
    }
}
