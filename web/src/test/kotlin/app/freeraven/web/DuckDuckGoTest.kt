package app.freeraven.web

import app.freeraven.web.search.BuiltinSearchProvider
import app.freeraven.web.search.DuckDuckGoParser
import app.freeraven.web.search.DuckDuckGoParser.Page
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class DuckDuckGoParserTest {

    @Test fun `parses real results page fixture`() {
        val page = DuckDuckGoParser.parse(resource("ddg/results_android.html"), maxResults = 10)
        val results = (page as Page.Results).results
        assertEquals(5, results.size)
        val first = results[0]
        assertEquals("Android | Do More With Google on Android Phones & Devices", first.title)
        assertEquals("https://www.android.com/", first.url)
        assertTrue(first.snippet, first.snippet.startsWith("Discover more about Android & learn"))
        assertEquals("builtin", first.source)
        assertEquals("https://developer.android.com/studio", results[1].url)
        results.forEach { assertTrue(it.url, it.url.startsWith("https://") && "duckduckgo.com" !in it.url) }
    }

    @Test fun `respects maxResults`() {
        val page = DuckDuckGoParser.parse(resource("ddg/results_android.html"), maxResults = 2) as Page.Results
        assertEquals(2, page.results.size)
    }

    @Test fun `skips ads, javascript targets and duplicates, keeps direct links`() {
        val page = DuckDuckGoParser.parse(resource("ddg/with_ad.html"), maxResults = 10) as Page.Results
        assertEquals(
            listOf("https://kotlinlang.org/docs/home.html?a=1&b=2", "https://github.com/JetBrains/kotlin"),
            page.results.map { it.url },
        )
        assertEquals("Kotlin Docs | Kotlin", page.results[0].title)
        assertEquals("Official Kotlin documentation.", page.results[0].snippet)
    }

    @Test fun `decodes redirect links`() {
        assertEquals(
            "https://support.google.com/android/?hl=en",
            DuckDuckGoParser.decodeLink("//duckduckgo.com/l/?uddg=https%3A%2F%2Fsupport.google.com%2Fandroid%2F%3Fhl%3Den&rut=8e53"),
        )
        assertEquals(
            "https://en.wikipedia.org/wiki/Android_(operating_system)",
            DuckDuckGoParser.decodeLink("/l/?uddg=https%3A%2F%2Fen.wikipedia.org%2Fwiki%2FAndroid_(operating_system)"),
        )
        assertEquals(
            "https://example.com/a%20b",
            DuckDuckGoParser.decodeLink("https://duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fa%20b"),
        )
        assertEquals("https://example.org/page", DuckDuckGoParser.decodeLink("https://example.org/page"))
    }

    @Test fun `rejects ad, internal and non-http links`() {
        assertNull(DuckDuckGoParser.decodeLink("https://duckduckgo.com/y.js?ad_domain=x.com"))
        assertNull(DuckDuckGoParser.decodeLink("//duckduckgo.com/?q=android"))
        assertNull(DuckDuckGoParser.decodeLink("//duckduckgo.com/l/?uddg=javascript%3Aalert(1)"))
        assertNull(DuckDuckGoParser.decodeLink("//duckduckgo.com/l/?rut=abc"))
        assertNull(DuckDuckGoParser.decodeLink("javascript:alert(1)"))
        assertNull(DuckDuckGoParser.decodeLink(""))
    }

    @Test fun `detects challenge page`() {
        assertTrue(DuckDuckGoParser.parse(resource("ddg/challenge.html"), 5) is Page.Blocked)
    }

    @Test fun `treats 202 and 429 as blocked`() {
        assertTrue(DuckDuckGoParser.parse(resource("ddg/results_android.html"), 5, httpStatus = 202) is Page.Blocked)
        assertTrue(DuckDuckGoParser.parse("", 5, httpStatus = 429) is Page.Blocked)
    }

    @Test fun `unknown page without results layout is blocked, real empty page is no results`() {
        assertTrue(DuckDuckGoParser.parse("<html><body><p>Something else</p></body></html>", 5) is Page.Blocked)
        assertEquals(Page.NoResults, DuckDuckGoParser.parse(resource("ddg/no_results.html"), 5))
    }
}

class BuiltinSearchProviderTest {
    private lateinit var server: MockWebServer
    private lateinit var provider: BuiltinSearchProvider

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        provider = BuiltinSearchProvider(testHttp, server.url("/html/").toString())
    }

    @After fun tearDown() = server.shutdown()

    @Test fun `fetches and parses results with a generic user agent`() = runTest {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html; charset=UTF-8").setBody(resource("ddg/results_android.html")))
        val results = provider.search("android kotlin", 3)
        assertEquals(3, results.size)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("q=android%20kotlin", req.body.readUtf8())
        assertEquals(BuiltinSearchProvider.BROWSER_UA, req.getHeader("User-Agent"))
    }

    @Test fun `blocked page throws the settings hint`() = runTest {
        server.enqueue(MockResponse().setResponseCode(202).setBody(resource("ddg/challenge.html")))
        val e = expectSearchException { provider.search("android") }
        assertEquals(BuiltinSearchProvider.BLOCKED_MESSAGE, e.message)
        assertEquals("builtin", e.providerId)

        server.enqueue(MockResponse().setBody(resource("ddg/challenge.html")))
        assertEquals(BuiltinSearchProvider.BLOCKED_MESSAGE, expectSearchException { provider.search("android") }.message)
    }

    @Test fun `no results page returns empty list`() = runTest {
        server.enqueue(MockResponse().setBody(resource("ddg/no_results.html")))
        assertTrue(provider.search("qqqzzzxxyy").isEmpty())
    }

    @Test fun `server error throws`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))
        assertTrue(expectSearchException { provider.search("android") }.message!!.contains("503"))
    }
}

suspend fun expectSearchException(block: suspend () -> Unit): SearchException {
    try {
        block()
    } catch (e: SearchException) {
        return e
    }
    fail("expected SearchException")
    throw AssertionError()
}
