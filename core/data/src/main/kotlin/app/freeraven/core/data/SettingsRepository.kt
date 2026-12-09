package app.freeraven.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** What the user picked on the last onboarding screen. */
enum class StarterChoice { LOCAL_MODELS, CLOUD, SKIP }

@Singleton
class SettingsRepository @Inject constructor(private val store: DataStore<Preferences>) {

    val onboardingDone: Flow<Boolean> = store.data.map { it[ONBOARDING_DONE] ?: false }

    val starterChoice: Flow<StarterChoice?> =
        store.data.map { p -> p[STARTER]?.let { runCatching { StarterChoice.valueOf(it) }.getOrNull() } }

    suspend fun completeOnboarding(choice: StarterChoice) {
        store.edit {
            it[ONBOARDING_DONE] = true
            it[STARTER] = choice.name
        }
    }

    /** Model downloads wait for Wi-Fi (an unmetered network) unless turned off. */
    val wifiOnlyDownloads: Flow<Boolean> = store.data.map { it[WIFI_ONLY] ?: true }
    suspend fun setWifiOnlyDownloads(value: Boolean) = store.edit { it[WIFI_ONLY] = value }

    /** Licences (by name) the user accepted before downloading, e.g. "Gemma Terms of Use". */
    val acceptedLicenses: Flow<Set<String>> = store.data.map { it[LICENSES] ?: emptySet() }
    suspend fun acceptLicense(name: String) = store.edit { it[LICENSES] = (it[LICENSES] ?: emptySet()) + name }

    /** Model used when a bot does not name one: "local:<id>" or "cloud:<provider>/<model>". */
    val defaultModel: Flow<String?> = store.data.map { it[DEFAULT_MODEL] }
    suspend fun setDefaultModel(ref: String?) = store.edit { if (ref == null) it.remove(DEFAULT_MODEL) else it[DEFAULT_MODEL] = ref }

    /** True once the built-in bots have been created, so deleting them is respected. */
    suspend fun seededDefaults(): Boolean = store.data.first()[SEEDED] ?: false
    suspend fun markSeeded() = store.edit { it[SEEDED] = true }

    /** Context window for on-device models, in tokens. */
    val contextTokens: Flow<Int> = store.data.map { it[CONTEXT] ?: 8192 }
    suspend fun setContextTokens(v: Int) = store.edit { it[CONTEXT] = v }

    /** Fold older turns into a summary when a chat outgrows the window. */
    val summarise: Flow<Boolean> = store.data.map { it[SUMMARISE] ?: true }
    suspend fun setSummarise(v: Boolean) = store.edit { it[SUMMARISE] = v }

    /** Most tools sent to the model per request (tool shortlist). */
    val maxTools: Flow<Int> = store.data.map { it[MAX_TOOLS] ?: 6 }
    suspend fun setMaxTools(v: Int) = store.edit { it[MAX_TOOLS] = v }

    /** Strict check of answers against content guardrails: "off", "cloud" (default) or "always". */
    val strictCheck: Flow<String> = store.data.map { it[STRICT] ?: "cloud" }
    suspend fun setStrictCheck(v: String) = store.edit { it[STRICT] = v }

    /** Embedding model the stored memory vectors were made with (vectors are re-made when it changes). */
    suspend fun embeddingModel(): String? = store.data.first()[EMBED_MODEL]
    suspend fun setEmbeddingModel(id: String) = store.edit { it[EMBED_MODEL] = id }

    /** Free the model this many minutes after the app is minimized; 0 = only when the app is closed. */
    val unloadAfterMinutes: Flow<Int> = store.data.map { it[UNLOAD_AFTER] ?: 0 }
    suspend fun setUnloadAfterMinutes(v: Int) = store.edit { it[UNLOAD_AFTER] = v }

