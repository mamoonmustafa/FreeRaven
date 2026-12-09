package app.freeraven.web.search

import app.freeraven.inference.cloud.EndpointPolicy
import app.freeraven.web.SearchException
import app.freeraven.web.SearchProvider
import app.freeraven.web.SearchProviderIds
import app.freeraven.web.SearchResult
import app.freeraven.web.WebSearchSettings
import app.freeraven.web.internal.USER_AGENT
import app.freeraven.web.internal.withCallTimeout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject
import javax.inject.Singleton

private fun requireQuery(query: String, id: String): String =
    query.trim().ifEmpty { throw SearchException("Empty search query", id) }

/**
 * The user's own SearXNG instance, JSON API: `GET <base>/search?q=...&format=json`.
 * The instance must have `json` listed under `search.formats` in its settings.yml.
 */
@Singleton
class SearxngSearchProvider @Inject constructor(
    http: OkHttpClient,
    private val settings: WebSearchSettings,
) : SearchProvider {
    private val http = http.withCallTimeout(20)

    override val id = SearchProviderIds.SEARXNG
    override val name = "SearXNG"
    override val needsKey = false

    override suspend fun isConfigured() = settings.searxngUrl() != null

    override suspend fun search(query: String, maxResults: Int): List<SearchResult> {
        val q = requireQuery(query, id)
        val saved = settings.searxngUrl() ?: throw SearchException("SearXNG server URL is not set", id)
        val base = when (val r = EndpointPolicy.check(saved)) {
            is EndpointPolicy.Result.Ok -> r.normalized
            is EndpointPolicy.Result.Rejected -> throw SearchException("SearXNG URL rejected: ${r.reason}", id)
        }
        val url = (base.trimEnd('/') + "/search").toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("q", q)
            ?.addQueryParameter("format", "json")
            ?.build() ?: throw SearchException("SearXNG URL is not valid", id)
        val request = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()
        val reply = http.fetch(request, id, name)
        if (reply.code == 403) {
            throw SearchException("SearXNG refused JSON output (HTTP 403). Enable \"json\" under search.formats in the server's settings.yml.", id)
        }
        if (reply.code !in 200..299) throw httpFailure(reply.code, id, name, keyed = false)
        return SearxngWire.parse(reply.body, clampResults(maxResults))
    }
}

/** SearXNG JSON: `{"query":..., "results":[{"url","title","content","engine",...}], ...}`. */
internal object SearxngWire {
    fun parse(body: String, maxResults: Int): List<SearchResult> {
        val root = parseJson(body, SearchProviderIds.SEARXNG, "SearXNG")
        val items = root.arr("results")?.filterIsInstance<JsonObject>()
            ?: throw SearchException("SearXNG returned an unexpected response.", SearchProviderIds.SEARXNG)
        return buildResults(items, maxResults, SearchProviderIds.SEARXNG, snippetField = "content")
    }
}

/** Brave Search API: `GET https://api.search.brave.com/res/v1/web/search?q=...&count=N`, key in `X-Subscription-Token`. */
@Singleton
class BraveSearchProvider internal constructor(
    http: OkHttpClient,
    private val settings: WebSearchSettings,
    private val endpoint: String,
) : SearchProvider {

    @Inject constructor(http: OkHttpClient, settings: WebSearchSettings) : this(http, settings, ENDPOINT)

    private val http = http.withCallTimeout(20)

    override val id = SearchProviderIds.BRAVE
    override val name = "Brave Search"
    override val needsKey = true

    override suspend fun isConfigured() = withContext(Dispatchers.IO) { settings.braveKey() != null }

    override suspend fun search(query: String, maxResults: Int): List<SearchResult> {
        val q = requireQuery(query, id)
        val key = withContext(Dispatchers.IO) { settings.braveKey() }
            ?: throw SearchException("Brave Search API key is not set", id)
        val n = clampResults(maxResults)
        val url = endpoint.toHttpUrl().newBuilder()
            .addQueryParameter("q", q)
            .addQueryParameter("count", n.toString())
            .build()
        // No manual Accept-Encoding: OkHttp adds gzip itself and decompresses transparently.
        val request = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .header("X-Subscription-Token", key)
            .build()
        val reply = http.fetch(request, id, name)
        if (reply.code !in 200..299) throw httpFailure(reply.code, id, name, keyed = true)
        return BraveWire.parse(reply.body, n)
    }

    companion object {
        const val ENDPOINT = "https://api.search.brave.com/res/v1/web/search"
    }
}

/** Brave JSON: `{"type":"search", "web":{"results":[{"title","url","description",...}]}}`; `web` is absent when there are no hits. */
internal object BraveWire {
    fun parse(body: String, maxResults: Int): List<SearchResult> {
        val root = parseJson(body, SearchProviderIds.BRAVE, "Brave Search")
        val web = root["web"] as? JsonObject ?: return emptyList()
        val items = web.arr("results")?.filterIsInstance<JsonObject>().orEmpty()
        return buildResults(items, maxResults, SearchProviderIds.BRAVE, snippetField = "description")
    }
}

/** Tavily Search API: `POST https://api.tavily.com/search` with `Authorization: Bearer <key>` and a JSON body. */
@Singleton
class TavilySearchProvider internal constructor(
    http: OkHttpClient,
    private val settings: WebSearchSettings,
    private val endpoint: String,
) : SearchProvider {

    @Inject constructor(http: OkHttpClient, settings: WebSearchSettings) : this(http, settings, ENDPOINT)

    private val http = http.withCallTimeout(30)

    override val id = SearchProviderIds.TAVILY
    override val name = "Tavily"
    override val needsKey = true

    override suspend fun isConfigured() = withContext(Dispatchers.IO) { settings.tavilyKey() != null }

    override suspend fun search(query: String, maxResults: Int): List<SearchResult> {
        val q = requireQuery(query, id)
        val key = withContext(Dispatchers.IO) { settings.tavilyKey() }
            ?: throw SearchException("Tavily API key is not set", id)
        val n = clampResults(maxResults)
        val body = buildJsonObject {
            put("query", q)
            put("max_results", n)
            put("search_depth", "basic")
            put("include_answer", false)
            put("include_raw_content", false)
            put("include_images", false)
        }
        val request = Request.Builder().url(endpoint)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $key")
            .post(body.toString().toRequestBody(JSON))
            .build()
        val reply = http.fetch(request, id, name)
        when (reply.code) {
            in 200..299 -> Unit
            432, 433 -> throw SearchException("Tavily usage limit of your plan is reached (HTTP ${reply.code}).", id)
            else -> throw httpFailure(reply.code, id, name, keyed = true)
        }
        return TavilyWire.parse(reply.body, n)
    }

    companion object {
        const val ENDPOINT = "https://api.tavily.com/search"
        private val JSON = "application/json".toMediaType()
    }
}

/** Tavily JSON: `{"query":..., "results":[{"title","url","content","score",...}], "response_time":...}`. */
internal object TavilyWire {
    fun parse(body: String, maxResults: Int): List<SearchResult> {
        val root = parseJson(body, SearchProviderIds.TAVILY, "Tavily")
        val items = root.arr("results")?.filterIsInstance<JsonObject>()
            ?: throw SearchException("Tavily returned an unexpected response.", SearchProviderIds.TAVILY)
        return buildResults(items, maxResults, SearchProviderIds.TAVILY, snippetField = "content")
    }
}
