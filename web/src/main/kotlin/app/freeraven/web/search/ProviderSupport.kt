package app.freeraven.web.search

import app.freeraven.web.SearchException
import app.freeraven.web.SearchResult
import app.freeraven.web.internal.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.IOException

internal const val MAX_PROVIDER_RESULTS = 20

/** HTTP status and body of a finished request. */
internal class HttpReply(val code: Int, val body: String)

/** Executes [request] off the main thread; network failures become [SearchException]. */
internal suspend fun OkHttpClient.fetch(request: Request, providerId: String, providerName: String): HttpReply =
    withContext(Dispatchers.IO) {
        try {
            await(request).use { resp -> HttpReply(resp.code, resp.body?.string().orEmpty()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw SearchException("$providerName: network error (${e.message ?: e.javaClass.simpleName})", providerId, e)
        }
    }

/** Maps a non-2xx status to a clear message. */
internal fun httpFailure(code: Int, providerId: String, providerName: String, keyed: Boolean): SearchException {
    val msg = when {
        keyed && (code == 401 || code == 403) -> "$providerName rejected the API key (HTTP $code). Check it in Settings → Web search."
        code == 429 -> "$providerName rate limit reached (HTTP 429). Try again later."
        code in 500..599 -> "$providerName server error (HTTP $code)."
        else -> "$providerName request failed (HTTP $code)."
    }
    return SearchException(msg, providerId)
}

internal fun parseJson(body: String, providerId: String, providerName: String): JsonObject =
    try {
        Json.parseToJsonElement(body) as? JsonObject
    } catch (e: Exception) {
        null
    } ?: throw SearchException("$providerName returned an unexpected response.", providerId)

internal fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.arr(name: String): JsonArray? = this[name] as? JsonArray

/** Some APIs put markup (e.g. `<strong>`) and entities in titles/snippets. */
internal fun plainText(s: String?): String =
    if (s.isNullOrBlank()) "" else if ('<' in s || '&' in s) Jsoup.parse(s).text().trim() else s.trim()

/** Builds results from JSON items, skipping entries without a usable http(s) URL, de-duplicated by URL. */
internal fun buildResults(
    items: List<JsonObject>,
    maxResults: Int,
    source: String,
    snippetField: String,
): List<SearchResult> {
    val out = LinkedHashMap<String, SearchResult>()
    for (item in items) {
        if (out.size >= maxResults) break
        val url = item["url"].str()?.trim() ?: continue
        if (url.toHttpUrlOrNull() == null || url in out) continue
        val title = plainText(item["title"].str()).ifEmpty { url }
        out[url] = SearchResult(title = title, url = url, snippet = plainText(item[snippetField].str()), source = source)
    }
    return out.values.toList()
}

internal fun clampResults(n: Int) = n.coerceIn(1, MAX_PROVIDER_RESULTS)
