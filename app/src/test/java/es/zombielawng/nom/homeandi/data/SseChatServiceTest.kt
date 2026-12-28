package es.zombielawng.nom.homeandi.data

import es.zombielawng.nom.homeandi.data.remote.ChatCompletionRequest
import es.zombielawng.nom.homeandi.data.remote.ApiMessage
import es.zombielawng.nom.homeandi.data.remote.SseChatService
import es.zombielawng.nom.homeandi.data.remote.SseChunkAccumulator
import es.zombielawng.nom.homeandi.data.remote.SseEvent
import es.zombielawng.nom.homeandi.data.remote.SseStreamException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * SSE streaming tests, ported from HomeAITests (HomeAIClientTests.swift SSE
 * fixtures) plus reasoning_content, chunked tool_calls, usage, and error cases.
 */
class SseChatServiceTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun service(): SseChatService =
        SseChatService(OkHttpClient(), baseUrl = server.url("/").toString())

    private fun sseRequest() = ChatCompletionRequest(
        model = "test-model",
        messages = listOf(ApiMessage(role = "user", content = "Hello"))
    )

    private fun sseResponse(body: String) = MockResponse()
        .setHeader("Content-Type", "text/event-stream")
        .setBody(body)

    // ---------- Parser (pure) ----------

    @Test
    fun `parser extracts content deltas and stops after DONE`() {
        val parser = SseChunkAccumulator()
        val events = parser.acceptLine("""data: {"choices": [{"delta": {"content": "Hello"}}]}""") +
            parser.acceptLine("""data: {"choices": [{"delta": {"content": " world!"}}]}""")
        assertEquals(listOf(SseEvent.Content("Hello"), SseEvent.Content(" world!")), events)

        assertEquals(listOf<SseEvent>(SseEvent.Done), parser.acceptLine("data: [DONE]"))
        // Lines after [DONE] are ignored.
        assertTrue(parser.acceptLine("""data: {"choices": [{"delta": {"content": "late"}}]}""").isEmpty())
    }

    @Test
    fun `parser ignores non-data lines and blank payloads`() {
        val parser = SseChunkAccumulator()
        assertTrue(parser.acceptLine("event: message").isEmpty())
        assertTrue(parser.acceptLine(": keep-alive comment").isEmpty())
        assertTrue(parser.acceptLine("data:").isEmpty())
        assertTrue(parser.acceptLine("").isEmpty())
    }

    @Test
    fun `parser extracts reasoning_content deltas`() {
        val parser = SseChunkAccumulator()
        val events = parser.acceptLine(
            """data: {"choices": [{"delta": {"reasoning_content": "Let me think..."}}]}"""
        )
        assertEquals(listOf(SseEvent.Reasoning("Let me think...")), events)
    }

    @Test
    fun `parser accumulates chunked tool calls by index and flushes in order`() {
        val parser = SseChunkAccumulator()
        // First call: id + name + first argument fragment.
        parser.acceptLine(
            """data: {"choices": [{"delta": {"tool_calls": [{"index": 0, "id": "call_abc", "function": {"name": "fetch_web_data", "arguments": "{\"url\":"}}]}}]}"""
        )
        // Argument fragments arrive across chunks.
        parser.acceptLine(
            """data: {"choices": [{"delta": {"tool_calls": [{"index": 0, "function": {"arguments": "\"https://example.com\"}"}}]}}]}"""
        )
        // Second call interleaved on another index.
        parser.acceptLine(
            """data: {"choices": [{"delta": {"tool_calls": [{"index": 1, "id": "call_def", "function": {"name": "other_tool", "arguments": "{}"}}]}}]}"""
        )

        val flushed = parser.drainToolCalls()
        assertEquals(
            listOf(
                SseEvent.ToolCallCompleted("call_abc", "fetch_web_data", """{"url":"https://example.com"}"""),
                SseEvent.ToolCallCompleted("call_def", "other_tool", "{}")
            ),
            flushed
        )
    }

    @Test
    fun `parser falls back to sequential index when tool call chunks omit index`() {
        val parser = SseChunkAccumulator()
        parser.acceptLine(
            """data: {"choices": [{"delta": {"tool_calls": [{"id": "call_1", "function": {"name": "a", "arguments": "{}"}}]}}]}"""
        )
        parser.acceptLine(
            """data: {"choices": [{"delta": {"tool_calls": [{"id": "call_2", "function": {"name": "b", "arguments": "{}"}}]}}]}"""
        )
        val flushed = parser.drainToolCalls()
        assertEquals(
            listOf(
                SseEvent.ToolCallCompleted("call_1", "a", "{}"),
                SseEvent.ToolCallCompleted("call_2", "b", "{}")
            ),
            flushed
        )
    }

    @Test
    fun `parser skips malformed json without breaking the stream`() {
        val parser = SseChunkAccumulator()
        assertTrue(parser.acceptLine("data: {not json").isEmpty())
        val events = parser.acceptLine("""data: {"choices": [{"delta": {"content": "ok"}}]}""")
        assertEquals(listOf(SseEvent.Content("ok")), events)
    }

    @Test
    fun `parser rejects lines exceeding the 1MB limit`() {
        val parser = SseChunkAccumulator()
        val hugePayload = "x".repeat(SseChunkAccumulator.MAX_LINE_LENGTH + 1)
        assertTrue(parser.acceptLine("data: $hugePayload").isEmpty())
        // Stream still usable afterwards.
        val events = parser.acceptLine("""data: {"choices": [{"delta": {"content": "fine"}}]}""")
        assertEquals(listOf(SseEvent.Content("fine")), events)
    }

    @Test
    fun `parser emits usage when present`() {
        val parser = SseChunkAccumulator()
        val events = parser.acceptLine(
            """data: {"choices": [], "usage": {"prompt_tokens": 12, "completion_tokens": 34, "total_tokens": 46}}"""
        )
        assertEquals(listOf(SseEvent.UsageEvent(12, 34, 46)), events)
    }

    // ---------- Service (MockWebServer) ----------

    @Test
    fun `stream yields content tokens then completes on DONE`() = runTest {
        server.enqueue(
            sseResponse(
                """
                data: {"choices": [{"delta": {"content": "Hello"}}]}

                data: {"choices": [{"delta": {"content": " world!"}}]}

                data: [DONE]

                """.trimIndent()
            )
        )

        val events = service().streamChatCompletion(sseRequest()).toList()

        assertEquals(
            listOf(SseEvent.Content("Hello"), SseEvent.Content(" world!"), SseEvent.Done),
            events
        )

        // Request sanity: streaming flags + SSE accept header.
        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("text/event-stream", recorded.getHeader("Accept"))
        val body = recorded.body.readUtf8()
        assertTrue(body.contains("\"stream\":true"))
        assertTrue(body.contains("\"include_usage\":true"))
    }

    @Test
    fun `stream surfaces reasoning deltas before content`() = runTest {
        server.enqueue(
            sseResponse(
                """
                data: {"choices": [{"delta": {"reasoning_content": "Hmm..."}}]}

                data: {"choices": [{"delta": {"content": "Answer"}}]}

                data: [DONE]

                """.trimIndent()
            )
        )

        val events = service().streamChatCompletion(sseRequest()).toList()
        assertEquals(
            listOf(SseEvent.Reasoning("Hmm..."), SseEvent.Content("Answer"), SseEvent.Done),
            events
        )
    }

    @Test
    fun `stream flushes accumulated tool calls on DONE`() = runTest {
        server.enqueue(
            sseResponse(
                """
                data: {"choices": [{"delta": {"tool_calls": [{"index": 0, "id": "c1", "function": {"name": "fetch_web_data", "arguments": "{\"url\":"}}]}}]}

                data: {"choices": [{"delta": {"tool_calls": [{"index": 0, "function": {"arguments": "\"https://x.dev\"}"}}]}}]}

                data: [DONE]

                """.trimIndent()
            )
        )

        val events = service().streamChatCompletion(sseRequest()).toList()
        assertEquals(
            listOf(
                SseEvent.ToolCallCompleted("c1", "fetch_web_data", """{"url":"https://x.dev"}"""),
                SseEvent.Done
            ),
            events
        )
    }

    @Test
    fun `stream completes even when server omits DONE marker`() = runTest {
        server.enqueue(
            sseResponse("""data: {"choices": [{"delta": {"content": "partial"}}]}""")
        )

        val events = service().streamChatCompletion(sseRequest()).toList()
        assertEquals(listOf(SseEvent.Content("partial"), SseEvent.Done), events)
    }

    @Test
    fun `stream throws SseStreamException with parsed message on HTTP error`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(500)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"error": {"message": "context length exceeded"}}""")
        )

        try {
            service().streamChatCompletion(sseRequest()).toList()
            throw AssertionError("Expected SseStreamException")
        } catch (e: SseStreamException) {
            assertEquals(500, e.statusCode)
            assertTrue(e.message!!.contains("context length exceeded"))
        }
    }

    // ---------- Error message extraction (iOS parseErrorMessage parity) ----------

    @Test
    fun `parseStreamErrorMessage handles all iOS payload shapes`() {
        assertEquals(
            "boom",
            SseChatService.parseStreamErrorMessage("""{"error": {"message": "boom"}}""")
        )
        assertEquals("plain", SseChatService.parseStreamErrorMessage("""{"error": "plain"}"""))
        assertEquals("detail-msg", SseChatService.parseStreamErrorMessage("""{"detail": "detail-msg"}"""))
        assertEquals("msg-field", SseChatService.parseStreamErrorMessage("""{"message": "msg-field"}"""))
        assertEquals("raw text", SseChatService.parseStreamErrorMessage("  raw text  "))
        assertNull(SseChatService.parseStreamErrorMessage(null))
        assertNull(SseChatService.parseStreamErrorMessage(""))
    }
}