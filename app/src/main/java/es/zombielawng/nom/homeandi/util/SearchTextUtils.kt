package es.zombielawng.nom.homeandi.util

import java.text.Normalizer

/**
 * Phase 4.1/4.2: pure search-text helpers ported from iOS
 * `ConversationSearchService` (`~/Projects/HomeAI`):
 *
 * - [tokenize] mirrors `components(separatedBy: .whitespaces)` + stripping
 *   `.punctuationCharacters`, extended with diacritic folding + lowercasing so
 *   the Kotlin-side substring scan reproduces iOS's
 *   `[.caseInsensitive, .diacriticInsensitive]` matching.
 * - [snippetWithHighlights] mirrors `extractSnippet` (50 chars before the
 *   earliest match, 100 after, "..." markers, first-100-chars fallback) and
 *   additionally reports match ranges (in snippet coordinates) for the yellow
 *   `AnnotatedString` highlighting iOS does with `inlinePresentationIntent`.
 *
 * Diacritic-insensitive matching needs positions in the ORIGINAL text, so
 * [normalizeWithMap] folds NFD marks/lowercase while recording, for every
 * normalized character, the offset of its source code point in the original.
 */
object SearchTextUtils {

    /** iOS `extractSnippet` window: chars kept before/after the match. */
    const val SNIPPET_CONTEXT_RADIUS = 50
    const val SNIPPET_FALLBACK_LENGTH = 100

    /** Normalized text plus a map from normalized index → original code-point offset. */
    class NormalizedText(val text: String, val normToOrig: IntArray)

    /** A snippet window plus highlight ranges expressed in snippet coordinates. */
    data class SnippetWithHighlights(val text: String, val highlights: List<IntRange>)

    /**
     * NFD-fold and lowercase [text], dropping combining marks (iOS
     * `.diacriticInsensitive` parity). [NormalizedText.normToOrig][i] gives the
     * original-text offset of the code point that produced normalized char `i`.
     */
    fun normalizeWithMap(text: String): NormalizedText {
        val sb = StringBuilder(text.length)
        val normToOrig = ArrayList<Int>(text.length)
        var i = 0
        while (i < text.length) {
            val codePoint = text.codePointAt(i)
            val charCount = Character.charCount(codePoint)
            val expanded = Normalizer.normalize(
                String(Character.toChars(codePoint)),
                Normalizer.Form.NFD
            )
            for (ch in expanded) {
                if (isCombiningMark(ch)) continue
                // lowercase() can expand one char into several (e.g. İ → i̇);
                // map every produced char back to the same source offset.
                for (lowered in ch.lowercase()) {
                    sb.append(lowered)
                    normToOrig.add(i)
                }
            }
            i += charCount
        }
        return NormalizedText(sb.toString(), normToOrig.toIntArray())
    }

    /** Case- + diacritic-insensitive lowercase fold used for title matching. */
    fun normalize(text: String): String = normalizeWithMap(text).text

    private fun isCombiningMark(ch: Char): Boolean {
        val type = Character.getType(ch)
        return type == Character.NON_SPACING_MARK.toInt() ||
                type == Character.COMBINING_SPACING_MARK.toInt() ||
                type == Character.ENCLOSING_MARK.toInt()
    }

    /**
     * iOS parity: split on whitespace, strip punctuation, drop empties.
     * Additionally folds diacritics + lowercases (matching iOS's
     * `.diacriticInsensitive` search options) and de-duplicates.
     */
    fun tokenize(query: String): List<String> {
        val tokens = LinkedHashSet<String>()
        for (raw in query.split(Regex("\\s+"))) {
            if (raw.isEmpty()) continue
            val stripped = raw.filter { !isPunctuationOrSymbol(it) }
            if (stripped.isEmpty()) continue
            val folded = normalize(stripped)
            if (folded.isNotEmpty()) tokens.add(folded)
        }
        return tokens.toList()
    }

