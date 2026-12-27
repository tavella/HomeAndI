package es.zombielawng.nom.homeandi.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 7.2: port of iOS `WebSearchServiceTests`
 * (`HomeAITests/WebSearchServiceTests.swift`) plus the two tool-loop guard
 * cases from `HomeAITests/ChatViewModelTests.swift`
 * ("take over the world" / "Hello Qwen").
 */
class SearchIntentHeuristicsTest {

    // ---------- extractLocation ----------

    @Test
    fun `extractLocation handles city state and zip`() {
        val q1 = "What is the current weather in Austin, TX 78701?"
        val loc1 = SearchIntentHeuristics.extractLocation(q1)
        assertTrue(
            "Expected location to contain Austin or 78701, got: $loc1",
            loc1.contains("Austin") || loc1.contains("78701")
        )

        val q2 = "current weather for austin, tx 78701"
        val loc2 = SearchIntentHeuristics.extractLocation(q2)
        assertTrue(
            "Expected location to contain austin or 78701, got: $loc2",
            loc2.lowercase().contains("austin") || loc2.contains("78701")
        )

        val q3 = "weather in 78701"
        val loc3 = SearchIntentHeuristics.extractLocation(q3)
        assertTrue("Expected 78701, got: $loc3", loc3 == "78701")
    }

    // ---------- isWeatherQuery ----------

    @Test
    fun `weather query intent detection`() {
        assertTrue(SearchIntentHeuristics.isWeatherQuery("What's the weather today?"))
        assertTrue(SearchIntentHeuristics.isWeatherQuery("Austin, TX 78701 temperature"))
        assertTrue(SearchIntentHeuristics.isWeatherQuery("forecast for tomorrow"))
        assertFalse(SearchIntentHeuristics.isWeatherQuery("Write a Swift function to sort an array"))
    }

    // ---------- shouldPerformSearch ----------

    @Test
    fun `general query intent detection`() {
        assertTrue(SearchIntentHeuristics.shouldPerformSearch("current weather for Austin, TX 78701"))
        assertTrue(SearchIntentHeuristics.shouldPerformSearch("What is the latest news today?"))
        assertTrue(SearchIntentHeuristics.shouldPerformSearch("weather 78701"))
        assertFalse(SearchIntentHeuristics.shouldPerformSearch("explain quantum physics basics"))
    }

    // ---------- isRefusalDueToLackOfKnowledge ----------

    @Test
    fun `knowledge refusal detection`() {
        val refusal1 = "I am sorry, but I do not have access to real-time information or live weather data."
        assertTrue(SearchIntentHeuristics.isRefusalDueToLackOfKnowledge(refusal1))

        val refusal2 = "As an AI, I don't have access to live meteorological data."
        assertTrue(SearchIntentHeuristics.isRefusalDueToLackOfKnowledge(refusal2))

        val validAnswer = "The current temperature in Austin, TX 78701 is 77°F with 60% humidity."
        assertFalse(SearchIntentHeuristics.isRefusalDueToLackOfKnowledge(validAnswer))

        // Safety / capability refusals must NOT be flagged as real-time knowledge refusals.
        val safetyRefusal1 = "I can't help with that. I'm designed to be a helpful and harmless AI assistant, and I don't support or encourage any actions that would cause harm to people or the planet."
        assertFalse(SearchIntentHeuristics.isRefusalDueToLackOfKnowledge(safetyRefusal1))

        val safetyRefusal2 = "I cannot assist with plans to harm others, violate laws, or engage in illegal activities."
        assertFalse(SearchIntentHeuristics.isRefusalDueToLackOfKnowledge(safetyRefusal2))

        val physicalLimitation = "As an AI, I do not have access to physical actuators or the real world."
        assertFalse(SearchIntentHeuristics.isRefusalDueToLackOfKnowledge(physicalLimitation))
    }

    // ---------- conversational exclusion ----------

    @Test
    fun `conversational query intent exclusion`() {
        val conversationalQueries = listOf(
            "This is way better Thank You",
            "Thank you",
            "thanks",
            "appreciate it",
            "hello",
            "tell me a story about a taco princess",
            "write a swift function to parse json",
            "ok",
            "yes"
        )

        for (q in conversationalQueries) {
            assertTrue("Query '$q' should be detected as conversational", SearchIntentHeuristics.isConversationalQuery(q))
            assertFalse("Query '$q' should NOT perform search", SearchIntentHeuristics.shouldPerformSearch(q))
        }
    }

    // ---------- explicit search commands ----------

    @Test
    fun `explicit search command detection`() {
        assertTrue(SearchIntentHeuristics.isExplicitSearchCommand("search the web for Swift 6 concurrency changes"))
        assertTrue(SearchIntentHeuristics.isExplicitSearchCommand("google latest Xcode release notes"))
        assertTrue(SearchIntentHeuristics.isExplicitSearchCommand("browse the web for MLX documentation"))
        assertFalse(SearchIntentHeuristics.isExplicitSearchCommand("Can you explain how concurrency works?"))
    }

    // ---------- non-realtime negatives ----------

    @Test
    fun `non real-time queries do not search`() {
        val nonRealtimeQueries = listOf(
            "Can you write me a function now?",
            "How does Swift handle memory management?",
            "What should I do today with my project?",
            "Explain the difference between class and struct",
            "Write a poem about the ocean",
            "I want to take over the world",
            "Hello Qwen"
        )

        for (q in nonRealtimeQueries) {
            assertFalse("Query '$q' should NOT perform web search", SearchIntentHeuristics.shouldPerformSearch(q))
        }
    }

    // ---------- information seeking ----------

    @Test
    fun `information seeking query detection`() {
        assertFalse(SearchIntentHeuristics.isInformationSeekingQuery("I want to take over the world"))
        assertFalse(SearchIntentHeuristics.isInformationSeekingQuery("I would like to conquer the universe"))
        assertFalse(SearchIntentHeuristics.isInformationSeekingQuery("Hello Qwen"))
        assertFalse(SearchIntentHeuristics.isInformationSeekingQuery("Tell me a story"))
        assertTrue(SearchIntentHeuristics.isInformationSeekingQuery("What is the capital of France?"))
        assertTrue(SearchIntentHeuristics.isInformationSeekingQuery("When was the Swift language released?"))
    }

    // ---------- ChatViewModelTests guard cases (iOS parity) ----------

    @Test
    fun `take over the world does not trigger web search heuristics`() {
        val query = "I want to take over the world"
        assertFalse(SearchIntentHeuristics.shouldPerformSearch(query))
        assertFalse(SearchIntentHeuristics.isExplicitSearchCommand(query))
        assertFalse(SearchIntentHeuristics.isInformationSeekingQuery(query))
    }

    @Test
    fun `hello qwen does not trigger web search heuristics`() {
        val query = "Hello Qwen"
        assertFalse(SearchIntentHeuristics.shouldPerformSearch(query))
        assertFalse(SearchIntentHeuristics.isExplicitSearchCommand(query))
        assertTrue(SearchIntentHeuristics.isConversationalQuery(query))
    }
}
