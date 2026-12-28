package es.zombielawng.nom.homeandi.data.remote

import es.zombielawng.nom.homeandi.util.SearchIntentHeuristics
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.util.concurrent.TimeUnit

/**
 * Phase 7.1: port of iOS `WebSearchServiceTests.testMockedWeatherFetchParsesWttrJson`
 * plus DDG HTML-snippet parsing coverage. The service takes an injectable
 * OkHttpClient, so tests point it at a MockWebServer via a redirect interceptor.
 */
class WebGroundingServiceTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    /** Client whose requests are rewritten to the MockWebServer (path preserved). */
    private fun testClient(): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val original = chain.request()
            val rewritten = original.newBuilder()
                .url(server.url(original.url.encodedPath + "?" + original.url.encodedQuery))
                .build()
            chain.proceed(rewritten)
        }
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private val wttrJson = """
    {
      "nearest_area": [{
        "areaName": [{"value": "Austin"}],
        "region": [{"value": "Texas"}],
        "country": [{"value": "United States of America"}]
      }],
      "current_condition": [{
        "temp_F": "78",
        "temp_C": "26",
        "FeelsLikeF": "80",
        "humidity": "55",
        "windspeedMiles": "8",
        "winddir16Point": "SSE",
        "weatherDesc": [{"value": "Partly cloudy"}]
      }],
      "weather": [{
        "date": "2026-12-05",
        "maxtempF": "82",
        "mintempF": "61"
      }]
    }
    """.trimIndent()

    @Test
    fun `mocked weather fetch parses wttr json`() = runTest {
        server.enqueue(MockResponse().setResponseCode(HttpURLConnection.HTTP_OK).setBody(wttrJson))

        val service = WebGroundingService(testClient())
        val result = service.fetchWeather("current weather for Austin, TX 78701")

        assertNotNull("Mocked weather fetch should return a valid parsed result", result)
        result!!
        assertTrue(result.isWeather)
        assertTrue(result.formattedContext.contains("Austin"))
        assertTrue(result.formattedContext.contains("78"))
        assertTrue(result.summaryTitle.contains("Austin"))
    }

    @Test
    fun `weather ladder falls back to text format when json fails`() = runTest {
        // wttr.in JSON -> 500; wttr.in text -> plain report.
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(
            MockResponse()
                .setResponseCode(HttpURLConnection.HTTP_OK)
                .setBody("Austin: ⛅️ +78°F (feels like +80°F), wind S 8mph, humidity 55%, Partly cloudy")
        )

        val service = WebGroundingService(testClient())
        val result = service.fetchWeather("current weather for Austin, TX 78701")

        assertNotNull(result)
        assertTrue(result!!.isWeather)
        assertTrue(result.formattedContext.contains("Austin"))
        assertEquals("Live Weather Report", result.summaryTitle)
    }

    @Test
    fun `all weather endpoints failing returns null`() = runTest {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(500)) }

        val service = WebGroundingService(testClient())
        val result = service.fetchWeather("current weather for Austin, TX 78701")
        assertNull(result)
    }

    @Test
    fun `ddg html snippets are extracted and formatted`() = runTest {
        val html = """
            <html><body>
            <div class="result"><a class="result__snippet" href="#">Short</a></div>
            <div class="result"><a class="result__snippet" href="#">This is a meaningful snippet about the query topic.</a></div>
            <div class="result"><a class="result__snippet" href="#">Another &lt;b&gt;snippet&lt;/b&gt; with entities &amp; more text.</a></div>
            </body></html>
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(HttpURLConnection.HTTP_OK).setBody(html))

        val service = WebGroundingService(testClient())
        val result = service.performWebSearch("latest MLX release")

        assertNotNull(result)
        result!!
        assertFalse(result.isWeather)
        assertTrue(result.formattedContext.contains("meaningful snippet"))
        assertTrue(result.formattedContext.contains("entities & more text"))
        assertFalse("Snippets <= 15 chars must be dropped", result.formattedContext.contains(">Short"))
        assertTrue(result.summaryTitle.startsWith("Web: "))
    }

    @Test
    fun `ddg html empty results fall back to instant answer`() = runTest {
        // HTML scrape yields no snippets -> Instant Answer API provides facts.
        server.enqueue(MockResponse().setResponseCode(200).setBody("<html><body>no results</body></html>"))
        server.enqueue(
            MockResponse()
                .setResponseCode(HttpURLConnection.HTTP_OK)
                .setBody("""{"AbstractText":"The Eiffel Tower is a wrought-iron lattice tower in Paris.","Answer":"","RelatedTopics":[]}""")
        )

        val service = WebGroundingService(testClient())
        val result = service.performWebSearch("Eiffel Tower")

        assertNotNull(result)
        assertTrue(result!!.formattedContext.contains("Eiffel Tower is a wrought-iron lattice tower"))
        assertTrue(result.formattedContext.contains("Instant Answer Data"))
    }

    @Test
    fun `searchOrRetrieve routes weather queries to the weather ladder`() = runTest {
        server.enqueue(MockResponse().setResponseCode(HttpURLConnection.HTTP_OK).setBody(wttrJson))

        val service = WebGroundingService(testClient())
        val result = service.searchOrRetrieve("weather in Austin")

        assertNotNull(result)
        assertTrue(result!!.isWeather)
    }

    @Test
    fun `searchOrRetrieve with blank query returns null`() = runTest {
        val service = WebGroundingService(testClient())
        assertNull(service.searchOrRetrieve("   "))
    }

    // ---------- Heuristics sanity (ported from iOS WebSearchServiceTests) ----------

    @Test
    fun `location extraction for city state and zip`() {
        val loc1 = SearchIntentHeuristics.extractLocation("What is the current weather in Austin, TX 78701?")
        assertTrue(loc1.contains("Austin") || loc1.contains("78701"))

        val loc3 = SearchIntentHeuristics.extractLocation("weather in 78701")
        assertEquals("78701", loc3)
    }
}
