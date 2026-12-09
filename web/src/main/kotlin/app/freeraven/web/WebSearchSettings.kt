package app.freeraven.web

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import app.freeraven.inference.cloud.EndpointPolicy
import app.freeraven.security.SecretStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** Ids of the built-in search providers, in the default order. */
object SearchProviderIds {
    const val BUILTIN = "builtin"
    const val SEARXNG = "searxng"
    const val BRAVE = "brave"
    const val TAVILY = "tavily"

    val DEFAULT_ORDER = listOf(BUILTIN, SEARXNG, BRAVE, TAVILY)
}

/**
 * User settings for web search. Plain values live in the shared DataStore under
 * `web.*` keys; API keys live in [SecretStore] as `web.key.<provider>`.
 */
@Singleton
class WebSearchSettings @Inject constructor(
    private val prefs: DataStore<Preferences>,
    private val secrets: SecretStore,
) {
    /** Snapshot for a settings screen. Keys are reported only as present/absent. */
    data class State(
        val order: List<String>,
        val disabled: Set<String>,
        val searxngUrl: String?,
        val resultsPerSearch: Int,
    ) {
        fun isEnabled(id: String) = id !in disabled
    }

    val state: Flow<State> = prefs.data.map { p ->
        State(
            order = normalizeOrder(p[ORDER]?.split(',')),
            disabled = SearchProviderIds.DEFAULT_ORDER.filter { p[enabledKey(it)] == false }.toSet(),
            searxngUrl = p[SEARXNG_URL]?.takeIf { it.isNotBlank() },
            resultsPerSearch = (p[RESULTS] ?: DEFAULT_RESULTS).coerceIn(1, MAX_RESULTS),
        )
    }

    suspend fun current(): State = state.first()

    /** Provider ids in the order the chain tries them. Always contains every known provider exactly once. */
    suspend fun providerOrder(): List<String> = current().order

    /** Unknown ids are dropped; known ids missing from [order] are appended in default order. */
    suspend fun setProviderOrder(order: List<String>) {
        prefs.edit { it[ORDER] = normalizeOrder(order).joinToString(",") }
    }

    suspend fun isEnabled(id: String): Boolean = current().isEnabled(id)

    suspend fun setEnabled(id: String, enabled: Boolean) {
        prefs.edit { it[enabledKey(id)] = enabled }
    }

    suspend fun searxngUrl(): String? = current().searxngUrl

    /**
     * Saves the SearXNG base URL (e.g. `https://search.example.org` or `http://192.168.1.5:8888`).
     * Blank clears it. Returns null on success or a user-facing reason why the URL was rejected.
     */
    suspend fun setSearxngUrl(url: String?): String? {
        if (url.isNullOrBlank()) {
            prefs.edit { it.remove(SEARXNG_URL) }
            return null
        }
        return when (val r = EndpointPolicy.check(url)) {
            is EndpointPolicy.Result.Rejected -> r.reason
            is EndpointPolicy.Result.Ok -> {
                prefs.edit { it[SEARXNG_URL] = r.normalized }
                null
            }
        }
    }

    /** Default number of results the agent should ask for (1..20, default 5). */
    suspend fun resultsPerSearch(): Int = current().resultsPerSearch

    suspend fun setResultsPerSearch(n: Int) {
        prefs.edit { it[RESULTS] = n.coerceIn(1, MAX_RESULTS) }
    }

    fun braveKey(): String? = secrets.get(BRAVE_KEY)?.takeIf { it.isNotBlank() }
    fun tavilyKey(): String? = secrets.get(TAVILY_KEY)?.takeIf { it.isNotBlank() }
    fun hasBraveKey(): Boolean = secrets.has(BRAVE_KEY)
    fun hasTavilyKey(): Boolean = secrets.has(TAVILY_KEY)

    /** Null or blank removes the key. */
    fun setBraveKey(key: String?) = putSecret(BRAVE_KEY, key)
    fun setTavilyKey(key: String?) = putSecret(TAVILY_KEY, key)

    private fun putSecret(name: String, value: String?) {
        if (value.isNullOrBlank()) secrets.remove(name) else secrets.put(name, value.trim())
    }

    companion object {
        const val DEFAULT_RESULTS = 5
        const val MAX_RESULTS = 20
        const val BRAVE_KEY = "web.key.brave"
        const val TAVILY_KEY = "web.key.tavily"

        private val ORDER = stringPreferencesKey("web.order")
        private val SEARXNG_URL = stringPreferencesKey("web.searxng.url")
        private val RESULTS = intPreferencesKey("web.results")
        private fun enabledKey(id: String) = booleanPreferencesKey("web.enabled.$id")

        internal fun normalizeOrder(order: List<String>?): List<String> {
            val known = SearchProviderIds.DEFAULT_ORDER
            val picked = order.orEmpty().map { it.trim() }.filter { it in known }.distinct()
            return picked + known.filter { it !in picked }
        }
    }
}