    /** Ask before reversible phone actions (alarms, opening apps). Sensitive actions always ask. */
    val askReversible: Flow<Boolean> = store.data.map { it[ASK_REVERSIBLE] ?: true }
    suspend fun setAskReversible(v: Boolean) = store.edit { it[ASK_REVERSIBLE] = v }

    /** Which set of default bot tools the user's Raven has received (BotRepository.DEFAULT_TOOLS_VERSION). */
    suspend fun defaultToolsVersion(): Int = store.data.first()[DEFAULT_TOOLS_VERSION] ?: 1
    suspend fun setDefaultToolsVersion(v: Int) = store.edit { it[DEFAULT_TOOLS_VERSION] = v }

    /** Which set of default tools the built-in agents have received (AgentService.AGENT_TOOLS_VERSION). */
    suspend fun agentToolsVersion(): Int = store.data.first()[AGENT_TOOLS_VERSION] ?: 1
    suspend fun setAgentToolsVersion(v: Int) = store.edit { it[AGENT_TOOLS_VERSION] = v }

    /** Chats (conversation ids) with thinking switched on. Off by default: replies start at once. */
    val thinkingChats: Flow<Set<String>> = store.data.map { it[THINKING_CHATS] ?: emptySet() }
    suspend fun setThinking(conversationId: String, on: Boolean) = store.edit {
        val now = it[THINKING_CHATS] ?: emptySet()
        it[THINKING_CHATS] = if (on) now + conversationId else now - conversationId
    }

    /** Chats (conversation ids) whose replies are read aloud. */
    /** "system" (follow Android), "light" or "dark". */
    val appearance: Flow<String> = store.data.map { it[APPEARANCE] ?: "system" }
    suspend fun setAppearance(v: String) = store.edit { it[APPEARANCE] = v }

    /** Engine test and crash report in Settings; shown after tapping the version 7 times. */
    val developerOptions: Flow<Boolean> = store.data.map { it[DEV_OPTIONS] ?: false }
    suspend fun setDeveloperOptions(v: Boolean) = store.edit { it[DEV_OPTIONS] = v }

    val readAloudChats: Flow<Set<String>> = store.data.map { it[READ_ALOUD_CHATS] ?: emptySet() }
    suspend fun setReadAloud(conversationId: String, on: Boolean) = store.edit {
        val now = it[READ_ALOUD_CHATS] ?: emptySet()
        it[READ_ALOUD_CHATS] = if (on) now + conversationId else now - conversationId
    }

    private companion object {
        val APPEARANCE = stringPreferencesKey("appearance")
        val DEV_OPTIONS = booleanPreferencesKey("developer_options")
        val READ_ALOUD_CHATS = stringSetPreferencesKey("read_aloud_chats")
        val THINKING_CHATS = stringSetPreferencesKey("thinking_chats")
        val DEFAULT_TOOLS_VERSION = androidx.datastore.preferences.core.intPreferencesKey("default_tools_version")
        val AGENT_TOOLS_VERSION = androidx.datastore.preferences.core.intPreferencesKey("agent_tools_version")
        val ASK_REVERSIBLE = booleanPreferencesKey("ask_reversible")
        val UNLOAD_AFTER = androidx.datastore.preferences.core.intPreferencesKey("unload_after_minutes")
        val EMBED_MODEL = stringPreferencesKey("embedding_model")
        val STRICT = stringPreferencesKey("strict_check")
        val CONTEXT = androidx.datastore.preferences.core.intPreferencesKey("context_tokens")
        val SUMMARISE = booleanPreferencesKey("summarise_chats")
        val MAX_TOOLS = androidx.datastore.preferences.core.intPreferencesKey("max_tools")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        val STARTER = stringPreferencesKey("starter_choice")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only_downloads")
        val LICENSES = stringSetPreferencesKey("accepted_licenses")
        val DEFAULT_MODEL = stringPreferencesKey("default_model")
        val SEEDED = booleanPreferencesKey("seeded_defaults")
    }
}
