package app.freeraven.web.search

import app.freeraven.web.SearchException
import app.freeraven.web.SearchProvider
import app.freeraven.web.SearchProviderIds
import app.freeraven.web.SearchResult
import app.freeraven.web.internal.USER_AGENT
import app.freeraven.web.internal.withCallTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Free search without a key: DuckDuckGo's no-JavaScript HTML results page, parsed
 * by [DuckDuckGoParser]. Unofficial; DuckDuckGo can block or change it at any time.
 */
@Singleton
class BuiltinSearchProvider internal constructor(
    http: OkHttpClient,
    private val endpoint: String,
) : SearchProvider {

    @Inject constructor(http: OkHttpClient) : this(http, ENDPOINT)

    private val http = http.withCallTimeout(20)

    override val id = SearchProviderIds.BUILTIN
    override val name = "Built-in (DuckDuckGo)"
    override val needsKey = false

    override suspend fun isConfigured() = true

    override suspend fun search(query: String, maxResults: Int): List<SearchResult> {
        val q = query.trim()
        if (q.isEmpty()) throw SearchException("Empty search query", id)
        // html.duckduckgo.com is the no-JavaScript page: it expects a form POST from a browser and
        // often blocks unknown user agents.
        val request = Request.Builder().url(endpoint.toHttpUrl())
            .post(okhttp3.FormBody.Builder().add("q", q).build())
            .header("User-Agent", BROWSER_UA)
            .header("Accept", "text/html")
            .build()
        val reply = http.fetch(request, id, name)
        if (reply.code !in 200..299 && reply.code !in BLOCK_CODES) throw httpFailure(reply.code, id, name, keyed = false)
        return when (val page = DuckDuckGoParser.parse(reply.body, clampResults(maxResults), reply.code, id)) {
            is DuckDuckGoParser.Page.Results -> page.results
            DuckDuckGoParser.Page.NoResults -> emptyList()
            is DuckDuckGoParser.Page.Blocked -> throw SearchException(BLOCKED_MESSAGE, id)
        }
    }

    companion object {
        const val ENDPOINT = "https://html.duckduckgo.com/html/"
        const val BROWSER_UA = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
        const val BLOCKED_MESSAGE = "Built-in search was blocked; add SearXNG, Brave or Tavily in Settings → Web search"
        private val BLOCK_CODES = setOf(202, 403, 418, 429)
    }
}
