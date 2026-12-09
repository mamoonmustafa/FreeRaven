package app.freeraven.web

import app.freeraven.web.search.BraveSearchProvider
import app.freeraven.web.search.BraveWire
import app.freeraven.web.search.SearxngSearchProvider
import app.freeraven.web.search.SearxngWire
import app.freeraven.web.search.TavilySearchProvider
import app.freeraven.web.search.TavilyWire
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

abstract class ProviderTestBase {
    @get:Rule val tmp = TemporaryFolder()
    lateinit var server: MockWebServer
    lateinit var harness: SettingsHarness
    val settings get() = harness.settings

    @Before fun startServer() {
        server = MockWebServer().apply { start() }
        harness = SettingsHarness(tmp)
    }

    @After fun stopServer() {
        server.shutdown()
        harness.close()
    }

    fun json(body: String, code: Int = 200) =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    suspend fun assertHttpError(code: Int, expected: String, call: suspend () -> Unit) {
        server.enqueue(json("""{"error":"x"}""", code))
        val e = expectSearchException(call)
        assertTrue("HTTP $code → ${e.message}", e.message!!.contains(expected, ignoreCase = true))
    }
}

class BraveTest : ProviderTestBase() {
    private fun provider() = BraveSearchProvider(testHttp, settings, server.url("/res/v1/web/search").toString())

    @Test fun `parses fixture and strips markup`() {
        val results = BraveWire.parse(resource("api/brave_web.json"), 10)
        assertEquals(3, results.size)
        assertEquals("Android | Do More With Google on Android Phones & Devices", results[0].title)
        assertEquals("Discover more about Android & learn how our devices can help you.", results[0].snippet)
        assertEquals("https://en.wikipedia.org/wiki/Android_(operating_system)", results[2].url)
        assertTrue(results.all { it.source == "brave" })
    }

    @Test fun `no web section means no results`() {
        assertTrue(BraveWire.parse("""{"type":"search","query":{"original":"x"}}""", 5).isEmpty())
    }

    @Test fun `not configured without key`() = runTest {
        assertFalse(provider().isConfigured())
        assertEquals("Brave Search API key is not set", expectSearchException { provider().search("x") }.message)
        settings.setBraveKey("  BSAkey  ")
        assertTrue(provider().isConfigured())
        assertEquals("BSAkey", harness.secrets.values[WebSearchSettings.BRAVE_KEY])
    }

    @Test fun `sends key header and count`() = runTest {
        settings.setBraveKey("BSAkey")
        server.enqueue(json(resource("api/brave_web.json")))
        val results = provider().search("android phones", 2)
        assertEquals(2, results.size)
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("BSAkey", req.getHeader("X-Subscription-Token"))
        assertEquals("android phones", req.requestUrl!!.queryParameter("q"))
        assertEquals("2", req.requestUrl!!.queryParameter("count"))
        assertEquals("FreeRaven/0.2 (Android)", req.getHeader("User-Agent"))
    }

    @Test fun `count is capped at 20`() = runTest {
        settings.setBraveKey("k")
        server.enqueue(json(resource("api/brave_web.json")))
        provider().search("x", 50)
        assertEquals("20", server.takeRequest().requestUrl!!.queryParameter("count"))
    }

    @Test fun `maps http errors`() = runTest {
        settings.setBraveKey("bad")
        assertHttpError(401, "rejected the API key") { provider().search("x") }
        assertHttpError(429, "rate limit") { provider().search("x") }
        assertHttpError(503, "server error (HTTP 503)") { provider().search("x") }
    }

    @Test fun `garbage body is a clear error`() = runTest {
        settings.setBraveKey("k")
        server.enqueue(json("<html>oops</html>"))
        assertEquals("Brave Search returned an unexpected response.", expectSearchException { provider().search("x") }.message)
    }
}

class TavilyTest : ProviderTestBase() {
    private fun provider() = TavilySearchProvider(testHttp, settings, server.url("/search").toString())

