package app.freeraven.inference.cloud

import app.freeraven.core.model.chat.FinishReason
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okio.BufferedSource

internal val wireJson = Json { ignoreUnknownKeys = true; isLenient = true }

internal fun JsonElement?.obj(): JsonObject? = this as? JsonObject
internal fun JsonElement?.arr(): JsonArray? = this as? JsonArray
internal fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
internal operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)
internal operator fun JsonElement?.get(i: Int): JsonElement? = (this as? JsonArray)?.getOrNull(i)

/**
 * Server-sent events reader: yields the `data:` payload of each event.
 * Multi-line data is joined with '\n'; comment lines (":") and other fields
 * are ignored. Works on any line source so it can be tested with strings.
 */
object Sse {
    fun events(lines: Sequence<String>): Sequence<String> = sequence {
        val data = StringBuilder()
        var hasData = false
        for (raw in lines) {
            val line = raw.removeSuffix("\r")
            if (line.isEmpty()) {
                if (hasData) yield(data.toString())
                data.clear()
                hasData = false
                continue
            }
            if (line.startsWith(":")) continue
            if (line.startsWith("data:")) {
                if (hasData) data.append('\n')
                data.append(line.removePrefix("data:").removePrefix(" "))
                hasData = true
            }
        }
        if (hasData) yield(data.toString())
    }

    fun lines(source: BufferedSource): Sequence<String> = generateSequence { source.readUtf8Line() }
}

/** One parsed streaming chunk: text to show and, on the last chunk, why it ended. */
data class Delta(val text: String? = null, val finish: FinishReason? = null, val finishDetail: String? = null, val thinking: Boolean = false)

/** OpenAI Chat Completions `chat.completion.chunk` (also Groq, Mistral, OpenRouter, Ollama…). */
object OpenAiWire {
    fun parseChunk(data: String): Delta? {
        if (data.trim() == "[DONE]") return null
        val root = wireJson.parseToJsonElement(data)
        root["error"]?.let { throw CloudApiException(errorMessage(it) ?: "Provider error") }
        val choice = root["choices"][0] ?: return Delta()
        val text = choice["delta"]["content"].str()
        val reasoning = choice["delta"]["reasoning_content"].str() ?: choice["delta"]["reasoning"].str()
        val finish = when (choice["finish_reason"].str()) {
            null -> null
            "stop" -> FinishReason.STOP
            "length" -> FinishReason.LENGTH
            "content_filter" -> FinishReason.REFUSED
            else -> FinishReason.STOP
        }
        return Delta(text = text, finish = finish, thinking = text.isNullOrEmpty() && !reasoning.isNullOrEmpty())
    }

    fun parseModels(body: String): List<String> =
        wireJson.parseToJsonElement(body)["data"].arr()?.mapNotNull { it["id"].str() }?.sorted().orEmpty()

    fun errorMessage(err: JsonElement): String? = err["message"].str() ?: err.str()
}

/** Gemini `GenerateContentResponse` as streamed by `streamGenerateContent`. */
object GeminiWire {
    fun parseChunk(data: String): Delta {
        val root = wireJson.parseToJsonElement(data)
        root["error"]?.let { throw CloudApiException(it["message"].str() ?: "Gemini error") }
        root["promptFeedback"]["blockReason"].str()?.let {
            return Delta(finish = FinishReason.REFUSED, finishDetail = "Blocked: $it")
        }
        val cand = root["candidates"][0] ?: return Delta()
        val parts = cand["content"]["parts"].arr().orEmpty()
        val visible = parts.filter { it["thought"].let { t -> (t as? JsonPrimitive)?.booleanOrNull } != true }
        val text = visible.mapNotNull { it["text"].str() }.joinToString("").ifEmpty { null }
        val thinking = text == null && parts.any { (it["thought"] as? JsonPrimitive)?.booleanOrNull == true }
        val finish = when (val r = cand["finishReason"].str()) {
            null, "FINISH_REASON_UNSPECIFIED" -> null
            "STOP" -> FinishReason.STOP
            "MAX_TOKENS" -> FinishReason.LENGTH
            "SAFETY", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "RECITATION", "IMAGE_SAFETY" -> FinishReason.REFUSED
            else -> FinishReason.STOP.takeIf { r.isNotEmpty() }
        }
        val detail = cand["finishReason"].str()?.takeIf { finish == FinishReason.REFUSED }
        return Delta(text = text, finish = finish, finishDetail = detail, thinking = thinking)
    }

    /** A non-SSE stream is one JSON array of responses. */
    fun parseArray(body: String): List<Delta> =
        wireJson.parseToJsonElement(body).jsonArray.map { parseChunk(it.toString()) }

    data class ModelPage(val models: List<String>, val nextPageToken: String?)

    /** Keeps models that support generateContent; strips the "models/" prefix. */
    fun parseModels(body: String): ModelPage {
        val root = wireJson.parseToJsonElement(body).jsonObject
        val models = root["models"].arr().orEmpty().filter { m ->
            m["supportedGenerationMethods"].arr()?.any { it.str() == "generateContent" } == true
        }.mapNotNull { it["name"].str()?.removePrefix("models/") }
        return ModelPage(models, root["nextPageToken"].str()?.ifEmpty { null })
    }
}

class CloudApiException(message: String, val status: Int? = null) : Exception(message)

/** Turns an HTTP error body into a short message for the chat. */
internal fun httpError(provider: String, code: Int, body: String?): CloudApiException {
    val msg = body?.let { runCatching { wireJson.parseToJsonElement(it) }.getOrNull() }?.let { root ->
        root["error"]?.let { OpenAiWire.errorMessage(it) } ?: root["message"].str()
    }
    val hint = when (code) {
        401, 403 -> "The API key was rejected."
        404 -> "Model or endpoint not found."
        429 -> "Rate limited or out of credit."
        in 500..599 -> "The provider is having problems."
        else -> null
    }
    return CloudApiException(listOfNotNull("$provider: HTTP $code", hint, msg).joinToString(" "), code)
}
