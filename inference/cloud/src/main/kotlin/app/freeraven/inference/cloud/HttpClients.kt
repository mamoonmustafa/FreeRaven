package app.freeraven.inference.cloud

import app.freeraven.core.model.chat.ChatEvent
import app.freeraven.core.model.chat.ChatTurn
import app.freeraven.core.model.chat.FinishReason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Call
import okhttp3.Response
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlin.coroutines.coroutineContext

private val JSON = "application/json".toMediaType()

/** Emits ChatEvents for a stream of parsed deltas, tracking thinking on/off and the finish reason. */
private class DeltaEmitter {
    var thinking = false
    var finish: FinishReason? = null
    var detail: String? = null

    fun events(d: Delta): List<ChatEvent> {
        val out = mutableListOf<ChatEvent>()
        if (d.thinking && !thinking) { thinking = true; out += ChatEvent.Thinking(true) }
        if (!d.text.isNullOrEmpty()) {
            if (thinking) { thinking = false; out += ChatEvent.Thinking(false) }
            out += ChatEvent.Text(d.text)
        }
        if (d.finish != null) { finish = d.finish; detail = d.finishDetail }
        return out
    }

    fun end(): List<ChatEvent> = buildList {
        if (thinking) add(ChatEvent.Thinking(false))
        add(ChatEvent.Finished(finish ?: FinishReason.STOP, detail))
    }
}

/** OpenAI Chat Completions over SSE: OpenAI, xAI, OpenRouter, Groq, Mistral, DeepSeek, Together, Fireworks, Perplexity, custom. */
class OpenAiCompatClient(private val http: OkHttpClient) {

    fun stream(baseUrl: String, apiKey: String?, model: String, system: String, turns: List<ChatTurn>, providerName: String): Flow<ChatEvent> = flow {
        val body = buildJsonObject {
            put("model", model)
            put("stream", true)
            putJsonArray("messages") {
                if (system.isNotBlank()) addJsonObject { put("role", "system"); put("content", system) }
                for (t in turns) addJsonObject {
                    put("role", if (t.role == ChatTurn.Role.USER) "user" else "assistant")
                    put("content", t.text)
                }
            }
        }
        val req = Request.Builder().url("${baseUrl.trimEnd('/')}/chat/completions")
            .header("Accept", "text/event-stream")
            .apply { if (!apiKey.isNullOrBlank()) header("Authorization", "Bearer $apiKey") }
            .post(body.toString().toRequestBody(JSON)).build()
        val emitter = DeltaEmitter()
        http.newCall(req).executeCancellable { resp ->
            ensureOk(resp, providerName)
            val source = resp.body!!.source()
            for (data in Sse.events(Sse.lines(source))) {
                currentCoroutineContext().ensureActive()
                val d = OpenAiWire.parseChunk(data) ?: break
                emitter.events(d).forEach { emit(it) }
            }
        }
        emitter.end().forEach { emit(it) }
    }.flowOn(Dispatchers.IO)

    suspend fun listModels(baseUrl: String, apiKey: String?, providerName: String): List<String> = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("${baseUrl.trimEnd('/')}/models")
            .apply { if (!apiKey.isNullOrBlank()) header("Authorization", "Bearer $apiKey") }
            .get().build()
        http.newCall(req).execute().use { resp ->
            ensureOk(resp, providerName)
            OpenAiWire.parseModels(resp.body!!.string())
        }
    }
}

/** Gemini `streamGenerateContent` (stateless: the app sends the whole history each time). */
class GeminiClient(private val http: OkHttpClient, private val baseUrl: String = Providers.byId("gemini")!!.baseUrl) {

    fun stream(apiKey: String, model: String, system: String, turns: List<ChatTurn>): Flow<ChatEvent> = flow {
        val body = buildJsonObject {
            putJsonArray("contents") {
                for (t in turns) addJsonObject {
                    put("role", if (t.role == ChatTurn.Role.USER) "user" else "model")
                    putJsonArray("parts") { addJsonObject { put("text", t.text) } }
                }
            }
            if (system.isNotBlank()) putJsonObject("systemInstruction") {
                putJsonArray("parts") { addJsonObject { put("text", system) } }
            }
        }
        val url = "$baseUrl/models/$model:streamGenerateContent".toHttpUrl().newBuilder()
            .addQueryParameter("alt", "sse").build()
        val req = Request.Builder().url(url).header("x-goog-api-key", apiKey)
            .post(body.toString().toRequestBody(JSON)).build()
        val emitter = DeltaEmitter()
        http.newCall(req).executeCancellable { resp ->
            ensureOk(resp, "Gemini")
            val type = resp.header("Content-Type").orEmpty()
            val source = resp.body!!.source()
            if (type.contains("event-stream")) {
                for (data in Sse.events(Sse.lines(source))) {
                    currentCoroutineContext().ensureActive()
                    emitter.events(GeminiWire.parseChunk(data)).forEach { emit(it) }
                }
            } else {
                // Without SSE the stream is a single JSON array.
                for (d in GeminiWire.parseArray(source.readUtf8())) emitter.events(d).forEach { emit(it) }
            }
        }
        emitter.end().forEach { emit(it) }
    }.flowOn(Dispatchers.IO)

    suspend fun listModels(apiKey: String): List<String> = withContext(Dispatchers.IO) {
        val all = mutableListOf<String>()
        var token: String? = null
        do {
            val url = "$baseUrl/models".toHttpUrl().newBuilder().addQueryParameter("pageSize", "100")
                .apply { token?.let { addQueryParameter("pageToken", it) } }.build()
            val page = http.newCall(Request.Builder().url(url).header("x-goog-api-key", apiKey).get().build()).execute().use { resp ->
                ensureOk(resp, "Gemini")
                GeminiWire.parseModels(resp.body!!.string())
            }
            all += page.models
            token = page.nextPageToken
        } while (token != null && all.size < 1000)
        all.sorted()
    }
}

/**
 * Executes the call and cancels it the moment the coroutine is cancelled, so
 * Stop interrupts a blocking read instead of waiting for the next token.
 */
@OptIn(InternalCoroutinesApi::class)
internal suspend inline fun <T> Call.executeCancellable(block: (Response) -> T): T {
    val job = coroutineContext[Job]
    val handle = job?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cancel() }
    try {
        return execute().use(block)
    } catch (e: java.io.IOException) {
        if (job?.isCancelled == true) throw kotlinx.coroutines.CancellationException("stopped")
        throw e
    } finally {
        handle?.dispose()
    }
}

private fun ensureOk(resp: Response, provider: String) {
    if (!resp.isSuccessful) throw httpError(provider, resp.code, resp.body?.string())
}
