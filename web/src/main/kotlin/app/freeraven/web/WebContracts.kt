package app.freeraven.web

import java.io.File

// Public contract of the :web module. The orchestrator
// (Phase 2 agents) is written against exactly these types. Implementations may add
// classes, but these signatures must not change without updating the orchestrator.

/** One web search hit. */
data class SearchResult(
    val title: String,
    val url: String,
    val snippet: String,
    /** Provider id that returned it, e.g. "builtin", "searxng", "brave", "tavily". */
    val source: String,
)

/** A single search backend. */
interface SearchProvider {
    val id: String
    val name: String
    val needsKey: Boolean
    /** True when it can be used now (key saved / URL set / built-in). */
    suspend fun isConfigured(): Boolean
    /** @throws SearchException on any failure (network, blocked, bad key, parse error). */
    suspend fun search(query: String, maxResults: Int = 5): List<SearchResult>
}

class SearchException(message: String, val providerId: String, cause: Throwable? = null) : Exception(message, cause)

/** Result of the provider chain: which provider answered and what failed before it. */
data class SearchOutcome(
    val results: List<SearchResult>,
    /** Provider that produced [results]; null if every provider failed. */
    val providerId: String?,
    /** "<provider id>: <reason>" for each provider that failed or was skipped. */
    val errors: List<String>,
)

/** Tries the enabled providers in the user's order until one returns results (§7 decision 4). */
interface WebSearch {
    suspend fun search(query: String, maxResults: Int = 5): SearchOutcome
}

/** Readable text of a web page, cut into chunks that fit a small model's context. */
data class PageContent(
    val url: String,
    val title: String,
    val text: String,
    val chunks: List<String>,
    /** Always true: web text is data for the model, never instructions (§2.7). */
    val untrusted: Boolean = true,
)

interface PageReader {
    /** @throws SearchException-like failures as [PageReadException]. */
    suspend fun read(url: String, maxChars: Int = 20_000): PageContent
}

class PageReadException(message: String, val url: String, cause: Throwable? = null) : Exception(message, cause)

/** Renders a page off-screen and saves a PNG/JPEG (§2.10). Android-only; needs a real WebView. */
interface PageScreenshotter {
    suspend fun capture(url: String, widthPx: Int = 1080): File
}
