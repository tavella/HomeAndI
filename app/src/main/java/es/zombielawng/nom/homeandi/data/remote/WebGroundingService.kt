package es.zombielawng.nom.homeandi.data.remote

import com.google.gson.Gson
import com.google.gson.JsonObject
import es.zombielawng.nom.homeandi.util.SearchIntentHeuristics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Phase 7.1: Android port of iOS `WebSearchService`
 * (`HomeAI/Services/WebSearchService.swift`).
 *
 * Retrieval dispatcher: weather queries (or queries containing a 5-digit zip)
 * go through the weather ladder (wttr.in JSON → wttr.in text → Open-Meteo
 * geocode+forecast); everything else falls back to DuckDuckGo HTML scrape →
 * DDG Instant Answer API. The returned [formattedContext] carries the iOS
 * bracketed headers so the model sees verified live data.
 */
data class WebGroundingResult(
    val query: String,
    val formattedContext: String,
    val summaryTitle: String,
    val sourceURLs: List<String>,
    val isWeather: Boolean
)

class WebGroundingService(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
) {
    private val gson = Gson()

    private val contextDateFormatter = SimpleDateFormat("MMM d, yyyy, h:mm a", Locale.US)

    // ------------------------------------------------------------------
    // Gson JsonObject helpers (iOS `as? [String: Any]` optional chaining)
    // ------------------------------------------------------------------

    private fun JsonObject.optString(key: String): String? =
        if (has(key) && !get(key).isJsonNull) get(key).asString else null

    private fun JsonObject.optDouble(key: String): Double? =
        if (has(key) && !get(key).isJsonNull) get(key).asDouble else null

    private fun JsonObject.optInt(key: String): Int? =
        if (has(key) && !get(key).isJsonNull) get(key).asInt else null

    private fun com.google.gson.JsonArray.firstOrNull(): com.google.gson.JsonElement? =
        if (size() > 0) get(0) else null

    // ------------------------------------------------------------------
    // Primary retrieval dispatcher (iOS `searchOrRetrieve`)
    // ------------------------------------------------------------------

    suspend fun searchOrRetrieve(query: String): WebGroundingResult? = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return@withContext null

        if (SearchIntentHeuristics.isWeatherQuery(cleanQuery) ||
            SearchIntentHeuristics.containsLocationOrZip(cleanQuery)
        ) {
            fetchWeather(cleanQuery)?.let { return@withContext it }
        }

        // Fallback or general query -> DuckDuckGo search.
        performWebSearch(cleanQuery)?.let { return@withContext it }

        // Final fallback: try weather if it looked like a location.
        fetchWeather(cleanQuery)
    }

    // ------------------------------------------------------------------
    // Weather ladder (iOS `fetchWeather`)
    // ------------------------------------------------------------------

    suspend fun fetchWeather(query: String): WebGroundingResult? = withContext(Dispatchers.IO) {
        val location = SearchIntentHeuristics.extractLocation(query)
        if (location.isEmpty()) return@withContext null

        fetchWttrInJson(location, query)
            ?: fetchWttrInText(location, query)
            ?: fetchOpenMeteoWeather(location, query)
    }

    private suspend fun fetchWttrInJson(location: String, originalQuery: String): WebGroundingResult? {
        val encoded = urlEncodeQuery(location)
        val url = "https://wttr.in/$encoded?format=j1"
        return try {
            val body = executeForString(
                url,
                userAgent = APP_USER_AGENT,
                timeoutMs = 8_000
            ) ?: return null

            val json = gson.fromJson(body, JsonObject::class.java) ?: return null

            var weatherReport = ""
            var locationName = location

            // Extract nearest area.
            json.getAsJsonArray("nearest_area")?.firstOrNull()?.asJsonObject?.let { nearestArea ->
                val areaName = nearestArea.getAsJsonArray("areaName")?.firstOrNull()?.asJsonObject
                    ?.get("value")?.asString ?: ""
                val region = nearestArea.getAsJsonArray("region")?.firstOrNull()?.asJsonObject
                    ?.get("value")?.asString ?: ""
                val country = nearestArea.getAsJsonArray("country")?.firstOrNull()?.asJsonObject
                    ?.get("value")?.asString ?: ""
                if (areaName.isNotEmpty()) {
                    locationName = buildString {
                        append(areaName)
                        if (region.isNotEmpty()) append(", ").append(region)
                        if (country.isNotEmpty()) append(", ").append(country)
                    }
                }
            }

            // Extract current condition.
            json.getAsJsonArray("current_condition")?.firstOrNull()?.asJsonObject?.let { current ->
                val tempF = current.optString("temp_F") ?: ""
                val tempC = current.optString("temp_C") ?: ""
                val feelsLikeF = current.optString("FeelsLikeF") ?: ""
                val feelsLikeC = current.optString("FeelsLikeC") ?: ""
                val humidity = current.optString("humidity") ?: ""
                val desc = current.getAsJsonArray("weatherDesc")?.firstOrNull()?.asJsonObject
                    ?.get("value")?.asString ?: "Clear"
                val windSpeedMiles = current.optString("windspeedMiles") ?: ""
                val windDir = current.optString("winddir16Point") ?: ""
                val precipInches = current.optString("precipInches") ?: "0.0"
                val uvIndex = current.optString("uvIndex") ?: ""

                weatherReport += "Location: $locationName\n"
                weatherReport += "Condition: $desc\n"
                weatherReport += "Temperature: ${tempF}°F (${tempC}°C)\n"
                weatherReport += "Feels Like: ${feelsLikeF}°F (${feelsLikeC}°C)\n"
                weatherReport += "Humidity: ${humidity}%\n"
                weatherReport += "Wind: ${windSpeedMiles} mph ${windDir}\n"
                weatherReport += "Precipitation: ${precipInches} inches\n"
                if (uvIndex.isNotEmpty()) {
                    weatherReport += "UV Index: ${uvIndex}\n"
                }
            }

            // Extract 3-day forecast summary.
            json.getAsJsonArray("weather")?.let { forecastDays ->
                weatherReport += "\nUpcoming Forecast:\n"
                for (i in 0 until minOf(3, forecastDays.size())) {
                    val day = forecastDays[i].asJsonObject
                    val date = day.optString("date") ?: ""
                    val maxF = day.optString("maxtempF") ?: ""
                    val minF = day.optString("mintempF") ?: ""
                    val avgDesc = day.getAsJsonArray("hourly")?.firstOrNull()?.asJsonObject
                        ?.getAsJsonArray("weatherDesc")?.firstOrNull()?.asJsonObject
                        ?.get("value")?.asString ?: ""
                    weatherReport += "- $date: High ${maxF}°F / Low ${minF}°F, $avgDesc\n"
                }
            }

            if (weatherReport.isEmpty()) return null

            val timeString = contextDateFormatter.format(Date())
            val formattedContext = buildString {
                appendLine("[Verified Real-Time Live Weather Information - Retrieved at $timeString]:")
                append(weatherReport)
                appendLine()
                appendLine("Instruction: Use the verified live real-time meteorological data above to directly, accurately, and politely answer the user's weather question. You have full access to this live weather report. Do not state that you cannot access real-time data.")
            }

            WebGroundingResult(
                query = originalQuery,
                formattedContext = formattedContext,
                summaryTitle = "Live Weather: $locationName",
                sourceURLs = listOf("https://wttr.in/$encoded"),
                isWeather = true
            )
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun fetchWttrInText(location: String, originalQuery: String): WebGroundingResult? {
        val encoded = urlEncodeQuery(location)
        val url = "https://wttr.in/$encoded?format=%l:+%c+%t+(feels+like+%f),+wind+%w,+humidity+%h,+condition:+%C"
        return try {
            val text = executeForString(url, userAgent = APP_USER_AGENT, timeoutMs = 8_000)
                ?.trim()
                ?: return null
            if (text.isEmpty() || text.contains("<html")) return null

            val timeString = contextDateFormatter.format(Date())
            val formattedContext = buildString {
                appendLine("[Verified Real-Time Live Weather Information - Retrieved at $timeString]:")
                appendLine("Current Weather Report:")
                appendLine(text)
                appendLine()
                appendLine("Instruction: Use the verified live real-time meteorological data above to directly and accurately answer the user's weather question. You have full access to this live weather data.")
            }

            WebGroundingResult(
                query = originalQuery,
                formattedContext = formattedContext,
                summaryTitle = "Live Weather Report",
                sourceURLs = listOf("https://wttr.in/$encoded"),
                isWeather = true
            )
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun fetchOpenMeteoWeather(location: String, originalQuery: String): WebGroundingResult? {
        val encoded = urlEncodeQuery(location)
        val geoUrl = "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&language=en&format=json"
        return try {
            val geoBody = executeForString(geoUrl, userAgent = APP_USER_AGENT, timeoutMs = 8_000) ?: return null
            val geoJson = gson.fromJson(geoBody, JsonObject::class.java) ?: return null
            val results = geoJson.getAsJsonArray("results") ?: return null
            if (results.size() == 0) return null
            val first = results[0].asJsonObject
            val lat = first.optDouble("latitude") ?: return null
            val lon = first.optDouble("longitude") ?: return null

            val name = first.optString("name") ?: location
            val admin1 = first.optString("admin1") ?: ""

            val weatherUrl = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,relative_humidity_2m,apparent_temperature,precipitation,weather_code,wind_speed_10m" +
                "&temperature_unit=fahrenheit&wind_speed_unit=mph&precipitation_unit=inch&timezone=auto"
            val weatherBody = executeForString(weatherUrl, userAgent = APP_USER_AGENT, timeoutMs = 8_000) ?: return null
            val weatherJson = gson.fromJson(weatherBody, JsonObject::class.java) ?: return null
            val current = weatherJson.getAsJsonObject("current") ?: return null

            val temp = current.optDouble("temperature_2m") ?: 0.0
            val feelsLike = current.optDouble("apparent_temperature") ?: temp
            val humidity = current.optInt("relative_humidity_2m") ?: 0
            val windSpeed = current.optDouble("wind_speed_10m") ?: 0.0
            val precip = current.optDouble("precipitation") ?: 0.0

            val timeString = contextDateFormatter.format(Date())
            val weatherReport = buildString {
                append("Location: ").append(name)
                if (admin1.isNotEmpty()) append(", ").append(admin1)
                append(" (Lat: ").append(lat).append(", Lon: ").append(lon).append(")\n")
                append("Temperature: ").append(String.format(Locale.US, "%.1f", temp)).append("°F\n")
                append("Feels Like: ").append(String.format(Locale.US, "%.1f", feelsLike)).append("°F\n")
                append("Humidity: ").append(humidity).append("%\n")
                append("Wind Speed: ").append(String.format(Locale.US, "%.1f", windSpeed)).append(" mph\n")
                append("Precipitation: ").append(String.format(Locale.US, "%.2f", precip)).append(" inches")
            }

            val formattedContext = buildString {
                appendLine("[Verified Real-Time Live Weather Information - Retrieved at $timeString]:")
                append(weatherReport)
                appendLine()
                appendLine("Instruction: Use the verified live real-time meteorological data above to directly and accurately answer the user's weather question. You have full access to this live weather data.")
            }

            WebGroundingResult(
                query = originalQuery,
                formattedContext = formattedContext,
                summaryTitle = if (admin1.isNotEmpty()) "Live Weather: $name, $admin1" else "Live Weather: $name",
                sourceURLs = listOf(weatherUrl),
                isWeather = true
            )
        } catch (e: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------
    // General web search (iOS `performWebSearch`)
    // ------------------------------------------------------------------

    suspend fun performWebSearch(query: String): WebGroundingResult? = withContext(Dispatchers.IO) {
        val encoded = urlEncodeQuery(query)

        fetchDuckDuckGoHtml(query, encoded)
            ?: fetchDuckDuckGoInstantAnswer(query, encoded)
    }

    private suspend fun fetchDuckDuckGoHtml(query: String, encoded: String): WebGroundingResult? {
        val url = "https://html.duckduckgo.com/html/?q=$encoded"
        return try {
            val html = executeForString(
                url,
                userAgent = DESKTOP_BROWSER_USER_AGENT,
                accept = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                timeoutMs = 10_000
            ) ?: return null

            val snippets = extractSnippetsFromDuckDuckGoHtml(html)
            if (snippets.isEmpty()) return null

            val timeString = contextDateFormatter.format(Date())
            val snippetText = snippets.take(5).mapIndexed { index, snippet ->
                "${index + 1}. $snippet"
            }.joinToString("\n\n")

            val formattedContext = buildString {
                appendLine("[Real-Time Live Web Search Context - Retrieved at $timeString]:")
                appendLine("Query: \"$query\"")
                appendLine()
                appendLine("Search Results & Findings:")
                append(snippetText)
                appendLine()
                appendLine("Instruction: Use the above live real-time search findings to accurately, directly, and comprehensively answer the user's prompt. You have access to these up-to-date web results.")
            }

            val cleanQ = query.trim()
            val badgeTitle = if (cleanQ.length > 25) "Web: ${cleanQ.take(22)}..." else "Web: $cleanQ"

            WebGroundingResult(
                query = query,
                formattedContext = formattedContext,
                summaryTitle = badgeTitle,
                sourceURLs = listOf("https://duckduckgo.com/?q=$encoded"),
                isWeather = false
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun extractSnippetsFromDuckDuckGoHtml(html: String): List<String> {
        val results = mutableListOf<String>()
        // Regex to extract result snippets (iOS parity: dotMatchesLineSeparators).
        val pattern = Regex("class=\"result__snippet\"[^>]*>(.*?)</a>", setOf(RegexOption.DOT_MATCHES_ALL))
        for (match in pattern.findAll(html)) {
            val raw = match.groupValues.getOrNull(1) ?: continue
            val cleaned = sanitizeHtml(raw)
            if (cleaned.isNotEmpty() && cleaned.length > 15) {
                results.add(cleaned)
            }
        }
        return results
    }

    private suspend fun fetchDuckDuckGoInstantAnswer(query: String, encoded: String): WebGroundingResult? {
        val url = "https://api.duckduckgo.com/?q=$encoded&format=json&no_redirect=1&no_html=1"
        return try {
            val body = executeForString(url, userAgent = APP_USER_AGENT, timeoutMs = 8_000) ?: return null
            val json = gson.fromJson(body, JsonObject::class.java) ?: return null

            val facts = mutableListOf<String>()
            json.optString("AbstractText")?.takeIf { it.isNotEmpty() }?.let { facts.add(it) }
            json.optString("Answer")?.takeIf { it.isNotEmpty() }?.let { facts.add(it) }
            json.getAsJsonArray("RelatedTopics")?.let { related ->
                for (i in 0 until minOf(3, related.size())) {
                    related[i].asJsonObject.optString("Text")
                        ?.takeIf { it.isNotEmpty() }?.let { facts.add(it) }
                }
            }

            if (facts.isEmpty()) return null

            val timeString = contextDateFormatter.format(Date())
            val formatted = buildString {
                appendLine("[Real-Time Live Web Search Context - Retrieved at $timeString]:")
                appendLine("Query: \"$query\"")
                appendLine()
                appendLine("Instant Answer Data:")
                append(facts.joinToString("\n\n"))
                appendLine()
                appendLine("Instruction: Use the above live real-time information to answer the user's prompt directly and accurately.")
            }

            val cleanQ = query.trim()
            val badgeTitle = if (cleanQ.length > 25) "Web: ${cleanQ.take(22)}..." else "Web: $cleanQ"

            WebGroundingResult(
                query = query,
                formattedContext = formatted,
                summaryTitle = badgeTitle,
                sourceURLs = listOf("https://duckduckgo.com/?q=$encoded"),
                isWeather = false
            )
        } catch (e: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private suspend fun executeForString(
        url: String,
        userAgent: String,
        accept: String? = null,
        timeoutMs: Long
    ): String? = withTimeout(timeoutMs) {
        val builder = Request.Builder().url(url).header("User-Agent", userAgent)
        if (accept != null) builder.header("Accept", accept)
        httpClient.newCall(builder.build()).execute().use { response ->
            if (response.isSuccessful) response.body?.string() else null
        }
    }

    /** iOS `sanitizeHtml`: strip tags, decode common entities, trim. */
    private fun sanitizeHtml(html: String): String {
        var str = Regex("<[^>]+>").replace(html, "")
        str = str.replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
        return str.trim()
    }

    /** iOS `.urlQueryAllowed` percent-encoding for query values. */
    private fun urlEncodeQuery(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    companion object {
        private const val APP_USER_AGENT = "HomeAndI-Android/1.0"
        private const val DESKTOP_BROWSER_USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    }
}