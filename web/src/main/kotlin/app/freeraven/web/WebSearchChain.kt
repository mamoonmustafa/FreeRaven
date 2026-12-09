package app.freeraven.web

import kotlinx.coroutines.CancellationException

/**
 * Tries the enabled providers in the user's order (default builtin → searxng →
 * brave → tavily) and returns the first non-empty result list.
 *
 * - [maxResults] is used as given (clamped to 1..20). The user's "results per
 *   search" setting is [WebSearchSettings.resultsPerSearch]; callers should pass it.
 * - [SearchOutcome.errors] has one `"<id>: <reason>"` line for every provider that
 *   was tried and failed, returned nothing, or was skipped because it is not set up.
 *   Providers the user switched off are left out silently.
 */
class WebSearchChain(
    /** Every known provider, in any order; the order comes from [settings]. */
    val providers: List<SearchProvider>,
    private val settings: WebSearchSettings,
) : WebSearch {

    override suspend fun search(query: String, maxResults: Int): SearchOutcome {
        if (query.isBlank()) return SearchOutcome(emptyList(), null, listOf("query: empty search query"))
        val n = maxResults.coerceIn(1, WebSearchSettings.MAX_RESULTS)
        val state = settings.current()
        val byId = providers.associateBy { it.id }
        val ordered = state.order.mapNotNull { byId[it] } + providers.filter { it.id !in state.order }
        val errors = mutableListOf<String>()

        for (provider in ordered) {
            if (!state.isEnabled(provider.id)) continue
            val configured = try {
                provider.isConfigured()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            if (!configured) {
                errors += "${provider.id}: skipped (${if (provider.needsKey) "no API key" else "not set up"})"
                continue
            }
            try {
                val results = provider.search(query, n)
                if (results.isNotEmpty()) return SearchOutcome(results.take(n), provider.id, errors)
                errors += "${provider.id}: no results"
            } catch (e: CancellationException) {
                throw e
            } catch (e: SearchException) {
                errors += "${provider.id}: ${e.message}"
            } catch (e: Exception) {
                errors += "${provider.id}: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        return SearchOutcome(emptyList(), null, errors)
    }
}
