package es.zombielawng.nom.homeandi.util

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Diagnostic-data heuristics (Phase 3.4), ported from iOS
 * `DiagnosticDataProcessor.swift`.
 *
 * Two jobs:
 *  1. Decide whether pasted/typed text should be auto-attached as a document
 *     instead of dumped into the prompt ([shouldAttachAsDocument]).
 *  2. Clean/compact tabular time-series so tool output and document
 *     attachments fit the context window without losing timeline coverage
 *     ([processContent] / [compactDiagnosticData]).
 */
object DiagnosticDataProcessor {

    /**
     * Cleans CSV or tabular string data by removing completely empty rows,
     * empty delimiter lines (e.g. `""`, `"","","",""`, `,"","",`), and
     * normalizing line breaks.
     */
    fun cleanCSV(text: String): String {
        val lines = text.split(Regex("\r\n|\n|\r"))
        val cleanedLines = mutableListOf<String>()

        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue

            // Drop lines that are purely empty delimiters/quotes: `"","","",""` or `,"","",`
            val stripped = trimmed
                .replace("\"", "")
                .replace("'", "")
                .replace(",", "")
                .replace("\t", "")
                .replace(";", "")
                .trim()

            if (stripped.isEmpty()) continue

            cleanedLines.add(trimmed)
        }