    private fun isPunctuationOrSymbol(ch: Char): Boolean {
        val type = Character.getType(ch)
        return type == Character.CONNECTOR_PUNCTUATION.toInt() ||
                type == Character.DASH_PUNCTUATION.toInt() ||
                type == Character.START_PUNCTUATION.toInt() ||
                type == Character.END_PUNCTUATION.toInt() ||
                type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
                type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
                type == Character.OTHER_PUNCTUATION.toInt() ||
                type == Character.MATH_SYMBOL.toInt() ||
                type == Character.CURRENCY_SYMBOL.toInt() ||
                type == Character.MODIFIER_SYMBOL.toInt() ||
                type == Character.OTHER_SYMBOL.toInt()
    }

    /**
     * All occurrences of any token in [content], as merged original-text
     * ranges (case- + diacritic-insensitive). Used for highlighting.
     */
    fun findMatchRanges(content: String, tokens: List<String>): List<IntRange> {
        if (tokens.isEmpty() || content.isEmpty()) return emptyList()
        val normalized = normalizeWithMap(content)
        val ranges = mutableListOf<IntRange>()
        for (token in tokens) {
            var start = normalized.text.indexOf(token)
            while (start >= 0) {
                val end = start + token.length // exclusive, normalized coords
                val origStart = normalized.normToOrig[start]
                val lastOrig = normalized.normToOrig[end - 1]
                val origEnd = lastOrig + Character.charCount(content.codePointAt(lastOrig))
                ranges.add(origStart until origEnd)
                start = normalized.text.indexOf(token, start + 1)
            }
        }
        return mergeRanges(ranges)
    }

    /**
     * iOS `extractSnippet` parity: newline-flattened text, window of
     * [SNIPPET_CONTEXT_RADIUS] chars before and 2× that after the earliest
     * match, "..." markers when truncated; first [SNIPPET_FALLBACK_LENGTH]
     * chars + "..." when nothing matches. Highlight ranges are returned in
     * snippet coordinates so the UI can build an AnnotatedString directly.
     */
    fun snippetWithHighlights(content: String, tokens: List<String>): SnippetWithHighlights {
        val flat = content.replace("\n", " ").trim()
        if (flat.isEmpty()) return SnippetWithHighlights("", emptyList())

        val matchRanges = findMatchRanges(flat, tokens)
        if (matchRanges.isEmpty()) {
            val truncated = flat.length > SNIPPET_FALLBACK_LENGTH
            val text = flat.take(SNIPPET_FALLBACK_LENGTH) + if (truncated) "..." else ""
            return SnippetWithHighlights(text, emptyList())
        }

        val first = matchRanges.first()
        val windowStart = (first.first - SNIPPET_CONTEXT_RADIUS).coerceAtLeast(0)
        val windowEnd = (first.last + 1 + SNIPPET_CONTEXT_RADIUS * 2).coerceAtMost(flat.length)
        val prefix = if (windowStart > 0) "..." else ""
        val suffix = if (windowEnd < flat.length) "..." else ""
        val window = flat.substring(windowStart, windowEnd)
        val highlights = matchRanges
            .filter { it.last >= windowStart && it.first < windowEnd }
            .map {
                val s = (it.first - windowStart + prefix.length).coerceAtLeast(prefix.length)
                val e = (it.last - windowStart + prefix.length).coerceAtMost(window.length)
                s..e
            }
            .filter { it.first <= it.last }
        return SnippetWithHighlights(prefix + window + suffix, highlights)
    }

    /** Sort + merge overlapping/touching ranges. */
    fun mergeRanges(ranges: List<IntRange>): List<IntRange> {
        if (ranges.size <= 1) return ranges.sortedBy { it.first }
        val sorted = ranges.sortedWith(compareBy({ it.first }, { it.last }))
        val merged = mutableListOf(sorted.first())
        for (range in sorted.drop(1)) {
            val last = merged.last()
            if (range.first <= last.last + 1) {
                merged[merged.lastIndex] = last.first..maxOf(last.last, range.last)
            } else {
                merged.add(range)
            }
        }
        return merged
    }
}