package es.zombielawng.nom.homeandi.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 4.1/4.2: pure-logic tests for the search text helpers ported from
 * iOS `ConversationSearchService` (tokenize, diacritic folding, OR match
 * expression, snippet windows + highlight coordinates).
 */
class SearchTextUtilsTest {

    // ---------- tokenize ----------

    @Test
    fun `tokenize splits on whitespace and strips punctuation`() {
        assertEquals(
            listOf("hello", "world"),
            SearchTextUtils.tokenize("Hello, world!")
        )
    }

    @Test
    fun `tokenize folds diacritics and case`() {
        assertEquals(
            listOf("cafe", "creme"),
            SearchTextUtils.tokenize("CAFÉ Crème")
        )
    }

    @Test
    fun `tokenize drops empty and punctuation-only tokens`() {
        assertEquals(listOf("a", "b"), SearchTextUtils.tokenize("... a --- b !!!"))
    }

    @Test
    fun `tokenize deduplicates`() {
        assertEquals(listOf("cafe"), SearchTextUtils.tokenize("café CAFÉ"))
    }

    @Test
    fun `tokenize of blank query is empty`() {
        assertTrue(SearchTextUtils.tokenize("   ").isEmpty())
    }

    // ---------- normalizeWithMap ----------

    @Test
    fun `normalize folds accents and case`() {
        assertEquals("cafe", SearchTextUtils.normalize("CAFÉ"))
    }

    @Test
    fun `normalizeWithMap maps normalized offsets back to the original`() {
        val original = "déjà vu"
        val normalized = SearchTextUtils.normalizeWithMap(original)
        assertEquals("deja vu", normalized.text)
        // Every normalized char must map to a valid original offset whose
        // source code point normalizes to that char.
        for ((index, ch) in normalized.text.withIndex()) {
            val sourceOffset = normalized.normToOrig[index]
            assertTrue(sourceOffset in original.indices)
            assertEquals(ch, SearchTextUtils.normalize(original[sourceOffset].toString()).first())
        }
    }

    // ---------- findMatchRanges ----------

    @Test
    fun `findMatchRanges locates case- and diacritic-insensitive matches`() {
        val content = "Le café était prêt. CAFÉ complet."
        val ranges = SearchTextUtils.findMatchRanges(content, listOf("cafe"))
        assertEquals(2, ranges.size)
        assertEquals("café", content.substring(ranges[0]))
        assertEquals("CAFÉ", content.substring(ranges[1]))
    }

    @Test
    fun `findMatchRanges merges overlapping hits`() {
        val ranges = SearchTextUtils.findMatchRanges("aaaa", listOf("aa"))
        assertEquals(listOf(0..3), ranges)
    }

    // ---------- snippetWithHighlights ----------

    @Test
    fun `snippet falls back to first 100 chars without a match`() {
        val long = "x".repeat(250)
        val snippet = SearchTextUtils.snippetWithHighlights(long, listOf("zzz"))
        assertEquals(103, snippet.text.length) // 100 chars + "..."
        assertTrue(snippet.text.endsWith("..."))
        assertTrue(snippet.highlights.isEmpty())
    }

    @Test
    fun `snippet windows 50 chars before and 100 after the match`() {
        val prefix = "p".repeat(200)
        val content = prefix + "TARGET" + "s".repeat(300)
        val snippet = SearchTextUtils.snippetWithHighlights(content, listOf("target"))
        assertTrue(snippet.text.startsWith("..."))
        assertTrue(snippet.text.endsWith("..."))
        // 50 chars of context, plus the 3-char "..." prefix marker.
        val targetIndex = snippet.text.indexOf("TARGET")
        assertEquals(53, targetIndex)
        assertEquals(1, snippet.highlights.size)
        assertEquals(targetIndex until targetIndex + 6, snippet.highlights[0])
    }

    @Test
    fun `snippet maps highlights through diacritic folding`() {
        val content = "x".repeat(80) + "délicieux" + "y".repeat(80)
        val snippet = SearchTextUtils.snippetWithHighlights(content, listOf("delicieux"))
        // "délicieux" normalizes to "delicieux" — the fold must keep original offsets.
        val start = snippet.text.indexOf("délicieux")
        assertTrue(start >= 0)
        assertEquals(start until start + 9, snippet.highlights[0])
    }

    @Test
    fun `snippet flattens newlines and trims`() {
        // iOS parity: each newline becomes a single space (no collapsing).
        val snippet = SearchTextUtils.snippetWithHighlights("line one\n\nline two", emptyList())
        assertEquals("line one  line two", snippet.text)
    }

    @Test
    fun `snippet of empty content is empty`() {
        val snippet = SearchTextUtils.snippetWithHighlights("   \n  ", listOf("a"))
        assertEquals("", snippet.text)
        assertTrue(snippet.highlights.isEmpty())
    }

    // ---------- mergeRanges ----------

    @Test
    fun `mergeRanges sorts and merges touching ranges`() {
        val merged = SearchTextUtils.mergeRanges(listOf(5..8, 0..2, 3..5, 20..21))
        assertEquals(listOf(0..8, 20..21), merged)
    }
}