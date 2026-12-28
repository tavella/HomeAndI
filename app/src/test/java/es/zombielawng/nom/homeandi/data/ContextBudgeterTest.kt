package es.zombielawng.nom.homeandi.data

import es.zombielawng.nom.homeandi.data.remote.ApiMessage
import es.zombielawng.nom.homeandi.data.remote.ChatToolCall
import es.zombielawng.nom.homeandi.data.remote.ChatToolCallFunction
import es.zombielawng.nom.homeandi.data.remote.ImageUrlContentPart
import es.zombielawng.nom.homeandi.data.remote.ImageUrlDetail
import es.zombielawng.nom.homeandi.data.remote.TextContentPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Context budgeter unit tests (Phase 2.7), mirroring the token logic in
 * iOS HomeAIClient (estimateTokenCount / sliding window / sanitize groups).
 */
class ContextBudgeterTest {

    // ---------- estimateTokenCount ----------

    @Test
    fun `estimateTokenCount returns zero for empty text`() {
        assertEquals(0, ContextBudgeter.estimateTokenCount(""))
    }

    @Test
    fun `estimateTokenCount uses 3_2 chars per token for prose`() {
        val prose = "a".repeat(320)
        assertEquals(100, ContextBudgeter.estimateTokenCount(prose))
    }

    @Test
    fun `estimateTokenCount uses 1_15 chars per token for symbol-dense text`() {
        // CSV-like rows: symbols (commas, digits punctuation) above 20% ratio.
        val tabular = "12:34:56,78:90:12,34:56:78,".repeat(20)
        val expected = kotlin.math.ceil(tabular.length / 1.15).toInt()
        assertEquals(expected, ContextBudgeter.estimateTokenCount(tabular))
        // Prose stays at 3.2 chars/token.
        val prose = "the quick brown fox jumps over lazy dogs".repeat(10)
        assertEquals(
            kotlin.math.ceil(prose.length / 3.2).toInt(),
            ContextBudgeter.estimateTokenCount(prose)
        )
    }

    @Test
    fun `estimateTokenCount never returns zero for non-empty text`() {
        assertTrue(ContextBudgeter.estimateTokenCount("x") >= 1)
    }

    // ---------- resolveMaxContext ----------

    @Test
    fun `resolveMaxContext clamps values under 1025 to the default`() {
        assertEquals(ContextBudgeter.DEFAULT_MAX_CONTEXT, ContextBudgeter.resolveMaxContext(null))
        assertEquals(ContextBudgeter.DEFAULT_MAX_CONTEXT, ContextBudgeter.resolveMaxContext(0))
        assertEquals(ContextBudgeter.DEFAULT_MAX_CONTEXT, ContextBudgeter.resolveMaxContext(1024))
        assertEquals(8192, ContextBudgeter.resolveMaxContext(8192))
    }

    // ---------- message token estimation ----------

    @Test
    fun `estimateMessageTokens charges overhead plus content`() {
        val msg = ApiMessage(role = "user", content = "hello world")
        assertEquals(4 + ContextBudgeter.estimateTokenCount("hello world"), ContextBudgeter.estimateMessageTokens(msg))
    }

    @Test
    fun `estimateMessageTokens charges 1000 per image part`() {
        val msg = ApiMessage(
            role = "user",
            content = listOf(
                TextContentPart(text = "what is this"),
                ImageUrlContentPart(imageUrl = ImageUrlDetail(url = "data:image/png;base64,AAA"))
            )
        )
        val expected = 4 + ContextBudgeter.estimateTokenCount("what is this") + 1000
        assertEquals(expected, ContextBudgeter.estimateMessageTokens(msg))
    }

    // ---------- sliding-window pruning ----------

    @Test
    fun `buildBudgetedMessages prepends system prompt and keeps recent turns`() {
        val messages = (1..6).map { ApiMessage(role = if (it % 2 == 1) "user" else "assistant", content = "message number $it with some extra words") }
        val result = ContextBudgeter.buildBudgetedMessages(
            systemPrompt = "You are helpful.",
            messages = messages,
            maxContextTokens = 40_960
        )
        assertEquals("system", result.first().role)
        // Ample budget: everything fits.
        assertEquals(7, result.size)
        assertEquals("message number 6 with some extra words", result.last().content)
    }

