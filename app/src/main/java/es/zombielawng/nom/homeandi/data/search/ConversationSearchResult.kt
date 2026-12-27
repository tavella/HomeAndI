package es.zombielawng.nom.homeandi.data.search

/**
 * Phase 4.2: one search result row (iOS `ConversationSearchResult` parity).
 *
 * Either a message-body hit ([matchedMessageId] set, [isTitleMatch] false) or
 * a session-title hit ([matchedMessageId] null, [isTitleMatch] true, snippet
 * sourced from the session's newest message like iOS `lastMessageSnippet`).
 *
 * Snippet text and highlight ranges are precomputed by the repository so the
 * UI only assembles an `AnnotatedString`.
 */
data class ConversationSearchResult(
    /** Stable row identity: "msg_<messageId>" or "title_<sessionId>". */
    val id: String,
    val sessionId: String,
    val sessionTitle: String,
    /** Highlight ranges (original coordinates) within [sessionTitle]. */
    val titleHighlights: List<IntRange>,
    /** Null for title-only matches. */
    val matchedMessageId: String?,
    /** Message role for the badge; null for title-only matches. */
    val matchedRole: String?,
    val snippet: String,
    /** Highlight ranges in snippet coordinates. */
    val snippetHighlights: List<IntRange>,
    /** Message timestamp, or session updatedAt for title matches. */
    val timestamp: Long,
    val isTitleMatch: Boolean
)