package app.freeraven.inference.cloud

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import app.freeraven.core.model.chat.ChatBackend
import app.freeraven.core.model.chat.ChatBackendException
import app.freeraven.core.model.chat.ChatEvent
import app.freeraven.core.model.chat.ChatRequest
import app.freeraven.core.model.chat.ModelRef
import app.freeraven.security.SecretStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton

data class ProviderState(
    val preset: ProviderPreset,
    /** A key is saved (or none is needed and an endpoint is set). */
    val connected: Boolean,
    val baseUrl: String,
    /** Models the user picked to show in model pickers. */
    val enabledModels: List<String>,
)

/** One entry in a model picker. */
data class CloudModelOption(val ref: String, val providerName: String, val model: String)

/**
 * Cloud provider settings. API keys go to [SecretStore] (Android Keystore);
 * everything else (enabled models, custom endpoint) to DataStore.
 */
@Singleton
class CloudRepository @Inject constructor(
    private val prefs: DataStore<Preferences>,
    private val secrets: SecretStore,
    private val openAi: OpenAiCompatClient,
    private val gemini: GeminiClient,
    private val anthropic: AnthropicClientWrapper,
) {
    private val keyVersion = MutableStateFlow(0)

    val providers: Flow<List<ProviderState>> = combine(prefs.data, keyVersion) { p, _ ->
        Providers.all.map { preset ->
            val base = if (preset.id == "custom") p[CUSTOM_URL].orEmpty() else preset.baseUrl
            val hasKey = secrets.has(keyName(preset.id))
            ProviderState(
                preset = preset,
                connected = if (preset.keyRequired) hasKey else base.isNotBlank(),
                baseUrl = base,
                enabledModels = p[modelsKey(preset.id)]?.sorted().orEmpty(),
            )
        }
    }

    val modelOptions: Flow<List<CloudModelOption>> = providers.map { list ->
        list.filter { it.connected }.flatMap { s ->
            s.enabledModels.map { CloudModelOption(ModelRef.cloud(s.preset.id, it), s.preset.name, it) }
        }
    }

    fun hasKey(providerId: String) = secrets.has(keyName(providerId))

    fun saveKey(providerId: String, key: String) {
        secrets.put(keyName(providerId), key.trim())
        keyVersion.update { it + 1 }
    }

    suspend fun disconnect(providerId: String) {
        secrets.remove(keyName(providerId))
        prefs.edit { it.remove(modelsKey(providerId)) }
        keyVersion.update { it + 1 }
    }

    /** Validates and saves the custom endpoint. Returns an error message, or null when saved. */
    suspend fun setCustomBaseUrl(url: String): String? = when (val r = EndpointPolicy.check(url)) {
        is EndpointPolicy.Result.Rejected -> r.reason
        is EndpointPolicy.Result.Ok -> {
            prefs.edit { it[CUSTOM_URL] = r.normalized }
            null
        }
    }

    suspend fun setEnabledModels(providerId: String, models: Set<String>) {
        prefs.edit { it[modelsKey(providerId)] = models }
    }

    /**
     * Fetches the provider's model list. This doubles as the key test: it
     * fails with a clear message on a bad key, and costs no tokens.
     */
    suspend fun fetchModels(providerId: String): List<String> {
        val preset = Providers.byId(providerId) ?: error("Unknown provider")
        val key = secrets.get(keyName(providerId))
        if (preset.keyRequired && key.isNullOrBlank()) throw CloudApiException("Add an API key first")
        return when (preset.kind) {
            ProviderKind.ANTHROPIC -> {
                val models = anthropic.listModels(key!!)
                prefs.edit { p ->
                    p[ANTHROPIC_LIMITS] = buildJsonObject { models.forEach { m -> m.maxOutputTokens?.let { put(m.id, JsonPrimitive(it)) } } }.toString()
                }
                models.map { it.id }
            }
            ProviderKind.GEMINI -> gemini.listModels(key!!)
            ProviderKind.OPENAI_COMPAT -> openAi.listModels(baseUrl(preset), key, preset.name)
        }
    }

    private suspend fun baseUrl(preset: ProviderPreset): String =
        if (preset.id == "custom") prefs.data.first()[CUSTOM_URL]?.takeIf { it.isNotBlank() }
            ?: throw CloudApiException("Set the endpoint URL first") else preset.baseUrl

    internal suspend fun streamFor(request: ChatRequest): Flow<ChatEvent> {
        val (providerId, model) = ModelRef.cloudParts(request.modelRef) ?: throw ChatBackendException("Not a cloud model")
        val preset = Providers.byId(providerId) ?: throw ChatBackendException("Unknown provider $providerId")
        val key = secrets.get(keyName(providerId))
        if (preset.keyRequired && key.isNullOrBlank()) throw ChatBackendException("${preset.name} is not connected. Add a key in Settings → Cloud providers.")
        return when (preset.kind) {
            ProviderKind.ANTHROPIC -> {
                val limit = prefs.data.first()[ANTHROPIC_LIMITS]?.let { runCatching { wireJson.parseToJsonElement(it).jsonObject[model] }.getOrNull() }
                anthropic.stream(key!!, model, (limit as? JsonPrimitive)?.longOrNull, request.systemPrompt, request.turns)
            }
            ProviderKind.GEMINI -> gemini.stream(key!!, model, request.systemPrompt, request.turns)
            ProviderKind.OPENAI_COMPAT -> openAi.stream(baseUrl(preset), key, model, request.systemPrompt, request.turns, preset.name)
        }
    }

    private companion object {
        fun keyName(id: String) = "cloud.key.$id"
        fun modelsKey(id: String) = stringSetPreferencesKey("cloud.models.$id")
        val CUSTOM_URL = stringPreferencesKey("cloud.custom.baseUrl")
        val ANTHROPIC_LIMITS = stringPreferencesKey("cloud.anthropic.limits")
    }
}

/** Routes "cloud:<provider>/<model>" requests to the right client. */
@Singleton
class CloudChatBackend @Inject constructor(private val repo: CloudRepository) : ChatBackend {
    override fun handles(modelRef: String) = modelRef.startsWith("cloud:")

    override fun stream(request: ChatRequest): Flow<ChatEvent> = flow {
        repo.streamFor(request)
            .catch { e -> throw if (e is CloudApiException) ChatBackendException(e.message ?: "Cloud error", e) else e }
            .collect { emit(it) }
    }
}

@Module
@InstallIn(SingletonComponent::class)
object CloudModule {
    @Provides @Singleton fun openAi(http: OkHttpClient) = OpenAiCompatClient(http)
    @Provides @Singleton fun gemini(http: OkHttpClient) = GeminiClient(http)
    @Provides @Singleton fun anthropic() = AnthropicClientWrapper()
}
