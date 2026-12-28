package es.zombielawng.nom.homeandi.data

import com.google.gson.Gson
import es.zombielawng.nom.homeandi.data.remote.ApiMessage
import es.zombielawng.nom.homeandi.data.remote.ImageUrlContentPart
import es.zombielawng.nom.homeandi.data.remote.TextContentPart
import kotlin.math.ceil

/**
 * Context-window budgeter (Phase 2.7), ported from iOS
 * `HomeAIClient.streamChatEvents` token logic + `estimateTokenCount` /
 * `estimateMessageTokens` / `sanitizeToolCallGroups`.
 *
 * Sliding-window prune: newest messages win, oldest are dropped first; the
 * current (last) turn is always kept and truncated as a last resort so the
 * server never receives an over-budget prompt.
 */
object ContextBudgeter {

    const val DEFAULT_MAX_CONTEXT = 40_960
    private const val MIN_TOTAL_BUDGET = 2_048
    private const val BUDGET_FRACTION = 0.75
    private const val CURRENT_TURN_FRACTION = 0.65
    private const val HISTORY_PER_MESSAGE_CAP = 1_500
    private const val MIN_HISTORY_BUDGET = 100
    private const val IMAGE_TOKEN_COST = 1_000
    private const val MESSAGE_OVERHEAD_TOKENS = 4
    private const val TRUNCATION_MARKER = "\n\n[Content truncated to fit context window]"

    private val gson = Gson()

    /**
     * Estimates the token count for a given text, accounting for high-density
     * tabular/numeric/symbol data. Port of iOS `estimateTokenCount`: symbol
     * ratio > 0.20 runs at ~1.15 chars/token, otherwise ~3.2.
     */
    fun estimateTokenCount(text: String): Int {
        if (text.isEmpty()) return 0
        var nonAlphanumeric = 0
        for (char in text) {
            if (!char.isLetter() && !char.isWhitespace()) nonAlphanumeric++
        }
        val symbolRatio = nonAlphanumeric.toDouble() / text.length
        val charsPerToken = if (symbolRatio > 0.20) 1.15 else 3.2
        return maxOf(1, ceil(text.length / charsPerToken).toInt())
    }

    /** Estimates tokens for one API message (+ per-message overhead). */
    fun estimateMessageTokens(message: ApiMessage): Int {
        var sum = MESSAGE_OVERHEAD_TOKENS
        when (val content = message.content) {
            is String -> sum += estimateTokenCount(content)
            is List<*> -> for (part in content) {
                when (part) {
                    is TextContentPart -> sum += estimateTokenCount(part.text)
                    is ImageUrlContentPart -> sum += IMAGE_TOKEN_COST
                    else -> Unit
                }
            }
        }
        message.toolCalls?.let { toolCalls ->
            sum += estimateTokenCount(gson.toJson(toolCalls))
        }
        return sum
    }

    /** Resolves the effective context window, clamping absurd values like iOS (`rawMax > 1024`). */
    fun resolveMaxContext(modelMaxContextLength: Int?): Int {
        val raw = modelMaxContextLength ?: DEFAULT_MAX_CONTEXT
        return if (raw > 1024) raw else DEFAULT_MAX_CONTEXT
    }

