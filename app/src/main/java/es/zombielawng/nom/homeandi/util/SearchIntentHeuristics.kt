package es.zombielawng.nom.homeandi.util

/**
 * Phase 7.2: pure-Kotlin port of iOS `WebSearchService` query-intent
 * heuristics (`HomeAI/Services/WebSearchService.swift`).
 *
 * These decide whether a user message warrants a live web search when the
 * model requests the `web_search` tool, and whether a model response is a
 * "I don't have real-time data" refusal. Everything here is deterministic and
 * side-effect free so it can be unit-tested without a network.
 */
object SearchIntentHeuristics {

    private val explicitSearchPrefixes = listOf(
        "search the web for", "search online for", "search the internet for",
        "browse the web for", "look up online", "google ", "duckduckgo ",
        "search for ", "find on the web", "search duckduckgo for"
    )

    private val conversationalPhrases = listOf(
        "thank you", "thanks", "thx", "appreciate it", "great", "cool", "nice",
        "awesome", "perfect", "good job", "you're welcome", "your welcome",
        "hello", "hi", "hey", "good morning", "good evening", "good afternoon",
        "bye", "goodbye", "see ya", "ok", "okay", "sure", "got it", "understood",
        "yes", "no", "yep", "nope", "tell me a story", "write a story",
        "write code", "help me code", "write a poem", "tell me a joke",
        "write a swift", "write a function", "write a swift function"
    )

    private val nonInfoPrefixes = listOf(
        "i want to", "i would like to", "i want", "i wish", "i need to",
        "can you pretend", "roleplay", "imagine that", "act as",
        "write a", "compose a", "tell me a"
    )

    private val weatherKeywords = listOf(
        "weather", "forecast", "temperature", "rain", "sunny", "humidity",
        "degrees", "wind speed", "precipitation", "radar", "climate", "storm",
        "snow", "hot outside", "cold outside"
    )

    private val liveIndicatorPatterns = listOf(
        "\\b(latest|breaking)\\s+news\\b",
        "\\b(current|today's)\\s+stock\\s+price\\b",
        "\\bstock\\s+price\\s+of\\b",
        "\\bwho\\s+won\\s+the\\b",
        "\\blive\\s+(sports?\\s+)?score\\b",
        "\\bcurrent\\s+traffic\\s+in\\b",
        "\\bstatus\\s+of\\s+flight\\b",
        "\\brelease\\s+date\\s+of\\b",
        "\\bwho\\s+is\\s+the\\s+current\\s+president\\b",
        "\\bwho\\s+is\\s+the\\s+current\\s+prime\\s+minister\\b"
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    private val refusalPhrases = listOf(
        "don't have access to real-time",
        "do not have access to real-time",
        "don't have access to live",
        "do not have access to live",
        "cannot check current",
        "can't check current",
        "unable to browse the internet",
        "cannot provide real-time",
        "as an ai, i don't have access to real-time",
        "as an ai, i do not have access to real-time",
        "as an ai, i don't have access to the internet",
        "as an ai, i do not have access to the internet",
        "as an ai, i don't have access to live",
        "as an ai, i do not have access to live",
        "as an ai, i don't have access to current",
        "as an ai, i do not have access to current",
        "my knowledge cutoff",
        "i don't have live weather",
        "i do not have live weather",
        "i cannot provide live weather",
        "i am unable to provide real-time"
    )

    private val zipRegex = Regex("\\b\\d{5}\\b")

    /** iOS `.hasPrefix` OR `.contains` over the explicit-command list. */
    fun isExplicitSearchCommand(query: String): Boolean {
        val lower = query.trim().lowercase()
        return explicitSearchPrefixes.any { lower.startsWith(it) || lower.contains(it) }
    }

    fun isConversationalQuery(query: String): Boolean {
        val trimmed = query.trim().lowercase()
        if (trimmed.isEmpty()) return true

        for (phrase in conversationalPhrases) {
            if (trimmed == phrase || trimmed.startsWith(phrase) ||
                trimmed.endsWith(phrase) || trimmed.contains(phrase)
            ) {
                // If it doesn't explicitly contain weather or news keywords, it's conversational.
                if (!isWeatherQuery(trimmed) && !trimmed.contains("news") &&
                    !trimmed.contains("stock price") && !isExplicitSearchCommand(trimmed)
                ) {
                    return true
                }
            }
        }
        return false
    }

    fun isInformationSeekingQuery(query: String): Boolean {
        val trimmed = query.trim().lowercase()
        if (trimmed.isEmpty()) return false
        if (isConversationalQuery(trimmed)) return false

        if (nonInfoPrefixes.any { trimmed.startsWith(it) }) {
            return false
        }
        return true
    }

    fun isWeatherQuery(query: String): Boolean {
        val lower = query.lowercase()
        return weatherKeywords.any { lower.contains(it) }
    }

    fun shouldPerformSearch(query: String): Boolean {
        val trimmed = query.trim().lowercase()
        if (trimmed.isEmpty()) return false

        // Exclude purely conversational / gratitude / greeting / generic coding messages.
        if (isConversationalQuery(trimmed)) return false

        // Explicit search commands.
        if (isExplicitSearchCommand(trimmed)) return true

        // Weather indicators.
        if (isWeatherQuery(trimmed)) return true

        // Specific live / real-time query patterns.
        if (liveIndicatorPatterns.any { it.containsMatchIn(trimmed) }) return true

        // 5-digit US zip codes with location/weather context.
        if (zipRegex.containsMatchIn(trimmed)) {
            if (isWeatherQuery(trimmed) || trimmed.contains("weather") ||
                trimmed.contains("forecast") || trimmed.contains("temperature")
            ) {
                return true
            }
        }

        return false
    }

    fun isRefusalDueToLackOfKnowledge(response: String): Boolean {
        val lower = response.lowercase()
        return refusalPhrases.any { lower.contains(it) }
    }

    /** True when the query contains a 5-digit zip code (iOS `containsLocationOrZip`). */
    fun containsLocationOrZip(query: String): Boolean = zipRegex.containsMatchIn(query)

    /**
     * Strips leading weather phrasing to isolate the location (iOS
     * `extractLocation`). Falls back to the whole trimmed query when nothing
     * is left after stripping.
     */
    fun extractLocation(query: String): String {
        var clean = query.trim()

        val prefixesToRemove = listOf(
            "what is the current weather in",
            "what is current weather in",
            "what's the current weather in",
            "what's current weather in",
            "what is the weather in",
            "what's the weather in",
            "what is the weather for",
            "what's the weather for",
            "current weather for",
            "current weather in",
            "weather forecast for",
            "weather forecast in",
            "how is the weather in",
            "how's the weather in",
            "weather in",
            "weather for",
            "temperature in",
            "temperature for",
            "forecast for",
            "forecast in",
            "weather"
        )

        val lower = clean.lowercase()
        for (prefix in prefixesToRemove) {
            if (lower.startsWith(prefix)) {
                clean = clean.substring(prefix.length)
                break
            }
        }

        clean = clean.trim { it.isWhitespace() || it in PUNCTUATION_CHARS }

        if (clean.isEmpty()) {
            return query.trim()
        }
        return clean
    }

    /** Swift `Character.isPunctuation` equivalent for the location trim. */
    private val PUNCTUATION_CHARS = setOf(
        '!', '"', '#', '$', '%', '&', '\'', '(', ')', '*', '+', ',', '-', '.', '/',
        ':', ';', '<', '=', '>', '?', '@', '[', '\\', ']', '^', '_', '`', '{', '|', '}', '~'
    )
}