    @Test
    fun `buildBudgetedMessages prunes oldest messages under a tight budget`() {
        val longText = "word ".repeat(400) // ~400 tokens each
        val messages = (1..20).map { ApiMessage(role = if (it % 2 == 1) "user" else "assistant", content = "$longText turn $it") }
        val result = ContextBudgeter.buildBudgetedMessages(
            systemPrompt = "sys",
            messages = messages,
            maxContextTokens = 4_096 // budget 3072
        )
        // Last turn always survives.
        assertTrue((result.last().content as String).contains("turn 20"))
        // Oldest turn is gone (endsWith avoids "turn 19"/"turn 18" substring hits).
        assertTrue(result.none { (it.content as String).endsWith("turn 1") })
        // Total stays within budget (+ one message tolerance from the clamp loop floor of 2).
        val total = result.sumOf { ContextBudgeter.estimateMessageTokens(it) }
        assertTrue("total $total should be near budget 3072", total <= 3072 + 1500)
    }

    @Test
    fun `buildBudgetedMessages truncates the current turn as a last resort`() {
        val huge = "x".repeat(100_000)
        val result = ContextBudgeter.buildBudgetedMessages(
            systemPrompt = "sys",
            messages = listOf(
                ApiMessage(role = "user", content = "earlier"),
                ApiMessage(role = "user", content = huge)
            ),
            maxContextTokens = 4_096
        )
        val last = result.last().content as String
        assertTrue(last.length < huge.length)
        assertTrue(last.endsWith("[Content truncated to fit context window]"))
    }

    // ---------- sanitizeToolCallGroups ----------

    private fun toolCall(id: String) = ChatToolCall(
        id = id,
        function = ChatToolCallFunction(name = "fetch_web_data", arguments = "{}")
    )

    @Test
    fun `sanitize keeps complete assistant plus tool group`() {
        val messages = listOf(
            ApiMessage(role = "system", content = "sys"),
            ApiMessage(role = "assistant", content = "", toolCalls = listOf(toolCall("c1"))),
            ApiMessage(role = "tool", content = "result", toolCallId = "c1", name = "fetch_web_data"),
            ApiMessage(role = "assistant", content = "final answer")
        )
        val result = ContextBudgeter.sanitizeToolCallGroups(messages)
        assertEquals(4, result.size)
    }

    @Test
    fun `sanitize drops orphaned tool messages`() {
        val messages = listOf(
            ApiMessage(role = "user", content = "hi"),
            ApiMessage(role = "tool", content = "orphan result", toolCallId = "ghost"),
            ApiMessage(role = "assistant", content = "hello")
        )
        val result = ContextBudgeter.sanitizeToolCallGroups(messages)
        assertEquals(2, result.size)
        assertTrue(result.none { it.role == "tool" })
    }

    @Test
    fun `sanitize strips dangling tool_calls when responses are missing but keeps text`() {
        val messages = listOf(
            ApiMessage(role = "assistant", content = "partial thought", toolCalls = listOf(toolCall("c1")))
        )
        val result = ContextBudgeter.sanitizeToolCallGroups(messages)
        assertEquals(1, result.size)
        assertNull(result[0].toolCalls)
        assertEquals("partial thought", result[0].content)
    }

    @Test
    fun `sanitize drops assistant with dangling tool_calls and empty content`() {
        val messages = listOf(
            ApiMessage(role = "user", content = "hi"),
            ApiMessage(role = "assistant", content = "", toolCalls = listOf(toolCall("c1"))),
            ApiMessage(role = "assistant", content = "recovery")
        )
        val result = ContextBudgeter.sanitizeToolCallGroups(messages)
        assertEquals(2, result.size)
        assertEquals("recovery", result.last().content)
    }

    @Test
    fun `sanitize keeps group when expected ids are a subset of present responses`() {
        val messages = listOf(
            ApiMessage(role = "assistant", content = "", toolCalls = listOf(toolCall("c1"), toolCall("c2"))),
            ApiMessage(role = "tool", content = "r1", toolCallId = "c1"),
            ApiMessage(role = "tool", content = "r2", toolCallId = "c2")
        )
        val result = ContextBudgeter.sanitizeToolCallGroups(messages)
        assertEquals(3, result.size)
    }
}