        return cleanedLines.joinToString("\n")
    }

    /** Detects whether text represents CSV or tabular structured data. */
    fun isTabularOrCSV(text: String): Boolean {
        val lines = text.split(Regex("\r\n|\n|\r"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        if (lines.size < 2) return false

        val sample = lines.take(15)
        var delimiterMatches = 0
        for (line in sample) {
            if (line.contains("\",\"") || line.contains("\", \"") || line.contains("\t") ||
                line.count { it == ',' } >= 2
            ) {
                delimiterMatches++
            }
        }

        return delimiterMatches >= max(2, sample.size / 2)
    }

    /**
     * Determines whether pasted or entered text should be automatically
     * attached as a document rather than dumped directly into the text view.
     */
    fun shouldAttachAsDocument(text: String): Boolean {
        val trimmed = text.trim()
        val lines = trimmed.split(Regex("\r\n|\n|\r"))

        // CSV/tabular data with at least 5 lines or > 500 characters
        if (isTabularOrCSV(text = trimmed) && (lines.size >= 5 || trimmed.length > 500)) {
            return true
        }

        // Generally large content
        if (trimmed.length > 1500 || lines.size > 25) {
            return true
        }

        return false
    }

    /** Suggests a descriptive filename for pasted text. */
    fun suggestedFileName(text: String): String {
        val lower = text.lowercase()
        if (isTabularOrCSV(text = text)) {
            if (lower.contains("device id") || lower.contains("vpd") ||
                lower.contains("temperature") || lower.contains("humidity")
            ) {
                return "device_diagnostics.csv"
            }
            return "diagnostic_data.csv"
        }
        val trimmed = lower.trim()
        if (trimmed.startsWith("{") && trimmed.contains("}")) {
            return "diagnostic_data.json"
        }
        if (lower.contains("log") || lower.contains("error") || lower.contains("exception")) {
            return "diagnostic_log.txt"
        }
        return "pasted_content.txt"
    }

    /**
     * Intelligently downsamples/compacts diagnostic time-series data so it fits
     * comfortably within the target token budget while preserving timeline
     * coverage: header rows and the last reading are always kept.
     */
    fun compactDiagnosticData(text: String, maxTokenBudget: Int = 4000): String {
        val cleaned = cleanCSV(text = text)
        // Tabular numeric/timestamp data averages ~1.15 characters per token.
        val maxCharBudget = max(600, (maxTokenBudget * 1.15).toInt())

        if (cleaned.length <= maxCharBudget) {
            return cleaned
        }

        val lines = cleaned.split("\n")
        if (lines.size <= 20) {
            // Not enough lines to downsample, just truncate if necessary
            return cleaned.take(maxCharBudget)
        }

        // Separate metadata/header lines from time-series data rows
        val headerLines = mutableListOf<String>()
        val dataRows = mutableListOf<String>()
        var foundDataHeader = false

        for (line in lines) {
            val lower = line.lowercase()
            if (!foundDataHeader) {
                headerLines.add(line)
                if ((lower.contains("time") &&
                            (lower.contains("temp") || lower.contains("humidity") ||
                                 lower.contains("vpd") || lower.contains("value"))) ||
                    lower.contains("timestamp") || lower.contains("date")
                ) {
                    foundDataHeader = true
                }
            } else {
                dataRows.add(line)
            }
        }

        // No explicit data header row: treat the first few non-numeric rows as headers
        if (!foundDataHeader) {
            val headerCount = min(10, lines.size / 4)
            headerLines.clear()
            headerLines.addAll(lines.take(headerCount))
            dataRows.clear()
            dataRows.addAll(lines.drop(headerLines.size))
        }

        if (dataRows.isEmpty()) {
            return cleaned.take(maxCharBudget)
        }

        val headerLength = headerLines.joinToString("\n").length
        val availableCharBudget = max(500, maxCharBudget - headerLength - 200)
        val averageRowLength = max(20, dataRows.sumOf { it.length } / dataRows.size)
        val targetRowCount = max(10, min(dataRows.size, availableCharBudget / averageRowLength))

        if (dataRows.size <= targetRowCount && cleaned.length <= maxCharBudget) {
            return cleaned
        }

        val step = (dataRows.size - 1).toDouble() / (targetRowCount - 1)
        val sampledRows = mutableListOf<String>()
        var currentIndex = 0.0

        while (currentIndex.toInt() < dataRows.size && sampledRows.size < targetRowCount) {
            val idx = min(currentIndex.roundToInt(), dataRows.size - 1)
            sampledRows.add(dataRows[idx])
            currentIndex += step
        }

        // Ensure the last row is always included for an accurate end time
        val lastRow = dataRows.last()
        if (sampledRows.lastOrNull() != lastRow) {
            if (sampledRows.size >= targetRowCount) {
                sampledRows.removeAt(sampledRows.lastIndex)
            }
            sampledRows.add(lastRow)
        }

        var resultLines = headerLines + listOf(buildNote(dataRows.size, sampledRows.size)) + sampledRows
        var result = resultLines.joinToString("\n")

        // Secondary safeguard: still over budget? Prune sampled rows until within budget.
        while (result.length > maxCharBudget && sampledRows.size > 10) {
            val kept = sampledRows.filterIndexed { index, _ -> index % 2 == 0 }
            sampledRows.clear()
            sampledRows.addAll(kept)
            result = (headerLines + listOf(buildNote(dataRows.size, sampledRows.size)) + sampledRows)
                .joinToString("\n")
        }

        return result
    }

    private fun buildNote(originalCount: Int, sampledCount: Int): String =
        "[Note: Diagnostic time-series data downsampled from $originalCount readings to " +
            "$sampledCount readings to fit context window while preserving full timeline " +
            "range and trend accuracy]"

    /**
     * Processes content for chat completion, cleaning and compacting if it
     * contains tabular/diagnostic data or exceeds the specified token budget.
     */
    fun processContent(text: String, maxTokenBudget: Int = 4000): String {
        if (isTabularOrCSV(text = text) || (text.length > 1500 && text.contains("\n"))) {
            return compactDiagnosticData(text = text, maxTokenBudget = maxTokenBudget)
        }

        // For non-tabular text, guarantee it stays within the character budget
        val maxChars = max(500, (maxTokenBudget * 3.0).toInt())
        if (text.length > maxChars) {
            val note = "\n\n[Content truncated to fit token budget (${text.length} chars -> $maxChars chars)]"
            val prefixLength = max(100, maxChars - note.length)
            return text.take(prefixLength) + note
        }

        return text
    }
}