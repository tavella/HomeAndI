package es.zombielawng.nom.homeandi.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Diagnostic-data heuristic tests (Phase 3.4), verifying the port of iOS
 * `DiagnosticDataProcessor.swift`.
 */
class DiagnosticDataProcessorTest {

    @Test
    fun `cleanCSV drops empty and delimiter-only lines`() {
        val input = "\"\",\"\",\"\"\n\n\"time\",\"temp\"\n   \n\"\",\"\",\"\"\n2024-01-01,21.5"

        val cleaned = DiagnosticDataProcessor.cleanCSV(text = input)

        assertEquals(listOf("\"time\",\"temp\"", "2024-01-01,21.5"), cleaned.split("\n"))
    }

    @Test
    fun `isTabularOrCSV detects comma and tab data`() {
        // iOS heuristic: a line counts as tabular when it has >= 2 commas,
        // quoted CSV delimiters, or a tab character.
        val quotedCsv = "\"time\",\"temp\",\"unit\"\n\"2024-01-01\",\"21.5\",\"C\"\n\"2024-01-02\",\"21.6\",\"C\""
        assertTrue(DiagnosticDataProcessor.isTabularOrCSV(text = quotedCsv))

        val twoCommas = "time,temp,unit\n2024-01-01,21.5,C\n2024-01-02,21.6,C"
        assertTrue(DiagnosticDataProcessor.isTabularOrCSV(text = twoCommas))

        val tabbed = "a\tb\n1\t2\n3\t4"
        assertTrue(DiagnosticDataProcessor.isTabularOrCSV(text = tabbed))

        assertFalse(DiagnosticDataProcessor.isTabularOrCSV(text = "just one line"))
        assertFalse(DiagnosticDataProcessor.isTabularOrCSV(text = "plain text\nacross lines\nno delimiters here"))
    }

    @Test
    fun `shouldAttachAsDocument triggers on large or tabular content only`() {
        val bigCsv = (1..6).joinToString("\n") { "time_$it,value_$it,extra" }
        assertTrue(DiagnosticDataProcessor.shouldAttachAsDocument(text = bigCsv))

        assertTrue(DiagnosticDataProcessor.shouldAttachAsDocument(text = "x".repeat(1501)))

        assertFalse(DiagnosticDataProcessor.shouldAttachAsDocument(text = "hello there"))
        assertFalse(DiagnosticDataProcessor.shouldAttachAsDocument(text = "short note\nsecond line"))
    }

    @Test
    fun `suggestedFileName matches content shape`() {
        val tabular = (1..4).joinToString("\n") { "\"t$it\",\"21.$it\",\"C\"" }
        assertEquals(
            "diagnostic_data.csv",
            DiagnosticDataProcessor.suggestedFileName(text = tabular)
        )
        val deviceTabular = tabular + "\nrecorded by temperature sensor"
        assertEquals(
            "device_diagnostics.csv",
            DiagnosticDataProcessor.suggestedFileName(text = deviceTabular)
        )
        assertEquals(
            "diagnostic_data.json",
            DiagnosticDataProcessor.suggestedFileName(text = """{"sensor": "temp"}""")
        )
        assertEquals(
            "diagnostic_log.txt",
            DiagnosticDataProcessor.suggestedFileName(text = "ERROR: something failed")
        )
        assertEquals(
            "pasted_content.txt",
            DiagnosticDataProcessor.suggestedFileName(text = "just some words")
        )
    }

    @Test
    fun `processContent leaves small non-tabular text untouched`() {
        val text = "The server returned HTTP 200."
        assertEquals(text, DiagnosticDataProcessor.processContent(text = text))
    }

    @Test
    fun `processContent truncates oversized non-tabular text with a note`() {
        val text = "lorem ipsum ".repeat(500) // 6500 chars

        val processed = DiagnosticDataProcessor.processContent(text = text, maxTokenBudget = 1000)

        assertTrue(processed.contains("[Content truncated to fit token budget"))
        assertTrue(processed.length < text.length)
    }

    @Test
    fun `processContent compacts large tabular text`() {
        val tabular = buildString {
            appendLine("time,temp,humidity")
            repeat(300) { appendLine("2024-01-01T00:00:00,21.5,45") }
        }

        val processed = DiagnosticDataProcessor.processContent(text = tabular, maxTokenBudget = 1000)

        assertTrue(processed.length < tabular.length)
    }

    @Test
    fun `compactDiagnosticData returns small content unchanged`() {
        val small = "time,temp\n2024-01-01,21.5\n2024-01-02,21.6"
        assertEquals(small, DiagnosticDataProcessor.compactDiagnosticData(text = small, maxTokenBudget = 4000))
    }

    @Test
    fun `compactDiagnosticData downsamples time series keeping header note and last row`() {
        // 40 fixed-length (200 char) data rows: over any sensible budget, but
        // the sampled result still fits, so the last reading must survive.
        val header = "time,temp,humidity"
        val rows = (0 until 40).map { i ->
            "2024-01-01T00:${"%02d".format(i % 60)}:00,21.5,45," + "d".repeat(172)
        }
        val input = (listOf(header) + rows).joinToString("\n")

        val result = DiagnosticDataProcessor.compactDiagnosticData(text = input, maxTokenBudget = 4000)

        assertTrue(result.startsWith(header))
        assertTrue(result.contains("[Note: Diagnostic time-series data downsampled from 40 readings to"))
        assertTrue(result.endsWith(rows.last())) // end-of-timeline reading preserved
        assertTrue(result.length < input.length)
    }
}