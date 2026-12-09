package app.freeraven.web

import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private class FakeProvider(
    override val id: String,
    override val needsKey: Boolean = false,
    var configured: Boolean = true,
    var behaviour: (String, Int) -> List<SearchResult> = { _, _ -> emptyList() },
) : SearchProvider {
    override val name = id
    val calls = mutableListOf<Int>()
    override suspend fun isConfigured() = configured
    override suspend fun search(query: String, maxResults: Int): List<SearchResult> {
        calls += maxResults
        return behaviour(query, maxResults)
    }
}

private fun hits(id: String, n: Int) = List(n) { SearchResult("t$it", "https://$id.example/$it", "s", id) }

class WebSearchChainTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var harness: SettingsHarness
    private val builtin = FakeProvider("builtin")
    private val searxng = FakeProvider("searxng")
    private val brave = FakeProvider("brave", needsKey = true)
    private val tavily = FakeProvider("tavily", needsKey = true)
    private lateinit var chain: WebSearchChain

    @Before fun setUp() {
        harness = SettingsHarness(tmp)
        // Deliberately not in default order: the chain must take the order from settings.
        chain = WebSearchChain(listOf(tavily, brave, searxng, builtin), harness.settings)
    }

    @After fun tearDown() = harness.close()

    @Test fun `first provider with results wins in default order`() = runTest {
        builtin.behaviour = { _, n -> hits("builtin", n) }
        brave.behaviour = { _, n -> hits("brave", n) }
        val out = chain.search("android", 3)
        assertEquals("builtin", out.providerId)
        assertEquals(3, out.results.size)
        assertTrue(out.errors.isEmpty())
        assertTrue(brave.calls.isEmpty())
    }

    @Test fun `falls back and collects failures, empties and skips`() = runTest {
        builtin.behaviour = { _, _ -> throw SearchException("Built-in search was blocked", "builtin") }
        searxng.configured = false
        brave.behaviour = { _, _ -> emptyList() }
        tavily.behaviour = { _, n -> hits("tavily", n) }
        val out = chain.search("android")
        assertEquals("tavily", out.providerId)
        assertEquals(5, out.results.size)
        assertEquals(
            listOf("builtin: Built-in search was blocked", "searxng: skipped (not set up)", "brave: no results"),
            out.errors,
        )
    }

    @Test fun `skipped key providers say so`() = runTest {
        brave.configured = false
        tavily.configured = false
        val out = chain.search("android")
        assertNull(out.providerId)
        assertTrue(out.results.isEmpty())
        assertEquals(
            listOf("builtin: no results", "searxng: no results", "brave: skipped (no API key)", "tavily: skipped (no API key)"),
            out.errors,
        )
    }

    @Test fun `user order and disabled providers are respected`() = runTest {
        harness.settings.setProviderOrder(listOf("brave", "tavily"))
        harness.settings.setEnabled("brave", false)
        tavily.behaviour = { _, n -> hits("tavily", n) }
        builtin.behaviour = { _, n -> hits("builtin", n) }
        val out = chain.search("android")
        assertEquals("tavily", out.providerId)
        assertTrue(brave.calls.isEmpty())
        assertTrue(builtin.calls.isEmpty())
        assertTrue(out.errors.isEmpty()) // disabled providers are left out silently
    }

    @Test fun `unexpected exceptions are caught too`() = runTest {
        builtin.behaviour = { _, _ -> throw IllegalStateException("boom") }
        searxng.behaviour = { _, n -> hits("searxng", n) }
        val out = chain.search("android")
        assertEquals("searxng", out.providerId)
        assertEquals(listOf("builtin: boom"), out.errors)
    }

    @Test fun `maxResults is clamped and passed to providers`() = runTest {
        builtin.behaviour = { _, _ -> hits("builtin", 30) }
        val out = chain.search("android", 100)
        assertEquals(listOf(20), builtin.calls)
        assertEquals(20, out.results.size)
        chain.search("android", 0)
        assertEquals(1, builtin.calls.last())
    }

    @Test fun `blank query does not hit providers`() = runTest {
        val out = chain.search("   ")
        assertNull(out.providerId)
        assertTrue(builtin.calls.isEmpty())
        assertEquals(1, out.errors.size)
    }
}

class WebSearchSettingsTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var harness: SettingsHarness
    private val settings get() = harness.settings

    @Before fun setUp() { harness = SettingsHarness(tmp) }
    @After fun tearDown() = harness.close()

    @Test fun defaults() = runTest {
        assertEquals(listOf("builtin", "searxng", "brave", "tavily"), settings.providerOrder())
        assertEquals(5, settings.resultsPerSearch())
        assertNull(settings.searxngUrl())
        assertTrue(SearchProviderIds.DEFAULT_ORDER.all { settings.isEnabled(it) })
    }

    @Test fun `order is normalised`() = runTest {
        settings.setProviderOrder(listOf("tavily", "bogus", "tavily", "searxng"))
        assertEquals(listOf("tavily", "searxng", "builtin", "brave"), settings.providerOrder())
    }

    @Test fun `results per search is clamped`() = runTest {
        settings.setResultsPerSearch(50)
        assertEquals(20, settings.resultsPerSearch())
        settings.setResultsPerSearch(0)
        assertEquals(1, settings.resultsPerSearch())
    }

    @Test fun `searxng url goes through endpoint policy`() = runTest {
        assertTrue(settings.setSearxngUrl("http://search.example.com") != null)
        assertNull(settings.searxngUrl())
        assertNull(settings.setSearxngUrl("https://search.example.com/"))
        assertEquals("https://search.example.com", settings.searxngUrl())
        assertNull(settings.setSearxngUrl("http://192.168.1.5:8888"))
        assertEquals("http://192.168.1.5:8888", settings.searxngUrl())
        settings.setSearxngUrl("")
        assertNull(settings.searxngUrl())
    }

    @Test fun `keys live in the secret store under web names`() {
        settings.setBraveKey("b")
        settings.setTavilyKey("t")
        assertEquals(mapOf("web.key.brave" to "b", "web.key.tavily" to "t"), harness.secrets.values)
        assertTrue(settings.hasBraveKey())
        settings.setBraveKey(null)
        assertNull(settings.braveKey())
    }
}
