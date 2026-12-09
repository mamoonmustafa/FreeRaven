package app.freeraven.freebird

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.encodeToString
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Talks to one FreeBird server with this phone's own token. Safe to share between screens. */
class FreeBirdClient(
    private val connection: FbConnection,
    http: OkHttpClient = OkHttpClient(),
) {
    private val api = http.newBuilder().callTimeout(30, TimeUnit.SECONDS).build()
    private val stream = http.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).build()

    suspend fun bots(): List<FbBot> = get("/api/bots").decodeBody<BotsResponse>().bots
    suspend fun threads(): List<FbThread> = get("/api/threads").decodeBody<ThreadsResponse>().threads

    suspend fun messages(threadId: String): List<FbMessage> =
        get("/api/threads/$threadId/messages").decodeBody<MessagesResponse>().messages

    suspend fun send(threadId: String, text: String): FbMessage =
        post("/api/threads/$threadId/messages", json.encodeToString(SendBody(text))).decodeBody<MessageResponse>().message

    suspend fun stop(threadId: String) {
        post("/api/threads/$threadId/stop", "{}")
    }

    suspend fun decide(approvalId: String, decision: ApprovalDecision) {
        post("/api/approvals/$approvalId", json.encodeToString(DecisionBody(decision.wire)))
    }

    /** Saved copies of the bot's folder, newest first as the server sends them. */
    suspend fun checkpoints(botId: String): List<FbCheckpoint> =
        get("/api/bots/$botId/checkpoints").decodeBody<CheckpointsResponse>().checkpoints

    /** Puts the bot's folder back as it was at [checkpointId]. Throws [FreeBirdException] when the bot is busy. */
    suspend fun rewind(checkpointId: String): FbRewindResult =
        post("/api/checkpoints/$checkpointId/restore", "{}").decodeBody<FbRewindResult>()

    suspend fun answer(questionId: String, answer: String) {
        post("/api/questions/$questionId", json.encodeToString(AnswerBody(answer)))
    }

    /**
     * Live events. Reconnects by itself (resuming from the last event id) until the collector stops;
     * a revoked token ends the flow with [FreeBirdException.Unauthorized].
     */
    fun events(retryMillis: Long = 2_000): Flow<FbEvent> = flow {
        var lastId: String? = null
        while (true) {
            val request = authed("/api/events").header("Accept", "text/event-stream")
                .apply { lastId?.let { header("Last-Event-ID", it) } }.build()
            try {
                stream.newCall(request).execute().use { response ->
                    if (response.code == 401) throw FreeBirdException.Unauthorized()
                    if (!response.isSuccessful) throw FreeBirdException.Http(response.code, "HTTP ${response.code}")
                    val source = response.body?.source() ?: throw IOException("empty stream")
                    var id: String? = null
                    var type = "message"
                    val data = StringBuilder()
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        when {
                            line.isEmpty() -> {
                                if (data.isNotEmpty()) {
                                    if (id != null) lastId = id
                                    parseEvent(type, data.toString())?.let { emit(it) }
                                }
                                id = null; type = "message"; data.clear()
                            }
                            line.startsWith(":") -> Unit
                            line.startsWith("id:") -> id = line.substring(3).trim()
                            line.startsWith("event:") -> type = line.substring(6).trim()
                            line.startsWith("data:") -> {
                                if (data.isNotEmpty()) data.append('\n')
                                data.append(line.substring(5).removePrefix(" "))
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: FreeBirdException.Unauthorized) {
                throw e
            } catch (e: IOException) {
                // fall through to the retry delay
            }
            delay(retryMillis)
        }
    }.flowOn(Dispatchers.IO)

    private fun authed(path: String) =
        Request.Builder().url(connection.baseUrl + path).header("Authorization", "Bearer ${connection.token}")

    private suspend fun get(path: String): String = execute(api, authed(path).get().build())

    private suspend fun post(path: String, body: String): String =
        execute(api, authed(path).post(body.toRequestBody(JSON)).build())

    companion object {
        internal val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
        private val JSON = "application/json".toMediaType()

        /** Exchanges the one-time code shown on the PC for this phone's own token. */
        suspend fun pair(
            address: String,
            code: String,
            deviceName: String,
            http: OkHttpClient = OkHttpClient(),
        ): FbConnection {
            val base = normalizeAddress(address) ?: throw FreeBirdException.Http(0, "That isn't a valid address.")
            val request = Request.Builder().url("$base/pair/claim")
                .post(json.encodeToString(ClaimBody(code.trim(), deviceName)).toRequestBody(JSON)).build()
            val claimed = execute(http.newBuilder().callTimeout(15, TimeUnit.SECONDS).build(), request, pairing = true)
                .decodeBody<ClaimResponse>()
            return FbConnection(base, claimed.token, claimed.deviceId)
        }

        private suspend fun execute(client: OkHttpClient, request: Request, pairing: Boolean = false): String {
            val (status, body) = try {
                withContext(Dispatchers.IO) { client.newCall(request).await().use { it.code to it.body?.string().orEmpty() } }
            } catch (e: IOException) {
                throw FreeBirdException.Unreachable(e)
            }
            if (status in 200..299) return body
            val detail = runCatching { json.decodeFromString<ErrorBody>(body).error }.getOrNull()
            val message = detail?.message ?: "HTTP $status"
            throw when {
                pairing && status == 403 -> FreeBirdException.BadCode()
                pairing && status == 404 && detail?.code == "remote_off" -> FreeBirdException.RemoteOff()
                status == 429 -> FreeBirdException.TooManyAttempts()
                status == 401 -> FreeBirdException.Unauthorized()
                status == 410 -> FreeBirdException.Gone(message)
                else -> FreeBirdException.Http(status, message)
            }
        }

        internal fun parseEvent(type: String, data: String): FbEvent? {
            val obj: JsonObject = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return null
            fun <T> decode(key: String, f: (JsonObject) -> T): T? = obj[key]?.let { runCatching { f(it.jsonObject) }.getOrNull() }
            return when (type) {
                "stream.hello" -> FbEvent.Hello
                "stream.resync" -> FbEvent.Resync
                "heartbeat" -> null
                "message.created" -> decode("message") { json.decodeFromJsonElement(FbMessage.serializer(), it) }
                    ?.let(FbEvent::MessageCreated)
                "message.updated" -> decode("message") { json.decodeFromJsonElement(FbMessage.serializer(), it) }
                    ?.let(FbEvent::MessageUpdated)
                "message.delta" -> FbEvent.MessageDelta(
                    threadId = obj["threadId"]?.jsonPrimitive?.contentOrNull ?: return null,
                    messageId = obj["messageId"]?.jsonPrimitive?.contentOrNull ?: return null,
                    text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    kind = obj["kind"]?.jsonPrimitive?.contentOrNull ?: "text",
                )
                "thread.activity" -> FbEvent.Activity(
                    obj["threadId"]?.jsonPrimitive?.contentOrNull ?: return null,
                    obj["activity"]?.jsonPrimitive?.contentOrNull ?: return null,
                )
                "bot.created", "bot.updated" ->
                    FbEvent.BotsChanged(decode("bot") { json.decodeFromJsonElement(FbBot.serializer(), it) })
                "bot.deleted" -> FbEvent.BotsChanged(null)
                "thread.created", "thread.updated" ->
                    FbEvent.ThreadChanged(decode("thread") { json.decodeFromJsonElement(FbThread.serializer(), it) })
                else -> FbEvent.Other(type, obj)
            }
        }

        internal inline fun <reified T> String.decodeBody(): T = try {
            json.decodeFromString<T>(this)
        } catch (e: kotlinx.serialization.SerializationException) {
            throw FreeBirdException.Http(200, "FreeBird sent something unexpected: ${e.message}")
        }
    }

}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { if (!cont.isCancelled) cont.resumeWith(Result.failure(e)) }
        override fun onResponse(call: Call, response: Response) { cont.resumeWith(Result.success(response)) }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}
