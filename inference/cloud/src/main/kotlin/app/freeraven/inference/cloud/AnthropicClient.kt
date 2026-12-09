package app.freeraven.inference.cloud

import app.freeraven.core.model.chat.ChatEvent
import app.freeraven.core.model.chat.ChatTurn
import app.freeraven.core.model.chat.FinishReason
import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.StopReason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Claude through the official Anthropic Java SDK (com.anthropic:anthropic-java).
 *
 * - Thinking is left to each model's default (adaptive on current models).
 * - On models that support it, server-side refusal fallbacks are on
 *   (`fallbacks: "default"`, beta `server-side-fallback-2026-07-01`): if a safety
 *   classifier declines, Anthropic retries on its recommended fallback model on
 *   the same stream. A reply that still ends in `refusal` is shown as declined.
 */
class AnthropicClientWrapper(private val baseUrl: String? = null) {
    private val clients = ConcurrentHashMap<String, AnthropicClient>()

    private fun client(apiKey: String): AnthropicClient =
        clients.getOrPut(apiKey) {
            AnthropicOkHttpClient.builder().apiKey(apiKey).apply { baseUrl?.let { baseUrl(it) } }.build()
        }

    data class ModelInfo(val id: String, val maxOutputTokens: Long?)

    suspend fun listModels(apiKey: String): List<ModelInfo> = withContext(Dispatchers.IO) {
        try {
            client(apiKey).models().list().autoPager().map { m ->
                ModelInfo(m.id(), m.maxTokens().orElse(null))
            }.toList()
        } catch (e: AnthropicServiceException) {
            throw CloudApiException("Anthropic: HTTP ${e.statusCode()} ${e.message.orEmpty()}", e.statusCode())
        }
    }

    @OptIn(InternalCoroutinesApi::class)
    fun stream(apiKey: String, model: String, maxOutputTokens: Long?, system: String, turns: List<ChatTurn>): Flow<ChatEvent> = flow {
        val builder = MessageCreateParams.builder()
            .model(model)
            // Streaming, so a large ceiling is safe; capped at the model's own output limit when known.
            .maxTokens(minOf(maxOutputTokens ?: DEFAULT_MAX_TOKENS, STREAM_MAX_TOKENS))
        if (system.isNotBlank()) builder.system(system)
        for (t in turns) {
            if (t.role == ChatTurn.Role.USER) builder.addUserMessage(t.text) else builder.addAssistantMessage(t.text)
        }
        if (model in FALLBACK_MODELS) {
            builder.putAdditionalHeader("anthropic-beta", FALLBACK_BETA)
            builder.putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
        }

        var thinking = false
        var finish = FinishReason.STOP
        try {
            client(apiKey).messages().createStreaming(builder.build()).use { response ->
                // Close the HTTP stream as soon as the user presses Stop.
                val handle = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { response.close() }
                try {
                    val events = response.stream().iterator()
                    while (events.hasNext()) {
                        currentCoroutineContext().ensureActive()
                        val ev = events.next()
                        val start = ev.contentBlockStart().orElse(null)
                        if (start != null && start.contentBlock().isThinking() && !thinking) {
                            thinking = true
                            emit(ChatEvent.Thinking(true))
                        }
                        val text = ev.contentBlockDelta().orElse(null)?.delta()?.text()?.orElse(null)?.text()
                        if (!text.isNullOrEmpty()) {
                            if (thinking) {
                                thinking = false
                                emit(ChatEvent.Thinking(false))
                            }
                            emit(ChatEvent.Text(text))
                        }
                        val stop = ev.messageDelta().orElse(null)?.delta()?.stopReason()?.orElse(null)
                        if (stop != null) finish = when (stop) {
                            StopReason.REFUSAL -> FinishReason.REFUSED
                            StopReason.MAX_TOKENS -> FinishReason.LENGTH
                            else -> FinishReason.STOP
                        }
                    }
                } finally {
                    handle?.dispose()
                }
            }
        } catch (e: AnthropicServiceException) {
            throw CloudApiException("Anthropic: HTTP ${e.statusCode()} ${e.message.orEmpty()}", e.statusCode())
        }
        if (thinking) emit(ChatEvent.Thinking(false))
        emit(ChatEvent.Finished(finish, if (finish == FinishReason.REFUSED) "Claude declined this request." else null))
    }.flowOn(Dispatchers.IO)

    companion object {
        private const val FALLBACK_BETA = "server-side-fallback-2026-07-01"
        /** Models that accept `fallbacks: "default"` (Claude Haiku 5.5 has no server-side fallback). */
        val FALLBACK_MODELS = setOf("claude-fable-5-2", "claude-fable-5-1", "claude-opus-5-5", "claude-opus-5", "claude-sonnet-5-5")
        private const val DEFAULT_MAX_TOKENS = 8192L
        private const val STREAM_MAX_TOKENS = 64000L
    }
}