    @Test fun `parses fixture`() {
        val results = TavilyWire.parse(resource("api/tavily_search.json"), 10)
        assertEquals(3, results.size)
        assertEquals("https://developer.android.com/", results[1].url)
        assertEquals("Build apps for Android phones, tablets and more.", results[1].snippet)
        assertTrue(results.all { it.source == "tavily" })
    }

    @Test fun `missing results array is an error`() {
        expectSearchExceptionBlocking { TavilyWire.parse("""{"detail":{"error":"x"}}""", 5) }
    }

    @Test fun `posts json with bearer key`() = runTest {
        settings.setTavilyKey("tvly-abc")
        server.enqueue(json(resource("api/tavily_search.json")))
        val results = provider().search("android", 3)
        assertEquals(3, results.size)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("Bearer tvly-abc", req.getHeader("Authorization"))
        val body = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals("android", body["query"]!!.jsonPrimitive.content)
        assertEquals(3, body["max_results"]!!.jsonPrimitive.int)
        assertEquals("basic", body["search_depth"]!!.jsonPrimitive.content)
    }

    @Test fun `maps http errors`() = runTest {
        settings.setTavilyKey("bad")
        assertHttpError(401, "rejected the API key") { provider().search("x") }
        assertHttpError(429, "rate limit") { provider().search("x") }
        assertHttpError(432, "usage limit") { provider().search("x") }
        assertHttpError(500, "server error (HTTP 500)") { provider().search("x") }
    }

    @Test fun `not configured without key`() = runTest {
        assertFalse(provider().isConfigured())
        settings.setTavilyKey("tvly-abc")
        assertTrue(provider().isConfigured())
        settings.setTavilyKey("")
        assertFalse(provider().isConfigured())
    }
}

class SearxngTest : ProviderTestBase() {
    private fun provider() = SearxngSearchProvider(testHttp, settings)

    @Test fun `parses fixture, skips duplicates and non-http urls`() {
        val results = SearxngWire.parse(resource("api/searxng_search.json"), 10)
        assertEquals(listOf("https://www.android.com/", "https://developer.android.com/"), results.map { it.url })
        assertEquals("", results[1].snippet)
        assertTrue(results.all { it.source == "searxng" })
    }

    @Test fun `queries the configured server`() = runTest {
        assertFalse(provider().isConfigured())
        assertEquals(null, settings.setSearxngUrl("http://127.0.0.1:${server.port}/searx/"))
        assertTrue(provider().isConfigured())
        server.enqueue(json(resource("api/searxng_search.json")))
        val results = provider().search("android", 1)
        assertEquals(1, results.size)
        val req = server.takeRequest()
        assertEquals("/searx/search", req.requestUrl!!.encodedPath)
        assertEquals("json", req.requestUrl!!.queryParameter("format"))
        assertEquals("android", req.requestUrl!!.queryParameter("q"))
    }

    @Test fun `403 explains json format setting`() = runTest {
        settings.setSearxngUrl("http://127.0.0.1:${server.port}/")
        assertHttpError(403, "search.formats") { provider().search("x") }
        assertHttpError(429, "rate limit") { provider().search("x") }
        assertHttpError(502, "server error (HTTP 502)") { provider().search("x") }
    }

    @Test fun `non-json reply is an error`() = runTest {
        settings.setSearxngUrl("http://127.0.0.1:${server.port}/")
        server.enqueue(MockResponse().setBody("<html>SearXNG</html>"))
        assertEquals("SearXNG returned an unexpected response.", expectSearchException { provider().search("x") }.message)
    }

    @Test fun `unreachable server is a network error`() = runTest {
        val url = "http://127.0.0.1:${server.port}/"
        server.shutdown()
        settings.setSearxngUrl(url)
        assertTrue(expectSearchException { provider().search("x") }.message!!.contains("network error"))
    }
}

fun expectSearchExceptionBlocking(block: () -> Unit): SearchException =
    try {
        block()
        throw AssertionError("expected SearchException")
    } catch (e: SearchException) {
        e
    }
