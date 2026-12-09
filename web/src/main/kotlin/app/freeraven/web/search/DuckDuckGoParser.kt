package app.freeraven.web.search

import app.freeraven.web.SearchResult
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * Parses DuckDuckGo's no-JavaScript results page (`html.duckduckgo.com/html/`).
 *
 * This is unofficial scraping of a page DuckDuckGo may change at any time, so all
 * knowledge of its markup is kept in this one class.
 */
object DuckDuckGoParser {

    sealed interface Page {
        data class Results(val results: List<SearchResult>) : Page
        /** A real results page that says there are no hits. */
        data object NoResults : Page
        /** Bot challenge / rate limit / unrecognised page. */
        data class Blocked(val reason: String) : Page
    }

    // Marker strings of DuckDuckGo's bot-challenge page. Taken from observed
    // community reports, not verified against a live challenge page.
    private val CHALLENGE_SELECTORS = listOf("form#challenge-form", ".anomaly-modal", "#anomaly-modal", "form[action*=anomaly]")
    private val CHALLENGE_TEXT = listOf("bots use duckduckgo too", "complete the following challenge", "unusual traffic", "anomaly.js", "captcha")

    fun parse(html: String, maxResults: Int, httpStatus: Int = 200, source: String = "builtin"): Page {
        if (httpStatus == 202 || httpStatus == 403 || httpStatus == 418 || httpStatus == 429) {
            return Page.Blocked("HTTP $httpStatus")
        }
        val doc = Jsoup.parse(html, "https://html.duckduckgo.com/html/")
        challengeReason(doc, html)?.let { return Page.Blocked(it) }

        val blocks = doc.select("div.result")
        if (blocks.isEmpty()) {
            return if (isNoResultsPage(doc)) Page.NoResults else Page.Blocked("unrecognised results page")
        }
        val out = LinkedHashMap<String, SearchResult>()
        for (block in blocks) {
            if (out.size >= maxResults) break
            if (block.hasClass("result--ad") || block.selectFirst(".badge--ad, .result--ad") != null) continue
            val link = block.selectFirst("a.result__a") ?: continue
            val url = decodeLink(link.attr("href")) ?: continue
            val title = link.text().trim()
            if (title.isEmpty() || url in out) continue
            val snippet = block.selectFirst(".result__snippet")?.text()?.trim().orEmpty()
            out[url] = SearchResult(title = title, url = url, snippet = snippet, source = source)
        }
        return if (out.isEmpty()) Page.NoResults else Page.Results(out.values.toList())
    }

    /**
     * Turns a result link into the target URL. DuckDuckGo wraps links as
     * `//duckduckgo.com/l/?uddg=<url-encoded target>&rut=...`; direct http(s) links
     * pass through. Ad links (`/y.js`) and anything else on duckduckgo.com return null.
     */
    fun decodeLink(href: String): String? {
        val h = href.trim()
        if (h.isEmpty()) return null
        val absolute = when {
            h.startsWith("//") -> "https:$h"
            h.startsWith("/") -> "https://duckduckgo.com$h"
            else -> h
        }
        val url = absolute.toHttpUrlOrNull() ?: return null
        val host = url.host.lowercase()
        if (host == "duckduckgo.com" || host.endsWith(".duckduckgo.com")) {
            if (url.encodedPath != "/l/" && url.encodedPath != "/l") return null
            val target = url.queryParameter("uddg") ?: return null
            // Only http(s) targets parse; javascript:, data: etc. are dropped.
            return target.trim().toHttpUrlOrNull()?.toString()
        }
        return url.toString()
    }

    private fun challengeReason(doc: Document, html: String): String? {
        if (CHALLENGE_SELECTORS.any { doc.selectFirst(it) != null }) return "bot challenge page"
        // Only look at text when the page has no results, to avoid false positives from snippets.
        if (doc.selectFirst("div.result") == null) {
            val lower = html.lowercase()
            if (CHALLENGE_TEXT.any { it in lower }) return "bot challenge page"
        }
        return null
    }

    /** The normal results layout (results container present) but no result blocks in it. */
    private fun isNoResultsPage(doc: Document): Boolean =
        doc.selectFirst(".no-results") != null || doc.selectFirst("#links, div.serp__results") != null
}
