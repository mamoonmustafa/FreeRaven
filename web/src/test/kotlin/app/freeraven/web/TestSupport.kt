package app.freeraven.web

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import app.freeraven.security.SecretStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import org.junit.rules.TemporaryFolder

class FakeSecretStore : SecretStore {
    val values = mutableMapOf<String, String>()
    override fun get(name: String) = values[name]
    override fun put(name: String, value: String) { values[name] = value }
    override fun remove(name: String) { values.remove(name) }
}

/**
 * In-memory DataStore. The real file-backed one cannot be used in JVM tests here:
 * its Android file-move step fails on Windows when it overwrites the file.
 */
class InMemoryPreferencesStore : DataStore<Preferences> {
    private val state = MutableStateFlow(emptyPreferences())
    private val lock = Mutex()
    override val data: Flow<Preferences> = state
    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        lock.withLock { transform(state.value).also { state.value = it } }
}

/** Settings backed by in-memory stores. [tmp] is kept for call-site compatibility. */
@Suppress("UNUSED_PARAMETER")
class SettingsHarness(tmp: TemporaryFolder) {
    val secrets = FakeSecretStore()
    val settings = WebSearchSettings(InMemoryPreferencesStore(), secrets)

    fun close() = Unit
}

val testHttp: OkHttpClient = OkHttpClient()

fun resource(path: String): String =
    requireNotNull(object {}.javaClass.classLoader!!.getResource(path)) { "missing test resource $path" }.readText()
