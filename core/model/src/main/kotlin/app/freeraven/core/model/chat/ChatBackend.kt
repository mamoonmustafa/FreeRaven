package app.freeraven.core.model.chat

import kotlinx.coroutines.flow.Flow

/** One turn of a conversation as sent to a model. Thinking text is never stored here. */
data class ChatTurn(val role: Role, val text: String) {
    enum class Role { USER, ASSISTANT }
}

enum class FinishReason {
    /** The model finished its reply. */
    STOP,
    /** The reply hit the token limit. */
    LENGTH,
    /** The provider's safety system declined (Claude `refusal`, Gemini safety block). */
    REFUSED,
    /** Stopped because the context window is full. */
    CONTEXT_FULL,
}

sealed interface ChatEvent {
    data class Text(val text: String) : ChatEvent
    /** The model is reasoning; the UI shows "Thinking…" and hides the text. */
    data class Thinking(val active: Boolean) : ChatEvent
    /** The model's thinking text, only when thinking was switched on (shown live, never stored). */
    data class ThoughtText(val text: String) : ChatEvent
    data class Finished(val reason: FinishReason, val detail: String? = null) : ChatEvent
}

class ChatBackendException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class ChatRequest(
    /** "local:<model id>" or "cloud:<provider id>/<model name>". */
    val modelRef: String,
    val systemPrompt: String,
    /** Full history; the last turn is the USER message to answer. */
    val turns: List<ChatTurn>,
    /** Let the model think before answering (on-device Qwen); off = answer straight away. */
    val thinking: Boolean = false,
    /** Photos sent with the last user turn (files on the phone); used by models that can see. */
    val images: List<String> = emptyList(),
)

/**
 * A place a chat reply can come from: the on-device llama.cpp engine or a
 * cloud provider. Cancelling the collector stops generation.
 */
interface ChatBackend {
    fun handles(modelRef: String): Boolean
    fun stream(request: ChatRequest): Flow<ChatEvent>
}

/** Parses and builds the model references stored on bots and chats. */
object ModelRef {
    fun local(id: String) = "local:$id"
    fun cloud(provider: String, model: String) = "cloud:$provider/$model"

    fun isLocal(ref: String) = ref.startsWith("local:")
    fun localId(ref: String): String? = ref.takeIf(::isLocal)?.removePrefix("local:")

    /** Returns (provider id, model name) for a cloud ref. Model names may contain '/'. */
    fun cloudParts(ref: String): Pair<String, String>? {
        if (!ref.startsWith("cloud:")) return null
        val rest = ref.removePrefix("cloud:")
        val slash = rest.indexOf('/')
        if (slash <= 0 || slash == rest.length - 1) return null
        return rest.substring(0, slash) to rest.substring(slash + 1)
    }
}
