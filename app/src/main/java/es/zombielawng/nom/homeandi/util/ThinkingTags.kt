package es.zombielawng.nom.homeandi.util

/**
 * Thinking/reasoning tag handling for model output (Phase 2.6).
 *
 * Some models emit reasoning inside `<think>...</think>` or `<thought>...</thought>`
 * blocks instead of (or in addition to) the `reasoning_content` SSE field.
 * iOS strips completed blocks at render time (MarkdownContentView.parseBlocks);
 * Android does the same for finalized messages, and for live streaming moves an
 * unterminated block into the Thinking section while it is still open.
 */
data class ThinkingSplit(
    /** Everything outside thinking blocks. */
    val body: String,
    /** Concatenated block contents, or null when no block was found. */
    val thinking: String?
)

private val completeThinkingBlockRegex =
    Regex("(?is)<think>.*?</think>|<thought>.*?</thought>")

private val openingThinkingTagRegex = Regex("(?i)<think>|<thought>")

/**
 * Removes every completed `<think>`/`<thought>` block — matches the iOS
 * MarkdownContentView behavior (an unterminated tag is left visible; use
 * [splitThinking] for the live-streaming case).
 */
fun stripThinkingTags(text: String): String {
    if (!text.contains('<')) return text
    return completeThinkingBlockRegex.replace(text, "").trim()
}

/**
 * Splits [text] into the visible body and the thinking contents, also handling
 * an unterminated opening tag (stream still in progress: everything after the
 * opener counts as thinking until its closing tag arrives).
 */
fun splitThinking(text: String): ThinkingSplit {
    if (!text.contains('<')) return ThinkingSplit(body = text, thinking = null)

    val thinkingParts = mutableListOf<String>()
    val bodyBuilder = StringBuilder()
    var remaining = text

    while (remaining.isNotEmpty()) {
        val opener = openingThinkingTagRegex.find(remaining) ?: run {
            bodyBuilder.append(remaining)
            break
        }
        bodyBuilder.append(remaining, 0, opener.range.first)

        val closer = "</" + opener.value.substring(1) // "<think>" -> "</think>"
        val afterOpener = remaining.substring(opener.range.last + 1)
        val closeIndex = afterOpener.indexOf(closer, ignoreCase = true)

        if (closeIndex >= 0) {
            thinkingParts.add(afterOpener.substring(0, closeIndex))
            remaining = afterOpener.substring(closeIndex + closer.length)
        } else {
            // Unterminated: the model is still thinking.
            thinkingParts.add(afterOpener)
            remaining = ""
        }
    }

    return ThinkingSplit(
        body = bodyBuilder.toString(),
        thinking = thinkingParts.joinToString("\n").ifEmpty { null }
    )
}