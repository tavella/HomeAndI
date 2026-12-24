package es.zombielawng.nom.homeandi.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 2.6: think-tag stripping and live-stream splitting. */
class ThinkingTagsTest {

    // ---------- stripThinkingTags (finalized messages, iOS parity) ----------

    @Test
    fun `stripThinkingTags removes a complete think block`() {
        val text = "Sure! <think>Let me compute 2+2...</think> The answer is 4."
        // iOS parity: block replaced with "", whole string trimmed — the two
        // surrounding spaces collapse to one inner double space.
        assertEquals("Sure!  The answer is 4.", stripThinkingTags(text))
    }

    @Test
    fun `stripThinkingTags removes thought blocks case-insensitively`() {
        val text = "A<THOUGHT>internal digression</THOUGHT>B"
        assertEquals("AB", stripThinkingTags(text))
    }

    @Test
    fun `stripThinkingTags removes multiple blocks`() {
        val text = "<think>one</think>middle<think>two</think>"
        assertEquals("middle", stripThinkingTags(text))
    }

    @Test
    fun `stripThinkingTags leaves text without tags untouched`() {
        val text = "No tags here, just < b and >."
        assertEquals(text, stripThinkingTags(text))
    }

    @Test
    fun `stripThinkingTags keeps an unterminated tag visible`() {
        // iOS parity: only completed blocks are stripped; a stream that ended
        // mid-think leaves the raw tag in the transcript.
        val text = "body <think>never closed"
        assertEquals(text, stripThinkingTags(text))
    }

    @Test
    fun `stripThinkingTags trims surrounding whitespace`() {
        assertEquals("answer", stripThinkingTags("\n  <think>hmm</think> answer \n"))
    }

    // ---------- splitThinking (live streaming) ----------

    @Test
    fun `splitThinking without tags returns body only`() {
        val split = splitThinking("plain text")
        assertEquals("plain text", split.body)
        assertNull(split.thinking)
    }

    @Test
    fun `splitThinking extracts a completed block`() {
        val split = splitThinking("Sure! <think>hmm</think> Done.")
        assertEquals("Sure!  Done.", split.body)
        assertEquals("hmm", split.thinking)
    }

    @Test
    fun `splitThinking routes an unterminated tail to thinking`() {
        val split = splitThinking("Sure! <think>still thinking about")
        assertEquals("Sure! ", split.body)
        assertEquals("still thinking about", split.thinking)
    }

    @Test
    fun `splitThinking concatenates multiple blocks`() {
        val split = splitThinking("<think>a</think> x <thought>b</thought>")
        assertEquals(" x ", split.body)
        assertEquals("a\nb", split.thinking)
    }

    @Test
    fun `splitThinking handles text after a closed block`() {
        val split = splitThinking("<think>plan</think>final answer here")
        assertEquals("final answer here", split.body)
        assertEquals("plan", split.thinking)
    }

    @Test
    fun `splitThinking with empty block yields null thinking`() {
        val split = splitThinking("text <think></think> more")
        assertNull(split.thinking)
        assertTrue(split.body.contains("more"))
    }
}