    /**
     * Produces the final message list for one request: optional system prompt,
     * budgeted history (oldest-first pruning), and the sanitized tool-call
     * structure. [messages] must NOT include the system prompt; it is
     * prepended here when [systemPrompt] is not blank.
     */
    fun buildBudgetedMessages(
        systemPrompt: String,
        messages: List<ApiMessage>,
        maxContextTokens: Int,
        toolsSchemaTokens: Int = 0
    ): List<ApiMessage> {
        val maxContext = resolveMaxContext(maxContextTokens)
        val totalPromptBudget = maxOf(MIN_TOTAL_BUDGET, (maxContext * BUDGET_FRACTION).toInt())

        val systemTokens = if (systemPrompt.isNotBlank()) estimateTokenCount(systemPrompt) + MESSAGE_OVERHEAD_TOKENS else 0
        var budgetRemaining = maxOf(1_000, totalPromptBudget - systemTokens - toolsSchemaTokens)

        val result = mutableListOf<ApiMessage>()
        if (systemPrompt.isNotBlank()) {
            result.add(ApiMessage(role = "system", content = systemPrompt))
        }

        if (messages.isNotEmpty()) {
            val current = messages.last()
            val currentTurnBudget = minOf(budgetRemaining, maxOf(MIN_TOTAL_BUDGET, (budgetRemaining * CURRENT_TURN_FRACTION).toInt()))
            val currentTurn = truncateMessageToTokens(current, currentTurnBudget)
            budgetRemaining = maxOf(0, budgetRemaining - estimateMessageTokens(currentTurn))

            // Walk historical messages backwards from newest to oldest.
            val historical = mutableListOf<ApiMessage>()
            for (hist in messages.dropLast(1).reversed()) {
                val histBudget = minOf(HISTORY_PER_MESSAGE_CAP, budgetRemaining)
                if (histBudget < MIN_HISTORY_BUDGET) break
                val candidate = truncateMessageToTokens(hist, histBudget)
                val tokens = estimateMessageTokens(candidate)
                if (tokens <= budgetRemaining) {
                    historical.add(0, candidate)
                    budgetRemaining -= tokens
                } else {
                    break
                }
            }

            result.addAll(historical)
            result.add(currentTurn)
        }

        // Global safeguard: clamp total prompt tokens to the budget.
        var totalTokens = result.sumOf { estimateMessageTokens(it) }
        while (result.size > 2 && totalTokens > totalPromptBudget) {
            val dropped = result.removeAt(1)
            totalTokens -= estimateMessageTokens(dropped)
        }

        // Still over budget: truncate the current turn's text as a last resort.
        if (totalTokens > totalPromptBudget && result.size >= 2) {
            val lastIndex = result.lastIndex
            val content = result[lastIndex].content
            if (content is String) {
                val allowedChars = maxOf(500, (totalPromptBudget - systemTokens) * 2)
                if (content.length > allowedChars) {
                    result[lastIndex] = result[lastIndex].copy(
                        content = content.take(allowedChars) + TRUNCATION_MARKER
                    )
                }
            }
        }

        return sanitizeToolCallGroups(result)
    }

    /**
     * Ensures sliding-window pruning never leaves orphaned `role: "tool"`
     * messages or dangling `tool_calls`. Port of iOS `sanitizeToolCallGroups`.
     */
    fun sanitizeToolCallGroups(messages: List<ApiMessage>): List<ApiMessage> {
        val result = mutableListOf<ApiMessage>()
        var idx = 0

        if (messages.firstOrNull()?.role == "system") {
            result.add(messages[0])
            idx = 1
        }

        while (idx < messages.size) {
            val msg = messages[idx]

            // Drop any orphaned leading or stray tool result messages.
            if (msg.role == "tool") {
                idx++
                continue
            }

            val toolCalls = msg.toolCalls
            if (msg.role == "assistant" && !toolCalls.isNullOrEmpty()) {
                val expectedIds = toolCalls.mapNotNull { it.id }.filter { it.isNotEmpty() }.toSet()
                val toolResponses = mutableListOf<ApiMessage>()
                var j = idx + 1
                while (j < messages.size && messages[j].role == "tool") {
                    toolResponses.add(messages[j])
                    j++
                }
                val presentIds = toolResponses.mapNotNull { it.toolCallId }.filter { it.isNotEmpty() }.toSet()
                val isCompleteGroup = toolResponses.isNotEmpty() &&
                    (expectedIds.isEmpty() || expectedIds.all { it in presentIds })

                if (isCompleteGroup) {
                    result.add(msg)
                    result.addAll(toolResponses)
                } else if ((msg.content as? String)?.isNotBlank() == true) {
                    // Incomplete group: keep the text but strip the dangling calls.
                    result.add(msg.copy(toolCalls = null))
                }
                idx = j
                continue
            }

            result.add(msg)
            idx++
        }

        return result
    }

    /**
     * Truncates a message's string content so its estimated tokens fit
     * [tokenBudget]. Non-string (multimodal) content is passed through;
     * image cost dominates there and the global clamp handles the overflow.
     */
    private fun truncateMessageToTokens(message: ApiMessage, tokenBudget: Int): ApiMessage {
        val content = message.content as? String ?: return message
        if (estimateTokenCount(content) <= tokenBudget) return message
        val symbolDense = isSymbolDense(content)
        val charsPerToken = if (symbolDense) 1.15 else 3.2
        val allowedChars = maxOf(64, (tokenBudget * charsPerToken).toInt())
        return message.copy(content = content.take(allowedChars) + TRUNCATION_MARKER)
    }

    private fun isSymbolDense(text: String): Boolean {
        var nonAlphanumeric = 0
        for (char in text) {
            if (!char.isLetter() && !char.isWhitespace()) nonAlphanumeric++
        }
        return nonAlphanumeric.toDouble() / text.length > 0.20
    }
}